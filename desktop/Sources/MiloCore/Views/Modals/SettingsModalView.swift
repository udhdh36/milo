import AppKit
import SwiftUI

/// Multi-level native macOS Settings modal matching Android (`SettingsView.kt` + `MonochromeDialog.kt`)
/// 1:1 across Level-1 categories, Level-2 screens, Level-3 sub-pages, and Level-4 monochrome dialogs,
/// while preserving all desktop host security controls from `REVIEW_FIXES.md`.
public struct SettingsModalView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Bindable public var store: AppStore

    // Level-2 HOSTS inline state
    @State private var showInternalPairHostSheet = false
    @State private var customTunnelDraft = ""
    @State private var tunnelBusy = false
    @State private var embeddedTsBusy = false
    @State private var embeddedTsAuthKeyDraft = ""
    @State private var embeddedTsControlDraft = ""
    @State private var showEmbeddedTsOptions = false
    @State private var showAdvancedConnection = false
    @State private var rotatingOffer = false

    // Level-3 / Level-4 Monochrome Dialog states
    @State private var showCustomColorDialog = false
    @State private var showRootPathDialog = false
    @State private var showBranchPrefixDialog = false
    @State private var showRelayDialog = false
    @State private var showCreateProjectDialog = false
    @State private var editingProjectNameDialog: ProjectItem? = nil
    @State private var editingProjectPathDialog: ProjectItem? = nil
    @State private var editingProjectBranchDialog: ProjectItem? = nil
    @State private var confirmDeleteProject: ProjectItem? = nil
    @State private var confirmDeleteArchivedSession: ChatSession? = nil
    @State private var confirmRemoveOtherHosts = false
    @State private var confirmResetDemo = false

    // Level-3 / Level-4 Provider & OpenCode dialogs (invoked from ProvidersUsageSettingsView)
    @State private var editingProviderConfigName: String? = nil
    @State private var savingProviderConfig = false
    @State private var showOpenCodeDialog = false
    @State private var openCodeLoading = false
    @State private var openCodeSaving = false
    @State private var openCodeConfigPath = ""
    @State private var openCodeModelDraft = ""
    @State private var openCodeSmallModelDraft = ""
    @State private var openCodeAvailableModels: [String] = []
    @State private var pendingAuthLinkConfirm: (provider: String, url: String)? = nil

    public init(store: AppStore) {
        self.store = store
    }

    private var state: AppState { store.state }

    private var hasActiveOverlayDialog: Bool {
        showCustomColorDialog
            || showRootPathDialog
            || showBranchPrefixDialog
            || showRelayDialog
            || showCreateProjectDialog
            || editingProjectNameDialog != nil
            || editingProjectPathDialog != nil
            || editingProjectBranchDialog != nil
            || confirmDeleteProject != nil
            || confirmDeleteArchivedSession != nil
            || confirmRemoveOtherHosts
            || confirmResetDemo
            || editingProviderConfigName != nil
            || showOpenCodeDialog
            || pendingAuthLinkConfirm != nil
    }

    private struct SidebarGroup {
        let title: String
        let items: [(category: SettingsCategory, label: String, icon: MiloIcon)]
    }

    // Exact 3 Android Level-1 groups & 10 rows (SettingsView.kt ROOT)
    private var sidebarGroups: [SidebarGroup] {
        [
            SidebarGroup(
                title: L("通用与体验", "General"),
                items: [
                    (.LANGUAGE, L("语言", "Language"), .GLOBE),
                    (.APPEARANCE, L("外观与排版", "Appearance"), .THEME_TOGGLE),
                    (.NOTIFICATIONS, L("通知与后台连接", "Notifications & Sync"), .ZAP),
                    (.INTERACTION, L("触感与功能入口", "Haptics & Shortcuts"), .PANEL)
                ]
            ),
            SidebarGroup(
                title: L("代理与工作区", "Agents & Workspace"),
                items: [
                    (.HOSTS, L("连接电脑", "Connect Computer"), .DEVICES),
                    (.SUBSCRIPTIONS, L("提供商与用量", "Providers & Usage"), .USAGE),
                    (.PROJECT_MANAGEMENT, L("项目管理", "Projects"), .FOLDER),
                    (.EXECUTION, L("默认模型与执行偏好", "Models & Execution"), .SPARKLE)
                ]
            ),
            SidebarGroup(
                title: L("数据与关于", "Data & About"),
                items: [
                    (.DATA_STORAGE, L("数据、归档与缓存", "Data & Storage"), .ARCHIVE),
                    (.ABOUT, L("关于 Milo", "About Milo"), .CODE)
                ]
            )
        ]
    }

    private var effectiveSubRoute: SettingsSubRoute {
        if state.settingsCategory == .PROJECT_MANAGEMENT && state.settingsEditingProjectId != nil {
            return .PROJECT_DETAIL
        }
        return state.settingsSubRoute
    }

    private var activeLevel2Title: String {
        switch state.settingsCategory {
        case .LANGUAGE: return L("语言", "Language")
        case .APPEARANCE: return L("外观与排版", "Appearance")
        case .NOTIFICATIONS: return L("通知与后台连接", "Notifications & Sync")
        case .INTERACTION: return L("触感与功能入口", "Haptics & Shortcuts")
        case .HOSTS: return L("连接电脑", "Connect Computer")
        case .SUBSCRIPTIONS: return L("提供商与用量", "Providers & Usage")
        case .PROJECT_MANAGEMENT: return L("项目管理", "Projects")
        case .EXECUTION: return L("默认模型与执行偏好", "Models & Execution")
        case .DATA_STORAGE: return L("数据、归档与缓存", "Data & Storage")
        case .ABOUT: return L("关于 Milo", "About Milo")
        }
    }

    private var activeLevel3Title: String {
        switch effectiveSubRoute {
        case .NONE:
            return ""
        case .WORKTREE_LOCATION:
            return L("Worktree 目录位置", "Worktree Location")
        case .PROJECT_DETAIL:
            if let pid = state.settingsEditingProjectId,
               let proj = state.projects.first(where: { $0.id == pid }) {
                return proj.name
            }
            return L("项目详情", "Project Details")
        case .DEFAULT_MODEL:
            return L("默认模型与推理", "Default Model & Reasoning")
        case .DEFAULT_PERMISSION:
            return L("新会话默认权限", "Default Permission")
        case .ARCHIVED_SESSIONS:
            return L("已归档对话", "Archived Chats")
        }
    }

    public var body: some View {
        ZStack {
            VStack(spacing: 0) {
                // Header
                HStack(spacing: 10) {
                    Text(L("设置", "Settings"))
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Spacer()
                    MiloIconButton(icon: .CLOSE, size: 14) { store.closeSettings() }
                }
                .padding(.horizontal, 20)
                .frame(height: 50)
                .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

                HStack(spacing: 0) {
                    // Left Level-1 Grouped Navigation Rail (1:1 Android ROOT)
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            ForEach(Array(sidebarGroups.enumerated()), id: \.offset) { _, group in
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(group.title)
                                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                                        .foregroundStyle(palette.textMuted)
                                        .padding(.horizontal, 10)
                                        .padding(.bottom, 2)

                                    ForEach(group.items, id: \.category) { item in
                                        let active = state.settingsCategory == item.category
                                        Button {
                                            store.setSettingsCategory(item.category)
                                        } label: {
                                            HStack(spacing: 9) {
                                                MiloIconView(item.icon, size: 16)
                                                    .foregroundStyle(active ? palette.accent : palette.textSecondary)
                                                    .frame(width: 22, height: 22)
                                                    .background(
                                                        active ? palette.accentSoft : palette.bgElevated,
                                                        in: RoundedRectangle(cornerRadius: MiloRadius.xs, style: .circular)
                                                    )
                                                Text(item.label)
                                                    .font(.system(size: MiloTypography.sm, weight: active ? .semibold : .medium))
                                                    .foregroundStyle(palette.textPrimary)
                                                    .lineLimit(1)
                                                    .truncationMode(.tail)
                                                Spacer(minLength: 4)
                                            }
                                            .padding(.horizontal, 8)
                                            .frame(height: 36)
                                            .background(
                                                active ? palette.bgActive : Color.clear,
                                                in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                                            )
                                        }
                                        .buttonStyle(.miloRow(cornerRadius: MiloRadius.md))
                                    }
                                }
                            }
                        }
                        .padding(12)
                    }
                    .frame(width: 228)
                    .background(palette.bgSidebar)
                    .overlay(alignment: .trailing) { Rectangle().fill(palette.border).frame(width: 1) }

                    // Right Level-2 / Level-3 Content Pane
                    VStack(spacing: 0) {
                        if effectiveSubRoute != .NONE {
                            HStack(spacing: 10) {
                                Button {
                                    _ = store.popSettingsSubRoute()
                                } label: {
                                    HStack(spacing: 5) {
                                        MiloIconView(.BACK, size: 14)
                                        Text(activeLevel2Title)
                                            .font(.system(size: MiloTypography.sm, weight: .medium))
                                    }
                                    .foregroundStyle(palette.textSecondary)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .background(palette.bgElevated, in: Capsule(style: .circular))
                                    .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
                                }
                                .buttonStyle(.miloPlain)

                                MiloIconView(.CHEVRON_RIGHT, size: 12)
                                    .foregroundStyle(palette.textMuted)

                                Text(activeLevel3Title)
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                    .lineLimit(1)

                                Spacer()
                            }
                            .padding(.horizontal, 20)
                            .frame(height: 46)
                            .background(palette.bgPrimary)
                            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
                        }

                        ScrollView {
                            VStack(alignment: .leading, spacing: 18) {
                                settingsContentBody
                            }
                            .padding(20)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(palette.bgPrimary)
                    }
                }
            }

            // Level-3 & Level-4 Monochrome Dialog Overlays
            monochromeDialogsOverlay
        }
        .frame(minWidth: 760, idealWidth: 880, maxWidth: 940, minHeight: 540, idealHeight: 640, maxHeight: 720)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            if (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() == true {
                return .ignored
            }
            if dismissTopOverlayDialogIfNeeded() {
                return .handled
            }
            if store.popSettingsSubRoute() {
                return .handled
            }
            if !showInternalPairHostSheet {
                store.closeSettings()
                return .handled
            }
            return .ignored
        }
        .onAppear {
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
            .environment(\.miloLanguage, store.effectiveLanguage)
            .miloSheetChrome()
        }
    }

    private func dismissTopOverlayDialogIfNeeded() -> Bool {
        if pendingAuthLinkConfirm != nil { pendingAuthLinkConfirm = nil; return true }
        if confirmDeleteArchivedSession != nil { confirmDeleteArchivedSession = nil; return true }
        if confirmDeleteProject != nil { confirmDeleteProject = nil; return true }
        if confirmRemoveOtherHosts { confirmRemoveOtherHosts = false; return true }
        if confirmResetDemo { confirmResetDemo = false; return true }
        if editingProjectBranchDialog != nil { editingProjectBranchDialog = nil; return true }
        if editingProjectPathDialog != nil { editingProjectPathDialog = nil; return true }
        if editingProjectNameDialog != nil { editingProjectNameDialog = nil; return true }
        if showCreateProjectDialog { showCreateProjectDialog = false; return true }
        if showBranchPrefixDialog { showBranchPrefixDialog = false; return true }
        if showRootPathDialog { showRootPathDialog = false; return true }
        if showRelayDialog { showRelayDialog = false; return true }
        if showCustomColorDialog { showCustomColorDialog = false; return true }
        if showOpenCodeDialog { showOpenCodeDialog = false; return true }
        if editingProviderConfigName != nil { editingProviderConfigName = nil; return true }
        return false
    }

    // MARK: - Level-2 & Level-3 Route Switch

    @ViewBuilder
    private var settingsContentBody: some View {
        switch state.settingsCategory {
        case .LANGUAGE:
            languageScreen
        case .APPEARANCE:
            appearanceScreen
        case .NOTIFICATIONS:
            notificationsScreen
        case .INTERACTION:
            interactionScreen
        case .HOSTS:
            hostsScreen
        case .SUBSCRIPTIONS:
            ProvidersUsageSettingsView(
                store: store,
                onOpenProviderConfig: { provider in
                    editingProviderConfigName = provider
                },
                onOpenOpenCodeConfig: {
                    openOpenCodeConfigDialog()
                },
                onShowAuthLinkConfirm: { provider, url in
                    pendingAuthLinkConfirm = (provider, url)
                }
            )
        case .PROJECT_MANAGEMENT:
            switch effectiveSubRoute {
            case .WORKTREE_LOCATION:
                worktreeLocationScreen
            case .PROJECT_DETAIL:
                projectDetailScreen
            default:
                projectManagementScreen
            }
        case .EXECUTION:
            switch effectiveSubRoute {
            case .DEFAULT_MODEL:
                defaultModelScreen
            case .DEFAULT_PERMISSION:
                defaultPermissionScreen
            default:
                executionScreen
            }
        case .DATA_STORAGE:
            if effectiveSubRoute == .ARCHIVED_SESSIONS {
                archivedSessionsScreen
            } else {
                dataStorageScreen
            }
        case .ABOUT:
            aboutScreen
        }
    }

    // MARK: - Level-2: LANGUAGE

    @ViewBuilder
    private var languageScreen: some View {
        let sysResolved = AppLanguage.detectSystemLanguage()
        settingsSection(L("界面语言", "App Language")) {
            let rows: [(AppLanguage, String, String)] = [
                (.SYSTEM, L("跟随系统", "Follow System"), L("自动匹配系统首选语言", "Match your system language")),
                (.ZH_CN, "简体中文", L("始终以简体中文显示界面", "Always use Simplified Chinese")),
                (.EN, "English", L("Always use English", "Always use English"))
            ]
            ForEach(Array(rows.enumerated()), id: \.element.0) { idx, item in
                let badge: String? = (item.0 == .SYSTEM && state.appLanguage == .SYSTEM)
                    ? (sysResolved == .en ? L("当前英文", "Now English") : L("当前中文", "Now Chinese"))
                    : nil
                optionCheckRow(
                    title: item.1,
                    subtitle: item.2,
                    selected: state.appLanguage == item.0,
                    rightBadge: badge,
                    showDividerAbove: idx > 0
                ) {
                    store.setAppLanguage(item.0)
                }
            }
        }
    }

    // MARK: - Level-2: APPEARANCE

    @ViewBuilder
    private var appearanceScreen: some View {
        settingsSection(L("主题模式", "Theme Mode")) {
            let themeRows: [(ThemeMode, String)] = [
                (.SYSTEM, L("跟随系统", "System")),
                (.LIGHT, L("浅色", "Light")),
                (.DARK, L("深色", "Dark"))
            ]
            ForEach(Array(themeRows.enumerated()), id: \.element.0) { idx, item in
                let badge: String? = (item.0 == .SYSTEM && state.themeMode == .SYSTEM)
                    ? (palette.isDark ? L("当前深色", "Now Dark") : L("当前浅色", "Now Light"))
                    : nil
                optionCheckRow(
                    title: item.1,
                    subtitle: nil,
                    selected: state.themeMode == item.0,
                    rightBadge: badge,
                    showDividerAbove: idx > 0
                ) {
                    store.setThemeMode(item.0)
                }
            }
        }

        settingsSection(L("主题颜色", "Theme Accent")) {
            VStack(alignment: .leading, spacing: 14) {
                // Live preview canvas (1:1 Android SettingsView.kt)
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        Circle()
                            .fill(palette.accent)
                            .frame(width: 8, height: 8)
                        Text(L("已整理好", "Summary ready"))
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.accent)
                            .padding(.horizontal, 9)
                            .padding(.vertical, 3)
                            .background(palette.accentSoft, in: Capsule(style: .circular))
                            .overlay(Capsule(style: .circular).stroke(palette.accent.opacity(0.35), lineWidth: 1))

                        Text(L("查看摘要", "View summary"))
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
                        Text(L("帮我整理一下", "Summarize this"))
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .foregroundStyle(palette.userBubbleText)
                            .padding(.horizontal, 13)
                            .padding(.vertical, 7)
                            .background(palette.userBubble, in: RoundedRectangle(cornerRadius: 16, style: .circular))
                            .overlay(
                                RoundedRectangle(cornerRadius: 16, style: .circular)
                                    .stroke(needBorder ? palette.borderStrong : Color.clear, lineWidth: 1)
                            )
                    }
                }
                .padding(12)
                .background(palette.bgChat, in: RoundedRectangle(cornerRadius: 13, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 13, style: .circular).stroke(palette.borderStrong, lineWidth: 1))

                // 4x2 Swatch Grid (exact 8 presets including Custom opening Level-3 HSV modal)
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4), spacing: 8) {
                    ForEach(ThemeColorPreset.allCases, id: \.self) { preset in
                        let isSelected = state.themeColorPreset == preset
                        let swatchHex = preset.swatchHex(isDark: palette.isDark, customHex: state.customThemeColorHex)
                        let checkInk = Color(hex: MiloColorMath.contrastingInkHex(fillHex: swatchHex))
                        Button {
                            if preset == .CUSTOM {
                                showCustomColorDialog = true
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
                            .background(isSelected ? palette.bgElevated : Color.clear, in: RoundedRectangle(cornerRadius: 11, style: .circular))
                            .overlay(
                                RoundedRectangle(cornerRadius: 11, style: .circular)
                                    .stroke(isSelected ? palette.borderStrong : Color.clear, lineWidth: 1)
                            )
                            .contentShape(RoundedRectangle(cornerRadius: 11, style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
            }
            .padding(14)
        }

        settingsSection(L("会话阅读排版", "Chat Typography")) {
            let scaleLabel = chatFontScaleLabel(state.chatFontScale)
            VStack(alignment: .leading, spacing: 6) {
                Text(L("排版预览 · \(scaleLabel)", "Preview · \(scaleLabel)"))
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textMuted)
                Text(L(
                    "用 git worktree 为新功能创建独立工作区。",
                    "Use git worktree to create a workspace for a new feature."
                ))
                .font(.system(size: MiloTypography.chat(state.chatFontScale)))
                .foregroundStyle(palette.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 13, style: .circular))
            .padding(14)

            MiloDivider()

            segmentedRow(
                title: L("会话正文字号", "Message Font Size"),
                options: ChatFontScale.allCases.map { ($0, chatFontScaleLabel($0)) },
                selected: state.chatFontScale
            ) { scale in
                store.setChatFontScale(scale)
            }

            MiloDivider()

            settingsRow(L("代码块自动折行", "Wrap Code Blocks")) {
                MiloSwitch(isOn: state.codeWordWrap) {
                    store.setCodeWordWrap(!state.codeWordWrap)
                }
            }
        }
    }

    // MARK: - Level-2: NOTIFICATIONS

    @ViewBuilder
    private var notificationsScreen: some View {
        settingsSection(L("任务推送提醒", "Task Notifications")) {
            settingsRow(L("待审批提醒", "Approval Alerts")) {
                MiloSwitch(isOn: state.notifyOnApprovalRequired) {
                    store.setNotifyOnApprovalRequired(!state.notifyOnApprovalRequired)
                }
            }
            MiloDivider()
            settingsRow(L("任务完成与异常提醒", "Completion & Error Alerts")) {
                MiloSwitch(isOn: state.notifyOnTaskComplete) {
                    store.setNotifyOnTaskComplete(!state.notifyOnTaskComplete)
                }
            }
        }

        settingsSection(L("连接保活", "Connection Keep-Alive")) {
            settingsRow(L("后台流式保活", "Keep Background Stream Alive")) {
                MiloSwitch(isOn: state.keepBackgroundStreamAlive) {
                    store.setKeepBackgroundStreamAlive(!state.keepBackgroundStreamAlive)
                }
            }
        }

        sectionFooter(L(
            "关闭后台保活可降低驻留功耗；重新打开应用时会自动向宿主机补全断点输出。",
            "Disabling saves battery; reopening the app automatically resumes missed deltas from your host."
        ))
    }

    // MARK: - Level-2: INTERACTION

    @ViewBuilder
    private var interactionScreen: some View {
        settingsSection(L("触觉反馈", "Haptics")) {
            settingsRow(L("线性马达触觉反馈", "Haptic Feedback")) {
                MiloSwitch(isOn: state.hapticsEnabled) {
                    store.setHapticsEnabled(!state.hapticsEnabled)
                }
            }
            if state.hapticsEnabled {
                MiloDivider()
                segmentedRow(
                    title: L("连接触感", "Connection Feel"),
                    options: HapticConnectStyle.allCases.map { ($0, $0.label) },
                    selected: state.hapticConnectStyle
                ) { style in
                    store.setHapticConnectStyle(style)
                }
            }
        }

        settingsSection(L("小程序唤起方式", "Mini-App Entry Layout")) {
            segmentedRow(
                title: L("入口布局", "Entry Layout"),
                options: MiniProgramScheme.allCases.map { ($0, SeedData.miniProgramSchemeMeta($0).label) },
                selected: state.miniProgramScheme,
                subtitle: SeedData.miniProgramSchemeMeta(state.miniProgramScheme).description
            ) { scheme in
                store.setMiniProgramScheme(scheme)
            }
        }
    }

    // MARK: - Level-2: HOSTS (Preserves ALL REVIEW_FIXES.md Desktop Security Controls + Android Parity)

    @ViewBuilder
    private var hostsScreen: some View {
        let pendingDevices = store.livePairedDevices.filter { $0.status == "PENDING" }
        let approvedDevices = store.livePairedDevices.filter { $0.status == "APPROVED" }
        let hasWifi = !store.hostLANEndpoints.isEmpty
        let tunnelRunning = store.liveTunnelStatus == "running" && !store.liveTunnelURL.isEmpty
        let tunnelStarting = store.liveTunnelStatus == "starting" || tunnelBusy
        let hasRemoteReady = tunnelRunning || !store.liveTailscaleEndpoints.isEmpty || !store.liveRelayURL.isEmpty
        let remoteSwitchOn = tunnelRunning || tunnelStarting

        // 1. Desktop Hero Card: QR Code + 10-min countdown + Copy Link / Refresh QR (REVIEW_FIXES.md)
        MiloSurfaceCard(padding: 16, radius: 14) {
            HStack(alignment: .center, spacing: 18) {
                MiloQRCodeCanvasView(text: store.livePairingOfferURI, size: 172)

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
                            dotColor: hasWifi ? palette.success : palette.textMuted.opacity(0.45)
                        )
                        if tunnelStarting {
                            connectionStatusBadge(L("远程开启中…", "Starting Remote…"), dotColor: palette.warning)
                        } else {
                            connectionStatusBadge(
                                hasRemoteReady ? L("远程", "Remote") : L("远程未开", "Remote Off"),
                                dotColor: hasRemoteReady ? palette.success : palette.textMuted.opacity(0.45)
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
                        MiloPillButton(title: L("添加电脑", "Add Host"), icon: .PLUS) {
                            showInternalPairHostSheet = true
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

        // 2. Pending approval requests (REVIEW_FIXES.md)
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
                    .background(palette.warningSoft, in: RoundedRectangle(cornerRadius: 14, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: 14, style: .circular)
                            .stroke(palette.warning.opacity(0.45), lineWidth: 1)
                    )
                }
            }
        }

        // 3. My Computers (Android parity section)
        if !state.connectedDevices.isEmpty {
            settingsSection(L("我的电脑", "My Computers")) {
                ForEach(Array(state.connectedDevices.enumerated()), id: \.element.id) { idx, dev in
                    if idx > 0 { MiloDivider() }
                    HStack(spacing: 12) {
                        HostOsIconView(os: dev.osKind, size: 18)
                            .foregroundStyle(dev.isCurrent ? palette.accent : palette.textSecondary)
                            .frame(width: 30, height: 30)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                        VStack(alignment: .leading, spacing: 2) {
                            Text(dev.name)
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)
                            Text(dev.isCurrent && store.isDaemonConnected ? L("已连接", "Connected") : L("未连接", "Offline"))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(dev.isCurrent && store.isDaemonConnected ? palette.success : palette.textMuted)
                        }
                        Spacer()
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
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                }
            }
        }

        // 4. Connected Mobile / Peer Devices (REVIEW_FIXES.md)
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
                    if idx > 0 { MiloDivider() }
                    HStack(spacing: 12) {
                        MiloIconView(.DEVICES, size: 17)
                            .foregroundStyle(palette.textSecondary)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(dev.deviceName)
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)
                            HStack(spacing: 6) {
                                Circle()
                                    .fill(palette.success)
                                    .frame(width: 7, height: 7)
                                Text(Self.friendlyDeviceTransport(dev.transport, remoteAddr: dev.remoteAddr))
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
                                .frame(height: 32)
                                .background(palette.dangerSoft, in: Capsule(style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                }
            }
        }

        // 5. Remote Access + Collapsible Advanced Settings (Android + REVIEW_FIXES.md parity)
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
                                .foregroundStyle(palette.success)
                        } else if !store.liveTailscaleEndpoints.isEmpty {
                            Text(L("已就绪", "Ready"))
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.success)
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

                MiloDivider()

                Button {
                    withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                        showAdvancedConnection.toggle()
                    }
                } label: {
                    HStack {
                        Text(L("高级设置", "Advanced Settings"))
                            .font(.system(size: MiloTypography.base, weight: .medium))
                            .foregroundStyle(palette.textPrimary)
                        Spacer()
                        MiloIconView(.CHEVRON_RIGHT, size: 14)
                            .foregroundStyle(palette.textMuted)
                            .rotationEffect(.degrees(showAdvancedConnection ? 90 : 0))
                            .animation(reduceMotion ? nil : MiloMotion.quick, value: showAdvancedConnection)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 13)
                }
                .buttonStyle(.miloRow)

                if showAdvancedConnection {
                    MiloDivider()
                    VStack(spacing: 0) {
                        let embTs = store.embeddedTailscaleStatus
                        settingsRow(L("内置 Tailscale", "Built-in Tailscale")) {
                            HStack(spacing: 8) {
                                if embTs.running {
                                    Text(embTs.selfIp.isEmpty ? L("已连接", "Connected") : embTs.selfIp)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .monospacedDigit()
                                        .foregroundStyle(palette.success)
                                } else if embTs.enabled && MiloSafeExternalURL.validatedWebURL(embTs.authUrl) != nil {
                                    MiloPillButton(title: L("去登录", "Sign In")) {
                                        MiloSafeExternalURL.open(embTs.authUrl)
                                    }
                                } else if embTs.enabled || embeddedTsBusy {
                                    Text(L("连接中…", "Connecting…"))
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.warning)
                                }
                                MiloPillButton(title: L("配置", "Options")) {
                                    withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                                        showEmbeddedTsOptions.toggle()
                                    }
                                }
                                MiloSwitch(isOn: embTs.enabled || embeddedTsBusy) {
                                    if embTs.enabled {
                                        Task { @MainActor in
                                            _ = await store.stopEmbeddedTailscale()
                                            store.showToast(L("已关闭内置 Tailscale", "Built-in Tailscale stopped"))
                                        }
                                    } else {
                                        guard !embeddedTsBusy else { return }
                                        embeddedTsBusy = true
                                        let key = embeddedTsAuthKeyDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                        let ctrl = embeddedTsControlDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                        Task { @MainActor in
                                            let res = await store.startEmbeddedTailscale(
                                                controlUrl: ctrl,
                                                authKey: key,
                                                interactive: key.isEmpty
                                            )
                                            embeddedTsBusy = false
                                            if let st = res.status, st.running {
                                                store.showToast(L("内置 Tailscale 已连接 (\(st.selfIp))", "Tailscale connected (\(st.selfIp))"))
                                            } else if let st = res.status, !st.authUrl.isEmpty {
                                                if MiloSafeExternalURL.open(st.authUrl) {
                                                    store.showToast(L("请在浏览器完成登录授权", "Complete authorization in browser"))
                                                } else {
                                                    store.showToast(L("已拦截不安全的登录链接", "Blocked unsafe login link"))
                                                }
                                            } else if !res.ok {
                                                store.showToast(res.error.isEmpty ? L("启动失败", "Failed to start") : res.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        .onAppear {
                            Task { @MainActor in
                                await store.refreshEmbeddedTailscaleStatus()
                                if embeddedTsControlDraft.isEmpty {
                                    embeddedTsControlDraft = store.embeddedTailscaleStatus.controlUrl
                                }
                            }
                        }

                        if showEmbeddedTsOptions {
                            VStack(alignment: .leading, spacing: 8) {
                                HStack(spacing: 8) {
                                    SecureField("tskey-auth-...", text: $embeddedTsAuthKeyDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .padding(8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                    TextField(L("Headscale 控制服务器（选填）", "Headscale Control URL (optional)"), text: $embeddedTsControlDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .padding(8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                    MiloPillButton(title: L("应用", "Apply")) {
                                        let key = embeddedTsAuthKeyDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                        let ctrl = embeddedTsControlDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                        embeddedTsBusy = true
                                        Task { @MainActor in
                                            let res = await store.startEmbeddedTailscale(
                                                controlUrl: ctrl,
                                                authKey: key,
                                                interactive: key.isEmpty
                                            )
                                            embeddedTsBusy = false
                                            if let st = res.status, st.running {
                                                store.showToast(L("内置 Tailscale 已连接", "Tailscale connected"))
                                            } else if let st = res.status, !st.authUrl.isEmpty {
                                                if !MiloSafeExternalURL.open(st.authUrl) {
                                                    store.showToast(L("已拦截不安全的登录链接", "Blocked unsafe login link"))
                                                }
                                            } else if !res.ok {
                                                store.showToast(res.error)
                                            }
                                        }
                                    }
                                    if embTs.running || embTs.enabled {
                                        MiloPillButton(title: L("退出账号", "Sign Out")) {
                                            Task { @MainActor in
                                                _ = await store.logoutEmbeddedTailscale()
                                                store.showToast(L("已退出内置 Tailscale", "Signed out of Tailscale"))
                                            }
                                        }
                                    }
                                }
                            }
                            .padding(.horizontal, 16)
                            .padding(.bottom, 12)
                        }

                        MiloDivider()

                        settingsRow(L("新设备需本机确认", "Require Approval for New Devices")) {
                            MiloSwitch(isOn: store.requireDeviceApproval) {
                                let next = !store.requireDeviceApproval
                                Task { @MainActor in
                                    _ = await store.setRequireDeviceApproval(next)
                                }
                            }
                        }

                        MiloDivider()
                        navRow(
                            icon: nil,
                            title: L("手动输入地址（IP / Tailscale）", "Manual Address (IP / Tailscale)"),
                            valueLabel: nil
                        ) {
                            showInternalPairHostSheet = true
                        }

                        MiloDivider()
                        navRow(
                            icon: nil,
                            title: L("中继地址", "Relay Server"),
                            valueLabel: store.liveRelayURL.isEmpty ? L("未配置", "Not Set") : store.liveRelayURL
                        ) {
                            showRelayDialog = true
                        }

                        MiloDivider()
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
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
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

                        MiloDivider()
                        settingsRow(L("显示其他电脑对话", "Show Chats from Other Hosts")) {
                            MiloSwitch(isOn: state.showOtherDevices) {
                                store.setShowOtherDevices(!state.showOtherDevices)
                            }
                        }

                        MiloDivider()
                        settingsRow(L("安全码", "Safety Code")) {
                            Text((store.liveSafetyCode ?? "").isEmpty ? L("未连接", "Not Connected") : (store.liveSafetyCode ?? ""))
                                .font(.system(size: MiloTypography.sm, design: .monospaced))
                                .foregroundStyle(palette.textSecondary)
                                .textSelection(.enabled)
                        }

                        if state.connectedDevices.contains(where: { !$0.isCurrent }) {
                            MiloDivider()
                            Button {
                                confirmRemoveOtherHosts = true
                            } label: {
                                HStack {
                                    Text(L("移除其他电脑", "Remove Other Computers"))
                                        .font(.system(size: MiloTypography.base, weight: .medium))
                                        .foregroundStyle(palette.danger)
                                    Spacer()
                                }
                                .padding(.horizontal, 16)
                                .padding(.vertical, 13)
                            }
                            .buttonStyle(.miloRow)
                        }
                    }
                    .background(palette.bgPrimary.opacity(0.45))
                }
            }
        }
    }

    // MARK: - Level-2: PROJECT_MANAGEMENT

    @ViewBuilder
    private var projectManagementScreen: some View {
        let wtMeta = SeedData.worktreeLocationMeta(state.worktreeLocationMode)

        settingsSection(L("默认存储路径", "Default Storage Path")) {
            navRow(
                icon: .FOLDER,
                title: L("新项目默认保存路径", "Default Projects Root"),
                subtitle: L("新建项目默认创建于 \(state.defaultProjectsRootPath)/<项目名>", "New projects are created in \(state.defaultProjectsRootPath)/<name>"),
                valueLabel: state.defaultProjectsRootPath
            ) {
                showRootPathDialog = true
            }
            MiloDivider()
            navRow(
                icon: .FORK,
                title: L("Worktree 目录位置", "Worktree Location"),
                subtitle: wtMeta.pathHint,
                valueLabel: wtMeta.label
            ) {
                store.openSettingsSubRoute(.WORKTREE_LOCATION)
            }
        }

        settingsSection(L("仓库与分支策略", "Git & Branch Policy")) {
            navRow(
                icon: .CODE,
                title: L("新分支命名前缀", "Branch Prefix"),
                valueLabel: state.defaultBranchPrefix
            ) {
                showBranchPrefixDialog = true
            }
            MiloDivider()
            settingsRow(L("新建项目自动初始化 Git", "Auto-Init Git on New Project")) {
                MiloSwitch(isOn: state.autoInitGitOnCreate) {
                    store.setAutoInitGitOnCreate(!state.autoInitGitOnCreate)
                }
            }
            MiloDivider()
            settingsRow(L("检出前自动同步远端", "Auto-Pull Before Checkout")) {
                MiloSwitch(isOn: state.autoPullBeforeWorktree) {
                    store.setAutoPullBeforeWorktree(!state.autoPullBeforeWorktree)
                }
            }
        }

        settingsSection(L("已托管项目 (\(state.projects.count))", "Managed Projects (\(state.projects.count))")) {
            ForEach(Array(state.projects.enumerated()), id: \.element.id) { idx, proj in
                if idx > 0 { MiloDivider() }
                let resolvedPath = proj.workspacePath.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    ? store.buildDefaultProjectPath(proj.name)
                    : proj.workspacePath
                Button {
                    store.openSettingsProjectDetail(proj.id)
                } label: {
                    HStack(spacing: 12) {
                        let accentColor = Color(hex: proj.accentColor)
                        ZStack {
                            RoundedRectangle(cornerRadius: 8.5, style: .circular)
                                .fill(accentColor.opacity(palette.isDark ? 0.18 : 0.11))
                            MiloIconView(.FOLDER, size: 16)
                                .foregroundStyle(accentColor)
                        }
                        .frame(width: 30, height: 30)

                        VStack(alignment: .leading, spacing: 2) {
                            Text(proj.name)
                                .font(.system(size: MiloTypography.base, weight: .medium))
                                .foregroundStyle(palette.textPrimary)
                                .lineLimit(1)
                            Text("\(resolvedPath) · \(proj.branch)")
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(palette.textMuted)
                                .lineLimit(1)
                                .truncationMode(.middle)
                        }
                        Spacer(minLength: 8)
                        if proj.isPinned {
                            Text(L("置顶", "Pinned"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.textSecondary)
                                .padding(.horizontal, 7)
                                .padding(.vertical, 2)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 6, style: .circular))
                        }
                        MiloIconView(.CHEVRON_RIGHT, size: 14)
                            .foregroundStyle(palette.textMuted)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                }
                .buttonStyle(.miloRow)
            }

            if !state.projects.isEmpty { MiloDivider() }

            Button {
                showCreateProjectDialog = true
            } label: {
                HStack(spacing: 8) {
                    MiloIconView(.PLUS, size: 16)
                        .foregroundStyle(palette.accent)
                    Text(L("新建并托管项目", "Create & Manage Project"))
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.accent)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 13)
            }
            .buttonStyle(.miloRow)
        }

        sectionFooter(L(
            "所有项目均映射至宿主机本地路径；修改默认保存路径仅影响后续新建项目。",
            "All projects map to local paths on your host; changing the default root affects new projects only."
        ))
    }

    // MARK: - Level-3: WORKTREE_LOCATION

    @ViewBuilder
    private var worktreeLocationScreen: some View {
        settingsSection(L("选择 Worktree 存储方案", "Choose Worktree Location")) {
            ForEach(Array(WorktreeLocationMode.allCases.enumerated()), id: \.element) { idx, mode in
                let meta = SeedData.worktreeLocationMeta(mode)
                optionCheckRow(
                    title: meta.label,
                    subtitle: "\(meta.pathHint) · \(meta.description)",
                    selected: state.worktreeLocationMode == mode,
                    showDividerAbove: idx > 0
                ) {
                    store.setWorktreeLocationMode(mode)
                }
            }
        }
        sectionFooter(L(
            "变更后对后续新派发的 Worktree 隔离任务生效，已创建的 Worktree 路径保持不变。",
            "Applies to newly created worktrees; existing worktree paths stay unchanged."
        ))
    }

    // MARK: - Level-3: PROJECT_DETAIL

    @ViewBuilder
    private var projectDetailScreen: some View {
        if let editId = state.settingsEditingProjectId,
           let proj = state.projects.first(where: { $0.id == editId }) {
            let resolvedPath = proj.workspacePath.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                ? store.buildDefaultProjectPath(proj.name)
                : proj.workspacePath
            let isDocked = state.dockItems.contains { $0.targetId == proj.id }
            let sessCount = state.sessions.filter { $0.projectId == proj.id && !$0.isArchived && $0.parentSessionId == nil }.count

            settingsSection(L("目录与分支", "Directory & Branch")) {
                navRow(
                    icon: .EDIT,
                    title: L("项目名称与说明", "Name & Description"),
                    subtitle: proj.subtitle.isEmpty ? nil : proj.subtitle,
                    valueLabel: proj.name
                ) {
                    editingProjectNameDialog = proj
                }
                MiloDivider()
                navRow(
                    icon: .FOLDER,
                    title: L("宿主机保存路径", "Host Directory"),
                    subtitle: resolvedPath,
                    valueLabel: L("修改", "Edit")
                ) {
                    editingProjectPathDialog = proj
                }
                MiloDivider()
                navRow(
                    icon: .FORK,
                    title: L("默认基准分支", "Default Base Branch"),
                    valueLabel: proj.branch
                ) {
                    editingProjectBranchDialog = proj
                }
            }

            settingsSection(L("快捷入口与工作区", "Shortcuts & Workspace")) {
                settingsRow(L("在项目列表中置顶", "Pin in Projects List")) {
                    MiloSwitch(isOn: proj.isPinned) {
                        _ = store.toggleProjectPinned(proj.id)
                    }
                }
                MiloDivider()
                settingsRow(L("固定项目到底栏", "Pin Project to Dock")) {
                    MiloSwitch(isOn: isDocked) {
                        if !isDocked {
                            let tile = PinnableTile(
                                id: "tile_\(proj.id)",
                                title: proj.name,
                                subtitle: proj.subtitle.isEmpty
                                    ? L("项目快捷入口 · \(proj.branch)", "Project shortcut · \(proj.branch)")
                                    : proj.subtitle,
                                badge: L("项目", "Project"),
                                icon: .FOLDER,
                                accentColor: proj.accentColor,
                                kind: .PROJECT,
                                targetId: proj.id
                            )
                            let ok = store.pinTileToDock(tile, insertIndex: state.dockItems.count)
                            if !ok {
                                store.showToast(L("底栏已满（最多 \(SeedData.maxDockItems) 项）", "Dock is full (max \(SeedData.maxDockItems) items)"))
                            }
                        } else {
                            _ = store.unpinDockItem("dock_\(proj.id)")
                        }
                    }
                }
                MiloDivider()
                navRow(
                    icon: .CHAT,
                    title: L("打开项目会话空间", "Open Project Workspace"),
                    valueLabel: L("\(sessCount) 个会话", "\(sessCount) chats")
                ) {
                    store.closeSettings()
                    store.openProjectOverview(proj.id, fromProjectsHub: false)
                }
            }

            settingsSection(L("危险操作", "Danger Zone")) {
                Button {
                    confirmDeleteProject = proj
                } label: {
                    HStack(spacing: 10) {
                        MiloIconView(.TRASH, size: 16)
                            .foregroundStyle(palette.danger)
                        Text(L("移除项目关联", "Remove Project"))
                            .font(.system(size: MiloTypography.base, weight: .medium))
                            .foregroundStyle(palette.danger)
                        Spacer()
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 13)
                }
                .buttonStyle(.miloRow)
            }
        } else {
            MiloSurfaceCard(padding: 24, radius: 14) {
                Text(L("未找到该项目关联，可能已被移除。", "Project not found; it may have been removed."))
                    .font(.system(size: MiloTypography.base))
                    .foregroundStyle(palette.textMuted)
                    .frame(maxWidth: .infinity, alignment: .center)
            }
        }
    }

    // MARK: - Level-2: EXECUTION

    @ViewBuilder
    private var executionScreen: some View {
        let defEffortLabel = store.formattedEffortLabel(
            provider: state.defaultProviderName,
            model: state.defaultModelName,
            effort: state.defaultReasoningEffort
        )
        let modelSummary = defEffortLabel.isEmpty
            ? state.defaultModelName
            : "\(state.defaultModelName) · \(defEffortLabel)"

        settingsSection(L("模型与安全策略", "Models & Safety Policy")) {
            navRow(
                icon: .SPARKLE,
                title: L("默认模型与推理", "Default Model & Reasoning"),
                valueLabel: modelSummary
            ) {
                store.openSettingsSubRoute(.DEFAULT_MODEL)
            }
            MiloDivider()
            navRow(
                icon: .LOCK,
                title: L("新会话默认权限", "Default Permission"),
                valueLabel: SeedData.permissionMeta(state.defaultModelPermission).label
            ) {
                store.openSettingsSubRoute(.DEFAULT_PERMISSION)
            }
        }

        settingsSection(L("会话运行中发送方式", "Mid-Turn Send Mode")) {
            ForEach(Array(MidTurnSendMode.allCases.enumerated()), id: \.element) { idx, mode in
                optionCheckRow(
                    title: mode.label,
                    subtitle: mode.hint,
                    selected: state.midTurnSendMode == mode,
                    showDividerAbove: idx > 0
                ) {
                    store.setMidTurnSendMode(mode)
                }
            }
        }

        settingsSection(L("代码工作区隔离", "Workspace Isolation")) {
            let isoRows: [(WorkspaceIsolationMode, String, String)] = [
                (.WORKTREE, "Git Worktree", L("为并行任务自动创建独立 Git Worktree，互不污染主分支", "Automatically isolate parallel tasks in separate Git worktrees")),
                (.LOCAL, L("本地分支", "Local Branch"), L("直接在宿主机当前分支执行修改，适合单线快速迭代", "Edit directly on your current branch for fast single-thread iteration"))
            ]
            ForEach(Array(isoRows.enumerated()), id: \.element.0) { idx, item in
                optionCheckRow(
                    title: item.1,
                    subtitle: item.2,
                    selected: state.defaultWorkspaceIsolation == item.0,
                    showDividerAbove: idx > 0
                ) {
                    store.setDefaultWorkspaceIsolation(item.0)
                }
            }
        }

        sectionFooter(L(
            "以上默认值仅作用于新发起的对话；已有会话仍可在输入框胶囊内单独切换。",
            "Defaults apply to new chats; existing threads can be switched independently in the composer."
        ))
    }

    // MARK: - Level-3: DEFAULT_MODEL

    @ViewBuilder
    private var defaultModelScreen: some View {
        let activeOpt = store.modelOptionFor(providerName: state.defaultProviderName, modelName: state.defaultModelName)
        let supportedEfforts = activeOpt?.supportedEfforts ?? [.LOW, .MEDIUM, .HIGH]

        if !supportedEfforts.isEmpty || activeOpt?.supportsFastMode == true {
            settingsSection(supportedEfforts.isEmpty ? L("输出通道", "Output Lane") : L("默认推理强度", "Default Reasoning Effort")) {
                ForEach(Array(supportedEfforts.enumerated()), id: \.element) { idx, eff in
                    let meta = SeedData.effortMeta(eff)
                    optionCheckRow(
                        title: SeedData.effortLabel(for: eff, provider: state.defaultProviderName),
                        subtitle: meta.hint,
                        selected: state.defaultReasoningEffort == eff,
                        showDividerAbove: idx > 0
                    ) {
                        store.setDefaultModelSelection(
                            providerName: state.defaultProviderName,
                            modelName: state.defaultModelName,
                            effort: eff
                        )
                    }
                }
                if activeOpt?.supportsFastMode == true {
                    if !supportedEfforts.isEmpty { MiloDivider() }
                    let rawHint = (activeOpt?.fastModeHint ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    let fastSub = rawHint.isEmpty
                        ? L("开启后优先分配低延迟算力通道", "Prioritize low-latency fast compute lane")
                        : MiloL10n.localize(rawHint)
                    settingsRow(L("Fast 极速输出通道", "Fast Mode"), subtitle: fastSub) {
                        MiloSwitch(isOn: state.defaultFastMode) {
                            store.setDefaultModelSelection(
                                providerName: state.defaultProviderName,
                                modelName: state.defaultModelName,
                                fastMode: !state.defaultFastMode
                            )
                        }
                    }
                }
            }
        }

        ForEach(store.availableProviders, id: \.self) { providerName in
            let models = store.modelCatalog.filter { $0.provider == providerName }
            if !models.isEmpty {
                settingsSection(providerName) {
                    ForEach(Array(models.enumerated()), id: \.element.id) { idx, opt in
                        let selected = opt.provider == state.defaultProviderName && opt.name == state.defaultModelName
                        let ctxBadge = opt.contextWindowTokens > 0 ? store.formatTokenCount(opt.contextWindowTokens) : nil
                        optionCheckRow(
                            title: opt.name,
                            subtitle: opt.tag.isEmpty ? nil : MiloL10n.localize(opt.tag),
                            selected: selected,
                            providerLogo: opt.provider,
                            rightBadge: ctxBadge,
                            showDividerAbove: idx > 0
                        ) {
                            store.setDefaultModelSelection(providerName: opt.provider, modelName: opt.name)
                        }
                    }
                }
            }
        }
    }

    // MARK: - Level-3: DEFAULT_PERMISSION

    @ViewBuilder
    private var defaultPermissionScreen: some View {
        settingsSection(L("代理工具执行权限", "Agent Tool Permission")) {
            ForEach(Array(ModelPermission.allCases.enumerated()), id: \.element) { idx, perm in
                let meta = SeedData.permissionMeta(perm)
                optionCheckRow(
                    title: meta.label,
                    subtitle: meta.hint,
                    selected: state.defaultModelPermission == perm,
                    showDividerAbove: idx > 0
                ) {
                    store.setDefaultPermission(perm)
                }
            }
        }
    }

    // MARK: - Level-2: DATA_STORAGE

    @ViewBuilder
    private var dataStorageScreen: some View {
        let archivedCount = store.archivedSessions().count

        settingsSection(L("对话归档", "Archive")) {
            navRow(
                icon: .ARCHIVE,
                title: L("已归档对话", "Archived Chats"),
                valueLabel: L("\(archivedCount) 条会话", "\(archivedCount) threads")
            ) {
                store.openSettingsSubRoute(.ARCHIVED_SESSIONS)
            }
        }

        settingsSection(L("本机存储", "Local Storage")) {
            Button {
                let cleared = store.clearMobileLocalCache()
                store.showToast(cleared ? L("已清理本地缓存", "Local cache cleared") : L("暂无可清理缓存", "No cache to clear"))
            } label: {
                HStack(spacing: 12) {
                    MiloIconView(.TRASH, size: 17)
                        .foregroundStyle(palette.textSecondary)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(L("清理本地缓存", "Clear Local Cache"))
                            .font(.system(size: MiloTypography.base, weight: .medium))
                            .foregroundStyle(palette.textPrimary)
                        Text(L("仅清除图片缩略图与临时渲染缓存", "Clears only thumbnails and temporary render caches"))
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                    }
                    Spacer()
                    Text(store.localCacheSizeLabel())
                        .font(.system(size: MiloTypography.sm, weight: .medium).monospacedDigit())
                        .foregroundStyle(palette.textMuted)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 13)
            }
            .buttonStyle(.miloRow)

            MiloDivider()

            settingsRow(L("重置演示数据", "Reset Demo Data")) {
                Button {
                    confirmResetDemo = true
                } label: {
                    Text(L("重置演示数据", "Reset Demo Data"))
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.danger)
                        .padding(.horizontal, 12)
                        .frame(height: 32)
                        .background(palette.dangerSoft, in: Capsule(style: .circular))
                }
                .buttonStyle(.miloPlain)
            }
        }

        sectionFooter(L(
            "源码、工作区分支与完整会话记录均保存在个人电脑/宿主机上，应用仅缓存临时视图索引。",
            "Source code, branches, and full histories live on your host computer; the app stores only temporary caches."
        ))
    }

    // MARK: - Level-3: ARCHIVED_SESSIONS

    @ViewBuilder
    private var archivedSessionsScreen: some View {
        let archived = store.archivedSessions()

        settingsSection(L("已归档会话 (\(archived.count))", "Archived Threads (\(archived.count))")) {
            if archived.isEmpty {
                Text(L(
                    "暂无已归档对话\n在侧栏或会话右上角菜单归档的对话会收纳于此。",
                    "No archived chats\nThreads you archive from the drawer or menu appear here."
                ))
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textMuted)
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
                .padding(.horizontal, 20)
                .padding(.vertical, 28)
            } else {
                ForEach(Array(archived.enumerated()), id: \.element.id) { idx, sess in
                    if idx > 0 { MiloDivider() }
                    HStack(spacing: 10) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(sess.title)
                                .font(.system(size: MiloTypography.base, weight: .medium))
                                .foregroundStyle(palette.textPrimary)
                                .lineLimit(1)
                            let lockTag = sess.isLocked ? L("已锁定 · ", "Locked · ") : ""
                            let groupTag = MiloL10n.localize(sess.groupLabel)
                            Text(L("\(lockTag)\(groupTag) · \(sess.messages.count) 条消息", "\(lockTag)\(groupTag) · \(sess.messages.count) msgs"))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                                .lineLimit(1)
                        }
                        Spacer(minLength: 8)

                        if sess.isLocked {
                            Button {
                                _ = store.toggleSessionLocked(sess.id)
                                store.showToast(L("已解除聊天锁", "Thread unlocked"))
                            } label: {
                                Text(L("解锁", "Unlock"))
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(palette.textSecondary)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                            }
                            .buttonStyle(.miloPlain)
                        }

                        Button {
                            _ = store.toggleSessionArchived(sess.id)
                            store.showToast(L("已恢复对话", "Chat restored"))
                        } label: {
                            Text(L("恢复", "Restore"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.textPrimary)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                        }
                        .buttonStyle(.miloPlain)

                        Button {
                            if sess.isLocked {
                                store.showToast(L("该聊天已锁定，请先解锁后再删除", "This thread is locked; unlock it first"))
                            } else {
                                confirmDeleteArchivedSession = sess
                            }
                        } label: {
                            Text(L("删除", "Delete"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(sess.isLocked ? palette.textMuted : palette.danger)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(sess.isLocked ? palette.bgElevated : palette.dangerSoft, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                }
            }
        }
    }

    // MARK: - Level-2: ABOUT

    @ViewBuilder
    private var aboutScreen: some View {
        let appVersion = (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "2.35.22"
        let appBuild = (Bundle.main.infoDictionary?["CFBundleVersion"] as? String) ?? "93"
        let activeHost = store.hostById(store.currentHostId())

        MiloSurfaceCard(padding: 18, radius: 14) {
            HStack(spacing: 14) {
                MiloBrandEmblemView(size: 48, framed: true)
                VStack(alignment: .leading, spacing: 3) {
                    Text("Milo")
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text(L("版本 v\(appVersion) (Build \(appBuild))", "Version v\(appVersion) (Build \(appBuild))"))
                        .font(.system(size: MiloTypography.sm).monospacedDigit())
                        .foregroundStyle(palette.textSecondary)
                }
                Spacer()
            }
        }

        settingsSection(L("连接信息", "Connection")) {
            settingsRow(L("连接模式", "Connection Mode")) {
                Text(store.isDaemonConnected ? L("宿主机 E2EE", "Host E2EE") : L("未配对宿主机", "Host Unpaired"))
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(store.isDaemonConnected ? palette.textPrimary : palette.textMuted)
            }
            MiloDivider()
            settingsRow(L("当前主机", "Active Host")) {
                Text(activeHost?.name ?? L("未配对", "Unpaired"))
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(palette.textPrimary)
            }
        }
    }

    // MARK: - Level-3 & Level-4 Monochrome Dialog Overlays

    @ViewBuilder
    private var monochromeDialogsOverlay: some View {
        if showCustomColorDialog {
            SettingsMonochromeCustomColorDialog(
                initialHex: palette.userBubbleHex,
                onApply: { chosenHex in
                    store.setCustomThemeColorHex(chosenHex)
                    showCustomColorDialog = false
                },
                onCancel: {
                    showCustomColorDialog = false
                }
            )
            .zIndex(30)
        }

        if showRootPathDialog {
            SettingsMonochromeTextEditorDialog(
                title: L("新项目默认保存路径", "Default Projects Root"),
                fieldLabel: L("宿主机工作区根目录", "Host Workspace Root"),
                initialValue: state.defaultProjectsRootPath,
                placeholder: L("例如：~/Workspace 或 /srv/repos", "e.g. ~/Workspace or /srv/repos"),
                presets: ["~/Workspace", "~/Projects", "~/Documents", "~/Code", "/srv/repos"],
                onConfirm: { newPath in
                    store.setDefaultProjectsRootPath(newPath)
                    store.showToast(L("默认保存路径已设为 \(state.defaultProjectsRootPath)", "Default root set to \(state.defaultProjectsRootPath)"))
                    showRootPathDialog = false
                },
                onCancel: {
                    showRootPathDialog = false
                }
            )
            .zIndex(30)
        }

        if showBranchPrefixDialog {
            SettingsMonochromeTextEditorDialog(
                title: L("新分支命名前缀", "Branch Prefix"),
                fieldLabel: L("Git 分支前缀", "Git Branch Prefix"),
                initialValue: state.defaultBranchPrefix,
                placeholder: L("例如：feat/ 或 ai/", "e.g. feat/ or ai/"),
                presets: ["feat/", "ai/", "dev/", "fix/", "task/"],
                onConfirm: { prefix in
                    store.setDefaultBranchPrefix(prefix)
                    store.showToast(L("新分支前缀已设为 \(state.defaultBranchPrefix)", "Branch prefix set to \(state.defaultBranchPrefix)"))
                    showBranchPrefixDialog = false
                },
                onCancel: {
                    showBranchPrefixDialog = false
                }
            )
            .zIndex(30)
        }

        if showRelayDialog {
            SettingsMonochromeTextEditorDialog(
                title: L("中继地址", "Relay Server"),
                fieldLabel: L("自定义中继服务器", "Custom Relay URL"),
                initialValue: store.liveRelayURL,
                placeholder: "wss://relay.example.com/v1/relay/host",
                confirmLabel: L("保存", "Save"),
                onConfirm: { urlVal in
                    showRelayDialog = false
                    Task { @MainActor in
                        let ok = await store.configureRelay(relayUrl: urlVal)
                        store.showToast(ok ? L("已保存中继地址", "Relay URL saved") : L("保存失败", "Failed to save"))
                    }
                },
                onCancel: {
                    showRelayDialog = false
                }
            )
            .zIndex(30)
        }

        if showCreateProjectDialog {
            SettingsMonochromeProjectFormDialog(
                title: L("新建并托管项目", "Create & Manage Project"),
                defaultRootHint: state.defaultProjectsRootPath,
                confirmLabel: L("创建项目", "Create"),
                onConfirm: { name, desc in
                    let created = store.createProjectRecordOnly(name: name, subtitle: desc)
                    store.showToast(L("已创建项目至 \(created.workspacePath)", "Created project at \(created.workspacePath)"))
                    showCreateProjectDialog = false
                },
                onCancel: {
                    showCreateProjectDialog = false
                }
            )
            .zIndex(30)
        }

        if let proj = editingProjectNameDialog {
            SettingsMonochromeProjectFormDialog(
                title: L("项目名称与说明", "Name & Description"),
                initialName: proj.name,
                initialDescription: proj.subtitle,
                confirmLabel: L("保存", "Save"),
                onConfirm: { name, desc in
                    store.updateProjectDetails(proj.id, name: name, subtitle: desc)
                    store.showToast(L("已更新项目信息", "Project updated"))
                    editingProjectNameDialog = nil
                },
                onCancel: {
                    editingProjectNameDialog = nil
                }
            )
            .zIndex(30)
        }

        if let proj = editingProjectPathDialog {
            let resolvedPath = proj.workspacePath.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                ? store.buildDefaultProjectPath(proj.name)
                : proj.workspacePath
            SettingsMonochromeTextEditorDialog(
                title: L("宿主机保存路径", "Host Directory"),
                fieldLabel: L("完整工作区路径", "Full Workspace Path"),
                initialValue: resolvedPath,
                placeholder: store.buildDefaultProjectPath(proj.name),
                presets: [
                    store.buildDefaultProjectPath(proj.name),
                    "~/Workspace/\(proj.name)",
                    "~/Projects/\(proj.name)"
                ],
                onConfirm: { newPath in
                    _ = store.updateProjectWorkspacePath(proj.id, newPath: newPath)
                    store.showToast(L("已更新项目保存路径", "Project directory updated"))
                    editingProjectPathDialog = nil
                },
                onCancel: {
                    editingProjectPathDialog = nil
                }
            )
            .zIndex(30)
        }

        if let proj = editingProjectBranchDialog {
            SettingsMonochromeTextEditorDialog(
                title: L("默认基准分支", "Default Base Branch"),
                fieldLabel: L("Git 分支名", "Git Branch Name"),
                initialValue: proj.branch,
                placeholder: "main / master / develop",
                presets: ["main", "master", "develop", "release"],
                onConfirm: { br in
                    if store.updateProjectBranch(proj.id, newBranch: br) {
                        store.showToast(L("基准分支已设为 \(br)", "Base branch set to \(br)"))
                    }
                    editingProjectBranchDialog = nil
                },
                onCancel: {
                    editingProjectBranchDialog = nil
                }
            )
            .zIndex(30)
        }

        if let proj = confirmDeleteProject {
            let resolvedPath = proj.workspacePath.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                ? store.buildDefaultProjectPath(proj.name)
                : proj.workspacePath
            SettingsMonochromeConfirmDialog(
                title: L("移除「\(proj.name)」关联？", "Remove \"\(proj.name)\"?"),
                message: L(
                    "仅从应用列表移除项目映射，不会删除宿主机 \(resolvedPath) 中的代码或 Git 历史；原项目会话将安全迁回独立对话。",
                    "Removes the project from Milo without deleting files or Git history in \(resolvedPath). Threads move to standalone chats."
                ),
                confirmLabel: L("移除关联", "Remove"),
                isDestructive: true,
                onConfirm: {
                    _ = store.deleteProject(proj.id, deleteInnerSessions: false)
                    store.showToast(L("已移除项目「\(proj.name)」关联", "Removed project \"\(proj.name)\""))
                    confirmDeleteProject = nil
                },
                onCancel: {
                    confirmDeleteProject = nil
                }
            )
            .zIndex(35)
        }

        if let sess = confirmDeleteArchivedSession {
            SettingsMonochromeConfirmDialog(
                title: L("彻底删除「\(sess.title)」？", "Delete \"\(sess.title)\" Permanently?"),
                message: L("删除后无法恢复该归档对话中的消息记录。", "Messages in this archived thread cannot be recovered after deletion."),
                confirmLabel: L("彻底删除", "Delete Permanently"),
                isDestructive: true,
                onConfirm: {
                    _ = store.deleteSession(sess.id)
                    store.showToast(L("已删除", "Deleted"))
                    confirmDeleteArchivedSession = nil
                },
                onCancel: {
                    confirmDeleteArchivedSession = nil
                }
            )
            .zIndex(35)
        }

        if confirmRemoveOtherHosts {
            SettingsMonochromeConfirmDialog(
                title: L("移除其他电脑", "Remove Other Computers"),
                message: L("将移除除当前外已保存的其他电脑记录。", "Remove all saved hosts except the current one."),
                confirmLabel: L("移除", "Remove"),
                isDestructive: true,
                onConfirm: {
                    let removed = store.signOutOtherDevices()
                    store.showToast(L("已移除 \(removed) 台其他电脑", "Removed \(removed) other host(s)"))
                    confirmRemoveOtherHosts = false
                },
                onCancel: {
                    confirmRemoveOtherHosts = false
                }
            )
            .zIndex(35)
        }

        if confirmResetDemo {
            SettingsMonochromeConfirmDialog(
                title: L("恢复初始完整演示数据？", "Reset to Initial Demo Data?"),
                message: L("将清空当前自定义对话、Bot 与项目修改，并恢复默认种子数据。", "This clears your custom chats, Bots, and project edits and restores default seed data."),
                confirmLabel: L("确认重置", "Reset"),
                isDestructive: true,
                onConfirm: {
                    store.resetDemoData()
                    store.showToast(L("已恢复初始演示数据", "Demo data restored"))
                    confirmResetDemo = false
                },
                onCancel: {
                    confirmResetDemo = false
                }
            )
            .zIndex(35)
        }

        if let provider = editingProviderConfigName {
            let cfg = store.providerConfigs[provider]
            let sub = state.providerSubscriptions.first { $0.provider == provider }
            let hasKey = (cfg?.hasApiKey == true) || (sub?.hasApiKey == true)
            let initBase: String = {
                if let b = cfg?.baseUrl, !b.isEmpty { return b }
                if let b = sub?.baseUrl, !b.isEmpty { return b }
                if provider == "Ollama" { return "http://127.0.0.1:11434" }
                if provider == "Custom" { return "https://api.openai.com/v1" }
                return ""
            }()
            let initModels = cfg?.customModels.joined(separator: ", ") ?? ""
            SettingsMonochromeProviderConfigDialog(
                provider: provider,
                existingHasApiKey: hasKey,
                initialBaseUrl: initBase,
                initialCustomModels: initModels,
                isSaving: savingProviderConfig,
                onSave: { apiKey, baseUrl, customModels, clearApiKey in
                    savingProviderConfig = true
                    Task { @MainActor in
                        let effectiveDefault = customModels.first ?? (cfg?.defaultModel ?? "")
                        let res = await store.configureProviderDetailed(
                            provider: provider,
                            apiKey: clearApiKey ? nil : apiKey,
                            baseUrl: baseUrl,
                            defaultModel: effectiveDefault,
                            customModels: customModels,
                            clearApiKey: clearApiKey,
                            enabled: true
                        )
                        savingProviderConfig = false
                        store.showToast(
                            res.ok
                                ? L("已保存 \(provider) 配置", "Saved \(provider) configuration")
                                : (res.error ?? L("保存失败", "Failed to save"))
                        )
                        if res.ok {
                            editingProviderConfigName = nil
                        }
                    }
                },
                onCancel: {
                    editingProviderConfigName = nil
                }
            )
            .zIndex(32)
        }

        if showOpenCodeDialog {
            SettingsMonochromeOpenCodeDialog(
                loading: openCodeLoading,
                saving: openCodeSaving,
                configPath: openCodeConfigPath,
                availableModels: openCodeAvailableModels,
                modelDraft: $openCodeModelDraft,
                smallModelDraft: $openCodeSmallModelDraft,
                onToast: { msg in store.showToast(msg) },
                onSave: {
                    openCodeSaving = true
                    Task { @MainActor in
                        let res = await store.saveOpenCodeConfig(
                            model: openCodeModelDraft.trimmingCharacters(in: .whitespacesAndNewlines),
                            smallModel: openCodeSmallModelDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                        )
                        openCodeSaving = false
                        store.showToast(
                            res.ok
                                ? L("已更新 OpenCode 模型配置", "Updated OpenCode model config")
                                : (res.error ?? L("保存失败", "Failed to save"))
                        )
                        if res.ok {
                            showOpenCodeDialog = false
                        }
                    }
                },
                onCancel: {
                    showOpenCodeDialog = false
                }
            )
            .zIndex(32)
        }

        if let authConfirm = pendingAuthLinkConfirm {
            SettingsMonochromeConfirmDialog(
                title: L("\(authConfirm.provider) 账户登录", "\(authConfirm.provider) Sign In"),
                message: L(
                    "宿主机已生成登录链接，可在浏览器打开完成授权，完成后返回点击刷新。",
                    "Host generated a login link. Open in browser to authorize, then refresh."
                ),
                confirmLabel: L("打开登录页", "Open Link"),
                isDestructive: false,
                onConfirm: {
                    let link = authConfirm.url
                    pendingAuthLinkConfirm = nil
                    if !MiloSafeExternalURL.open(link) {
                        store.showToast(L("无法打开浏览器", "Unable to open browser"))
                    }
                },
                onCancel: {
                    pendingAuthLinkConfirm = nil
                }
            )
            .zIndex(35)
        }
    }

    private func openOpenCodeConfigDialog() {
        openCodeLoading = true
        openCodeConfigPath = ""
        openCodeModelDraft = ""
        openCodeSmallModelDraft = ""
        openCodeAvailableModels = []
        showOpenCodeDialog = true
        Task { @MainActor in
            let cfg = await store.fetchOpenCodeConfig()
            openCodeLoading = false
            if let cfg {
                openCodeConfigPath = cfg.configPath
                openCodeModelDraft = cfg.model
                openCodeSmallModelDraft = cfg.smallModel
                var list = cfg.availableModels
                if !cfg.model.isEmpty && !list.contains(cfg.model) { list.insert(cfg.model, at: 0) }
                if !cfg.smallModel.isEmpty && !list.contains(cfg.smallModel) { list.append(cfg.smallModel) }
                openCodeAvailableModels = list
            } else {
                let catalogModels = store.modelCatalog.filter { $0.provider == "OpenCode" }.map {
                    let s = ($0.slug ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    return s.isEmpty ? $0.name : s
                }
                openCodeAvailableModels = catalogModels
                if openCodeModelDraft.isEmpty { openCodeModelDraft = catalogModels.first ?? "" }
            }
        }
    }

    // MARK: - Shared Android-Matched Settings Primitives

    private func chatFontScaleLabel(_ scale: ChatFontScale) -> String {
        switch scale {
        case .COMPACT: return L("紧凑", "Compact")
        case .STANDARD: return L("标准", "Standard")
        case .LARGE: return L("大号", "Large")
        }
    }

    @ViewBuilder
    private func settingsSection<Content: View>(_ title: String, @ViewBuilder content: @escaping () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title)
                .font(.system(size: MiloTypography.sm, weight: .semibold))
                .foregroundStyle(palette.textSecondary)
                .padding(.horizontal, 2)
            MiloSurfaceCard(padding: 0, radius: 14) {
                VStack(spacing: 0) {
                    content()
                }
            }
        }
    }

    @ViewBuilder
    private func sectionFooter(_ text: String) -> some View {
        Text(text)
            .font(.system(size: MiloTypography.xs))
            .foregroundStyle(palette.textMuted)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 4)
            .padding(.top, -8)
    }

    @ViewBuilder
    private func settingsRow<Trailing: View>(
        _ title: String,
        subtitle: String? = nil,
        @ViewBuilder trailing: () -> Trailing
    ) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.system(size: MiloTypography.base))
                    .foregroundStyle(palette.textPrimary)
                if let subtitle, !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: 8)
            trailing()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 13)
    }

    @ViewBuilder
    private func navRow(
        icon: MiloIcon?,
        title: String,
        subtitle: String? = nil,
        valueLabel: String?,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                if let icon {
                    ZStack {
                        RoundedRectangle(cornerRadius: 8, style: .circular)
                            .fill(palette.bgElevated)
                        MiloIconView(icon, size: 15)
                            .foregroundStyle(palette.textSecondary)
                    }
                    .frame(width: 28, height: 28)
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                    if let subtitle, !subtitle.isEmpty {
                        Text(subtitle)
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .lineLimit(2)
                    }
                }

                Spacer(minLength: 8)

                if let valueLabel, !valueLabel.isEmpty {
                    Text(valueLabel)
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textMuted)
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .frame(maxWidth: 200, alignment: .trailing)
                }

                MiloIconView(.CHEVRON_RIGHT, size: 14)
                    .foregroundStyle(palette.textMuted)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 13)
        }
        .buttonStyle(.miloRow(cornerRadius: 0))
    }

    @ViewBuilder
    private func optionCheckRow(
        title: String,
        subtitle: String? = nil,
        selected: Bool,
        providerLogo: String? = nil,
        rightBadge: String? = nil,
        showDividerAbove: Bool = false,
        action: @escaping () -> Void
    ) -> some View {
        VStack(spacing: 0) {
            if showDividerAbove { MiloDivider() }
            Button(action: action) {
                HStack(spacing: 12) {
                    if let providerLogo {
                        ZStack {
                            RoundedRectangle(cornerRadius: 8, style: .circular)
                                .fill(palette.bgElevated)
                            ProviderLogoView(provider: providerLogo, size: 17)
                        }
                        .frame(width: 30, height: 30)
                    }

                    VStack(alignment: .leading, spacing: 2) {
                        Text(title)
                            .font(.system(size: MiloTypography.base, weight: selected ? .semibold : .regular))
                            .foregroundStyle(palette.textPrimary)
                        if let subtitle, !subtitle.isEmpty {
                            Text(subtitle)
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }

                    Spacer(minLength: 8)

                    if let rightBadge, !rightBadge.isEmpty {
                        Text(rightBadge)
                            .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                            .foregroundStyle(palette.textSecondary)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .background(palette.bgElevated, in: Capsule(style: .circular))
                    }

                    ZStack {
                        Circle()
                            .fill(selected ? palette.accent : Color.clear)
                            .overlay(
                                Circle().stroke(selected ? palette.accent : palette.borderStrong, lineWidth: 1.4)
                            )
                        if selected {
                            MiloIconView(.CHECK, size: 12)
                                .foregroundStyle(palette.onAccent)
                        }
                    }
                    .frame(width: 20, height: 20)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
            }
            .buttonStyle(.miloRow(cornerRadius: 0))
        }
    }

    @ViewBuilder
    private func segmentedRow<T: Hashable>(
        title: String,
        options: [(T, String)],
        selected: T,
        subtitle: String? = nil,
        onSelect: @escaping (T) -> Void
    ) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title)
                .font(.system(size: MiloTypography.base))
                .foregroundStyle(palette.textPrimary)

            HStack(spacing: 4) {
                ForEach(options, id: \.0) { value, label in
                    let active = value == selected
                    Button {
                        onSelect(value)
                    } label: {
                        Text(label)
                            .font(.system(size: MiloTypography.sm, weight: active ? .semibold : .medium))
                            .foregroundStyle(active ? palette.textPrimary : palette.textSecondary)
                            .frame(maxWidth: .infinity)
                            .frame(height: 32)
                            .background(
                                active ? palette.segmentedActive : Color.clear,
                                in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular)
                                    .stroke(active ? palette.border : Color.clear, lineWidth: 0.8)
                            )
                    }
                    .buttonStyle(.miloPlain(cornerRadius: MiloRadius.sm))
                }
            }
            .padding(3)
            .background(palette.segmentedTrack, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))

            if let subtitle, !subtitle.isEmpty {
                Text(subtitle)
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
                    .fixedSize(horizontal: false, vertical: true)
            }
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
        .background(palette.bgElevated, in: Capsule(style: .circular))
    }

    nonisolated internal static func isTailscaleRemoteAddr(_ rawAddr: String?) -> Bool {
        guard var host = rawAddr?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !host.isEmpty else {
            return false
        }
        if host.hasPrefix("["), let closeIdx = host.firstIndex(of: "]") {
            host = String(host[host.index(after: host.startIndex)..<closeIdx])
        } else if host.filter({ $0 == ":" }).count == 1, let colonIdx = host.lastIndex(of: ":") {
            host = String(host[..<colonIdx])
        }
        if host.hasPrefix("fd7a:115c:a1e0:") { return true }
        let parts = host.split(separator: ".").compactMap { Int($0) }
        return parts.count == 4 && parts[0] == 100 && (64...127).contains(parts[1])
    }

    nonisolated internal static func friendlyDeviceTransport(_ raw: String?, remoteAddr: String? = nil) -> String {
        let upper = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if upper.contains("TAILSCALE") || isTailscaleRemoteAddr(remoteAddr) {
            return L("已连接 · Tailscale 组网", "Connected · Tailscale")
        }
        if upper.contains("SSH") { return L("已连接 · SSH 隧道", "Connected · SSH") }
        if upper.contains("RELAY") { return L("已连接 · 加密中继", "Connected · Relay") }
        if upper.contains("TUNNEL") { return L("已连接 · Cloudflare 隧道", "Connected · Tunnel") }
        if upper.contains("USB") || upper.contains("LOCAL") { return L("已连接 · 本机/USB", "Connected · Local/USB") }
        if upper.contains("LAN") || upper.contains("WIFI") { return L("已连接 · 局域网直连", "Connected · Wi-Fi") }
        return L("已连接", "Connected")
    }
}
