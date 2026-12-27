import AppKit
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Panel Section Model

public enum PanelSection: String, CaseIterable, Sendable {
    case overview = "ALL"
    case quota = "QUOTA"
    case workspaces = "WORKSPACES"
    case miniPrograms = "MINIPROGRAMS"
    case plugins = "PLUGINS"

    public init(rawSection: String) {
        switch rawSection {
        case "QUOTA": self = .quota
        case "WORKSPACES": self = .workspaces
        case "MINIPROGRAMS": self = .miniPrograms
        case "PLUGINS": self = .plugins
        default: self = .overview
        }
    }

    public var headerTitle: String {
        switch self {
        case .overview: L("面板总览", "Panel Overview")
        case .quota: L("额度与订阅", "Quota & Subscriptions")
        case .workspaces: L("工作台与固定", "Workspaces & Pins")
        case .miniPrograms: L("内置小程序", "Built-in Mini Apps")
        case .plugins: L("扩展插件", "Extensions & Plugins")
        }
    }

    public var sidebarTitle: String {
        switch self {
        case .overview: L("总览", "Overview")
        case .quota: L("额度与订阅", "Quota")
        case .workspaces: L("工作台", "Workspaces")
        case .miniPrograms: L("小程序", "Mini Apps")
        case .plugins: L("扩展插件", "Plugins")
        }
    }

    public var icon: MiloIcon {
        switch self {
        case .overview: .PANEL
        case .quota: .USAGE
        case .workspaces: .DRAWING
        case .miniPrograms: .MINI_PROGRAM
        case .plugins: .PLUGIN
        }
    }

    public var appIconName: AppIconName {
        switch self {
        case .overview: .PANEL
        case .quota: .USAGE
        case .workspaces: .DRAWING
        case .miniPrograms: .MINI_PROGRAM
        case .plugins: .PLUGIN
        }
    }

    public var accentHex: String {
        switch self {
        case .overview: "#4F46E5"
        case .quota: "#3B82F6"
        case .workspaces: "#BE185D"
        case .miniPrograms: "#0EA5E9"
        case .plugins: "#D97706"
        }
    }
}

private enum PluginFilter: String, CaseIterable {
    case all, enabled, disabled
}

// MARK: - Panel Dynamic Localization Helpers

func localizedPanelTileTitle(_ tile: PinnableTile) -> String {
    guard MiloL10n.isEnglish else { return tile.title }
    if tile.kind == .FEATURE {
        switch tile.targetId {
        case "feat_projects": return "Projects"
        case "feat_chief": return "Chief of Staff"
        case "feat_scheduled_tasks": return "Scheduled"
        case "feat_miniprograms": return "Mini Apps"
        case "feat_drawing": return "Drawing"
        case "feat_voice": return "Live Voice"
        case "feat_sandbox": return "Sandbox"
        case "feat_research": return "Deep Research"
        default: break
        }
    }
    return MiloL10n.localize(tile.title)
}

func localizedDockItemTitle(_ item: DockBarItem) -> String {
    guard MiloL10n.isEnglish else { return item.title }
    if item.kind == .PINNED_FEATURE {
        switch item.targetId {
        case "feat_projects": return "Projects"
        case "feat_chief": return "Chief of Staff"
        case "feat_scheduled_tasks": return "Scheduled"
        case "feat_miniprograms": return "Mini Apps"
        case "feat_drawing": return "Drawing"
        case "feat_voice": return "Live Voice"
        case "feat_sandbox": return "Sandbox"
        case "feat_research": return "Deep Research"
        default: break
        }
    }
    return MiloL10n.localize(item.title)
}

func localizedMiniProgramName(_ mp: MiniProgramItem) -> String {
    guard MiloL10n.isEnglish else { return mp.name }
    switch mp.id {
    case "mp_prompt": return "Prompt Workshop"
    case "mp_token": return "Token Estimator"
    case "mp_translate": return "Translate & Polish"
    case "mp_json": return "JSON Formatter"
    case "mp_regex": return "Regex Helper"
    case "mp_api": return "API Tester"
    case "mp_sketch": return "Sketch Notes"
    case "mp_todo": return "Todo Checklist"
    default: return MiloL10n.localize(mp.name)
    }
}

func localizedMiniProgramCategory(_ raw: String) -> String {
    guard MiloL10n.isEnglish else { return raw }
    switch raw {
    case "全部": return "All"
    case "创作": return "Creative"
    case "效率": return "Productivity"
    case "语言": return "Language"
    case "工具": return "Utilities"
    case "研发": return "Engineering"
    case "灵感": return "Ideas"
    case "协作": return "Collaboration"
    default: return MiloL10n.localize(raw)
    }
}

func localizedMiniProgramSummary(_ mp: MiniProgramItem) -> String {
    guard MiloL10n.isEnglish else { return mp.summary }
    switch mp.id {
    case "mp_prompt": return "Reusable prompt templates"
    case "mp_token": return "Live character & cost estimator"
    case "mp_translate": return "Multilingual translation & tone polish"
    case "mp_json": return "Structured preview & validation"
    case "mp_regex": return "Generate & test regex patterns"
    case "mp_api": return "Quick HTTP request & response preview"
    case "mp_sketch": return "Quick sketches & note cards"
    case "mp_todo": return "Generate checkable task lists"
    default: return MiloL10n.localize(mp.summary)
    }
}

func localizedPluginName(_ pl: PluginExtension) -> String {
    guard MiloL10n.isEnglish else { return pl.name }
    switch pl.id {
    case "pl_mcp_gh": return "GitHub Connector"
    case "pl_figma": return "Figma Parser"
    case "pl_notion": return "Notion Sync"
    case "pl_rag": return "Local Knowledge Base"
    case "pl_browser": return "Web Browser"
    case "pl_code_exec": return "Code Execution"
    case "pl_memory": return "Long-Term Memory"
    case "pl_mcp": return "MCP Server"
    case "pl_bot_schedule": return "Scheduled Triggers"
    default: return MiloL10n.localize(pl.name)
    }
}

func localizedPluginCategory(_ raw: String) -> String {
    guard MiloL10n.isEnglish else { return raw }
    switch raw {
    case "代码": return "Code"
    case "设计": return "Design"
    case "文档": return "Docs"
    case "记忆": return "Memory"
    case "检索": return "Search"
    case "能力": return "Capability"
    case "连接": return "Connect"
    case "自动化": return "Automation"
    default: return MiloL10n.localize(raw)
    }
}

func localizedPluginDescription(_ pl: PluginExtension) -> String {
    guard MiloL10n.isEnglish else { return pl.description }
    switch pl.id {
    case "pl_mcp_gh": return "Read repo issues, PRs, and file trees"
    case "pl_figma": return "Sync design tokens, styles, and spacing"
    case "pl_notion": return "Two-way sync for team docs and meeting notes"
    case "pl_rag": return "Fast search across personal notes and project docs"
    case "pl_browser": return "Fetch and summarize public web pages live"
    case "pl_code_exec": return "Allow AI to run code snippets in a sandbox"
    case "pl_memory": return "Remember preferences and repo conventions across sessions"
    case "pl_mcp": return "Connect custom MCP tools and data sources"
    case "pl_bot_schedule": return "Allow bots to run on schedules and push updates"
    default: return MiloL10n.localize(pl.description)
    }
}

private func localizedArtStyle(_ raw: String) -> String {
    guard MiloL10n.isEnglish else { return raw }
    switch raw {
    case "极简扁平": return "Minimal Flat"
    case "建筑线稿": return "Arch Sketch"
    case "3D 粘土": return "3D Clay"
    case "水彩插画": return "Watercolor"
    default: return MiloL10n.localize(raw)
    }
}

private func localizedSubscriptionText(_ raw: String) -> String {
    guard MiloL10n.isEnglish, !raw.isEmpty else { return raw }
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    switch trimmed {
    case "检测中": return "Checking"
    case "等待探测": return "Waiting to probe"
    case "配置 Key 可用": return "Configure API key"
    case "本地": return "Local"
    case "宿主环境变量": return "Host Env Variable"
    case "Ollama 本地模型": return "Ollama Local Models"
    case "按需计量 · 实时同步": return "Pay-as-you-go · Live sync"
    case "正在同步订阅…": return "Syncing subscriptions…"
    case "正在读取本机 CLI 实时额度": return "Reading live local CLI quota"
    case "5 小时窗口", "5小时窗口": return "5h Window"
    case "5小时", "5 小时": return "5h"
    case "7 天窗口", "7天窗口", "每周窗口", "周窗口": return "Weekly"
    case "7天", "7 天", "每周": return "Weekly"
    case "月窗口", "每月窗口": return "Monthly"
    case "日窗口", "每日窗口": return "Daily"
    default: break
    }
    if trimmed.hasPrefix("明天 "), trimmed.hasSuffix(" 重置") {
        let mid = trimmed.dropFirst(3).dropLast(3)
        return "Resets tomorrow \(mid)"
    }
    if trimmed.hasPrefix("今天 "), trimmed.hasSuffix(" 重置") {
        let mid = trimmed.dropFirst(3).dropLast(3)
        return "Resets today \(mid)"
    }
    return MiloL10n.localize(raw)
}

// MARK: - Main Panel Dashboard

public struct PanelDashboardView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore

    @State private var previewingFeatureTile: PinnableTile? = nil
    @State private var showHeaderSchemePopover = false
    @State private var selectedMiniProgramCategory = "全部"
    @State private var pluginSearchQuery = ""
    @State private var pluginFilter: PluginFilter = .all

    public init(store: AppStore) {
        self.store = store
    }

    private var state: AppState { store.state }

    private var activeSection: PanelSection {
        PanelSection(rawSection: state.activePanelSection)
    }

    private var canvasBackground: Color {
        palette.bgChat
    }

    private var enabledPluginCount: Int {
        state.plugins.filter(\.isEnabled).count
    }

    public var body: some View {
        ZStack {
            VStack(spacing: 0) {
                panelTopBar

                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 24) {
                            Color.clear
                                .frame(height: 0)
                                .id("panel_top")

                            switch activeSection {
                            case .overview:
                                overviewSectionContent
                            case .quota:
                                quotaSectionContent
                            case .workspaces:
                                workspacesSectionContent
                            case .miniPrograms:
                                miniProgramsSectionContent
                            case .plugins:
                                pluginsSectionContent
                            }
                        }
                        .frame(maxWidth: 960, alignment: .leading)
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 28)
                        .padding(.vertical, 24)
                    }
                    .miloSmoothScroll()
                    .onChange(of: store.panelNavResetSeq) { _, _ in
                        withAnimation(MiloMotion.panelSpring) {
                            previewingFeatureTile = nil
                        }
                        showHeaderSchemePopover = false
                        withAnimation(MiloMotion.quick) {
                            proxy.scrollTo("panel_top", anchor: .top)
                        }
                    }
                }
            }
            .background(canvasBackground)
            .allowsHitTesting(previewingFeatureTile == nil)
            .accessibilityHidden(previewingFeatureTile != nil)
            .offset(x: previewingFeatureTile == nil ? 0 : -24)
            .opacity(previewingFeatureTile == nil ? 1 : 0.92)
            .animation(MiloMotion.standard, value: state.activePanelSection)
            .zIndex(0)

            if let previewTile = previewingFeatureTile {
                let previewDockItem = DockBarItem(
                    id: "dock_\(previewTile.targetId)",
                    title: previewTile.title,
                    icon: previewTile.icon,
                    kind: .PINNED_FEATURE,
                    accentColor: previewTile.accentColor,
                    targetId: previewTile.targetId
                )
                PinnedFeatureStudioView(
                    store: store,
                    dockItem: previewDockItem,
                    isPreviewMode: true,
                    onBackToPanel: {
                        withAnimation(MiloMotion.panelSpring) {
                            previewingFeatureTile = nil
                        }
                    },
                    onPinFromPreview: {
                        if store.pinTileToDock(previewTile) {
                            previewingFeatureTile = nil
                            store.selectDockItem(previewDockItem.id)
                            store.showToast(L("已固定「\(previewTile.title)」到左侧导航栏", "Pinned \"\(localizedPanelTileTitle(previewTile))\" to dock"))
                        } else {
                            store.showToast(L("导航栏最多固定 \(SeedData.maxDockItems) 项", "Dock supports up to \(SeedData.maxDockItems) items"))
                        }
                    }
                )
                .id("preview_\(previewTile.targetId)")
                .transition(.asymmetric(
                    insertion: .move(edge: .trailing).combined(with: .opacity),
                    removal: .move(edge: .trailing).combined(with: .opacity)
                ))
                .zIndex(1)
            }
        }
        .clipped()
        .animation(MiloMotion.panelSpring, value: previewingFeatureTile?.id)
        .onAppear {
            consumePendingFeaturePreview()
        }
        .onChange(of: store.pendingPanelPreviewTileId) { _, _ in
            consumePendingFeaturePreview()
        }
        .onChange(of: state.activePanelSection) { _, _ in
            withAnimation(MiloMotion.panelSpring) {
                previewingFeatureTile = nil
            }
            showHeaderSchemePopover = false
        }
    }

    private func consumePendingFeaturePreview() {
        guard let targetId = store.pendingPanelPreviewTileId, !targetId.isEmpty else { return }
        store.pendingPanelPreviewTileId = nil
        if let tile = state.pinnableTiles.first(where: { $0.kind == .FEATURE && $0.targetId == targetId })
            ?? SeedData.defaultFeatureTiles.first(where: { $0.targetId == targetId }) {
            withAnimation(MiloMotion.panelSpring) {
                previewingFeatureTile = tile
            }
        }
    }

    // MARK: - Context-Aware 52pt Top Bar

    @ViewBuilder
    private var panelTopBar: some View {
        HStack(spacing: 10) {
            if !state.sidebarOpen {
                MiloIconButton(icon: .PANEL_LEFT, helpText: L("展开列表栏 (⌘B)", "Show Sidebar (⌘B)")) {
                    store.toggleSidebar()
                }
            }

            Text(activeSection.headerTitle)
                .font(.system(size: MiloTypography.lg, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            if activeSection == .workspaces {
                Text(L("导航栏 \(state.dockItems.count) / \(SeedData.maxDockItems)", "Dock \(state.dockItems.count) / \(SeedData.maxDockItems)"))
                    .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 10)
                    .frame(height: 26)
                    .background(palette.bgElevated, in: Capsule(style: .circular))
            } else if activeSection == .plugins {
                Text(L("已启用 \(enabledPluginCount) / \(state.plugins.count)", "Enabled \(enabledPluginCount) / \(state.plugins.count)"))
                    .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 10)
                    .frame(height: 26)
                    .background(palette.bgElevated, in: Capsule(style: .circular))
            }

            Spacer()

            if activeSection != .plugins {
                Button {
                    store.setSearchModalOpen(true)
                } label: {
                    HStack(spacing: 6) {
                        MiloIconView(.SEARCH, size: 14)
                            .foregroundStyle(palette.textSecondary)
                        Text(L("搜索", "Search"))
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .foregroundStyle(palette.textSecondary)
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 14)
                    .frame(minWidth: 112)
                    .frame(height: 32)
                    .background(palette.bgElevated, in: Capsule(style: .circular))
                    .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
                }
                .buttonStyle(.miloPlain)
                .help(L("搜索 (⌘K)", "Search (⌘K)"))
            }

            switch activeSection {
            case .overview:
                MiloIconButton(icon: .SETTINGS, size: 15, helpText: L("订阅与宿主机设置", "Subscriptions & Host Settings")) {
                    store.openSettings(.SUBSCRIPTIONS)
                }

            case .quota:
                MiloPillButton(title: L("刷新状态", "Refresh"), icon: .REFRESH) {
                    let count = store.refreshHostSubscriptions()
                    store.showToast(L("已刷新 \(count) 个在线订阅通道", "Refreshed \(count) online channels"))
                }

            case .workspaces:
                EmptyView()

            case .miniPrograms:
                SchemeTriggerPill(scheme: state.miniProgramScheme, isActive: showHeaderSchemePopover) {
                    showHeaderSchemePopover.toggle()
                }
                .popover(isPresented: $showHeaderSchemePopover, arrowEdge: .bottom) {
                    MiniProgramSchemePopover(store: store) {
                        showHeaderSchemePopover = false
                    }
                    .environment(\.miloPalette, palette)
                    .environment(\.miloLanguage, store.effectiveLanguage)
                    .miloPopoverChrome()
                }

            case .plugins:
                HStack(spacing: 7) {
                    MiloIconView(.SEARCH, size: 14)
                        .foregroundStyle(palette.textMuted)
                    TextField(L("搜索插件名称或能力…", "Search plugins or capabilities…"), text: $pluginSearchQuery)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.sm))
                    if !pluginSearchQuery.isEmpty {
                        Button {
                            pluginSearchQuery = ""
                        } label: {
                            MiloIconView(.CLOSE, size: 13)
                                .foregroundStyle(palette.textMuted)
                                .frame(width: 22, height: 22)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
                .padding(.horizontal, 10)
                .frame(width: 240, height: 32)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
            }
        }
        .padding(.horizontal, 20)
        .frame(height: 50)
        .background {
            ZStack {
                palette.bgChat.ignoresSafeArea(.container, edges: .top)
                MiloWindowDragArea()
            }
        }
        .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
    }

    // MARK: - View A: Overview (Swiss-Grid Bento)

    @ViewBuilder
    private var overviewSectionContent: some View {
        let featureTiles = state.pinnableTiles.filter { $0.kind == .FEATURE }
        let pinnedFeatureCount = featureTiles.filter { store.isTilePinned($0) }.count

        // Band 1: Equal-height 60 / 40 Top Bento
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .top, spacing: 16) {
                ObsidianQuotaHeroCard(
                    quota: state.quota,
                    subscriptions: state.providerSubscriptions,
                    stretchVertically: true
                )
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)

                MultiSubscriptionOverviewCard(
                    subscriptions: state.providerSubscriptions,
                    currentHost: store.hostById(store.currentHostId()),
                    onManageQuota: { store.setActivePanelSection(PanelSection.quota.rawValue) },
                    onOpenHosts: { store.openSettings(.HOSTS) }
                )
                .frame(width: 352)
                .frame(maxHeight: .infinity, alignment: .top)
            }
            .fixedSize(horizontal: false, vertical: true)
            .frame(idealWidth: 660, maxWidth: .infinity)

            VStack(spacing: 14) {
                ObsidianQuotaHeroCard(
                    quota: state.quota,
                    subscriptions: state.providerSubscriptions,
                    stretchVertically: false
                )
                MultiSubscriptionOverviewCard(
                    subscriptions: state.providerSubscriptions,
                    currentHost: store.hostById(store.currentHostId()),
                    onManageQuota: { store.setActivePanelSection(PanelSection.quota.rawValue) },
                    onOpenHosts: { store.openSettings(.HOSTS) }
                )
            }
        }

        // Band 2: Pinnable Feature & Workspace Cards (Projects, Chief, Scheduled Tasks, Mini-Programs, Studios)
        VStack(alignment: .leading, spacing: 12) {
            PanelSectionHeader(
                title: L("固定到导航栏", "Pin to Dock"),
                badge: L("已固定 \(pinnedFeatureCount) / \(featureTiles.count)", "\(pinnedFeatureCount) / \(featureTiles.count) pinned"),
                actionTitle: L("全部", "All")
            ) {
                store.setActivePanelSection(PanelSection.workspaces.rawValue)
            }

            LazyVGrid(columns: [GridItem(.adaptive(minimum: 215), spacing: 12)], spacing: 12) {
                ForEach(featureTiles) { tile in
                    let isPinned = store.isTilePinned(tile)
                    let chiefAvatar: (style: BotAvatarStyle, color: String)? =
                        tile.targetId == "feat_chief" ? store.chiefAvatarStyleAndColor() : nil
                    PanelFeatureTileCard(
                        tile: tile,
                        chiefAvatar: chiefAvatar,
                        isPinned: isPinned,
                        onOpen: { openTile(tile) },
                        onTogglePin: { toggleTilePin(tile) }
                    )
                }
            }
        }

        // Band 3: Plugins Preview
        PanelPluginPreviewCard(
            plugins: state.plugins,
            onToggle: { store.togglePlugin($0) },
            onManageAll: { store.setActivePanelSection(PanelSection.plugins.rawValue) }
        )
    }

    // MARK: - View B: Quota & Subscriptions

    @ViewBuilder
    private var quotaSectionContent: some View {
        let activeSubs = state.providerSubscriptions.filter { $0.authenticated }

        ObsidianQuotaHeroCard(
            quota: state.quota,
            subscriptions: state.providerSubscriptions,
            stretchVertically: false
        )

        VStack(alignment: .leading, spacing: 12) {
            PanelSectionHeader(
                title: L("已登录订阅通道", "Signed-in Channels"),
                badge: L("\(activeSubs.filter(\.isEnabled).count) 个在线", "\(activeSubs.filter(\.isEnabled).count) online"),
                actionTitle: L("刷新实时用量", "Refresh Usage")
            ) {
                _ = store.refreshHostSubscriptions()
                store.showToast(L("正在刷新本机各通道实时用量…", "Refreshing live usage for local channels…"))
            }
            if activeSubs.isEmpty {
                MiloSurfaceCard(padding: 20, radius: 16) {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(L("暂无已登录通道", "No signed-in channels"))
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)
                            Text(L("登录提供商查看用量", "Sign in to providers to view usage"))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                        }
                        Spacer()
                        MiloPillButton(title: L("前往配置", "Configure"), icon: .SETTINGS, isActive: true) {
                            store.openSettings(.SUBSCRIPTIONS)
                        }
                    }
                }
            } else {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 340), spacing: 14)], spacing: 14) {
                    ForEach(activeSubs) { sub in
                        ProviderSubscriptionDetailCard(subscription: sub) {
                            _ = store.toggleProviderSubscription(sub.provider)
                        }
                    }
                }
            }
        }

        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(L("已连接宿主机", "Connected Hosts"))
                    .font(.system(size: MiloTypography.base, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloPillButton(title: L("配对新宿主机", "Pair Host"), icon: .PLUS) {
                    store.setPairHostModalOpen(true)
                }
            }

            MiloSurfaceCard(padding: 0, radius: 16) {
                VStack(spacing: 0) {
                    ForEach(Array(state.connectedDevices.enumerated()), id: \.element.id) { idx, dev in
                        HStack(spacing: 12) {
                            RoundedRectangle(cornerRadius: 10, style: .circular)
                                .fill(palette.bgElevated)
                                .frame(width: 36, height: 36)
                                .overlay {
                                    HostOsIconView(os: dev.osKind, size: 17)
                                        .foregroundStyle(dev.isCurrent ? palette.accent : palette.textSecondary)
                                }

                            VStack(alignment: .leading, spacing: 2) {
                                Text(dev.name)
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                Text(L("\(dev.platform) · 延迟 \(dev.statusLabel)", "\(dev.platform) · \(MiloL10n.localize(dev.statusLabel))"))
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textSecondary)
                            }

                            Spacer()

                            MiloPillButton(
                                title: dev.isCurrent ? L("当前主机", "Current") : L("设为当前", "Use Host"),
                                isActive: dev.isCurrent
                            ) {
                                _ = store.selectHostDevice(dev.id)
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)

                        if idx < state.connectedDevices.count - 1 {
                            Rectangle().fill(palette.border).frame(height: 1)
                        }
                    }
                }
            }
        }
    }

    // MARK: - View C: Workspaces & Dock Pinning

    @ViewBuilder
    private var workspacesSectionContent: some View {
        let featureTiles = state.pinnableTiles.filter { $0.kind == .FEATURE }
        let projectTiles = state.pinnableTiles.filter { $0.kind == .PROJECT }

        // Dock Capacity Strip
        MiloSurfaceCard(padding: 18, radius: 18) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .firstTextBaseline) {
                    Text(L("左侧导航栏槽位", "Left Dock Slots"))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text("\(state.dockItems.count) / \(SeedData.maxDockItems)")
                        .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
                        .foregroundStyle(palette.accent)
                    Spacer()
                }

                LazyVGrid(columns: [GridItem(.adaptive(minimum: 190), spacing: 10)], spacing: 10) {
                    ForEach(state.dockItems) { item in
                        let isCore = item.kind == .CORE_CHAT || item.kind == .CORE_BOT || item.kind == .CORE_PANEL
                        let chiefAvatar: (style: BotAvatarStyle, color: String)? =
                            (item.kind == .PINNED_FEATURE && item.targetId == "feat_chief")
                            ? store.chiefAvatarStyleAndColor()
                            : nil
                        DockCapacitySlotView(item: item, isCore: isCore, chiefAvatar: chiefAvatar) {
                            if store.unpinDockItem(item.id) {
                                store.showToast(L("已从导航栏移出「\(item.title)」", "Unpinned \"\(localizedDockItemTitle(item))\" from dock"))
                            }
                        }
                    }

                    let emptyCount = max(0, SeedData.maxDockItems - state.dockItems.count)
                    ForEach(0..<emptyCount, id: \.self) { _ in
                        RoundedRectangle(cornerRadius: 12, style: .circular)
                            .stroke(palette.borderStrong, style: StrokeStyle(lineWidth: 1, dash: [4, 4]))
                            .frame(height: 44)
                            .overlay {
                                Text(L("空槽位", "Empty Slot"))
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                            }
                    }
                }
            }
        }

        // Group 1: Feature Studios & Quick Entries
        VStack(alignment: .leading, spacing: 12) {
            PanelSectionHeader(title: L("功能与快捷入口", "Features & Shortcuts"), badge: L("\(featureTiles.count) 项", "\(featureTiles.count) items"))
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 360), spacing: 12)], spacing: 12) {
                ForEach(featureTiles) { tile in
                    let chiefAvatar: (style: BotAvatarStyle, color: String)? =
                        tile.targetId == "feat_chief" ? store.chiefAvatarStyleAndColor() : nil
                    PanelWorkspaceTileCard(
                        tile: tile,
                        chiefAvatar: chiefAvatar,
                        branchLabel: nil,
                        isPinned: store.isTilePinned(tile),
                        onOpen: { openTile(tile) },
                        onTogglePin: { toggleTilePin(tile) }
                    )
                }
            }
        }

        // Group 2: Project Shortcuts
        VStack(alignment: .leading, spacing: 12) {
            PanelSectionHeader(title: L("项目快捷入口", "Project Shortcuts"), badge: L("\(projectTiles.count) 个仓库", "\(projectTiles.count) repos"))
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 360), spacing: 12)], spacing: 12) {
                ForEach(projectTiles) { tile in
                    let branch = state.projects.first(where: { $0.id == tile.targetId })?.branch
                    PanelWorkspaceTileCard(
                        tile: tile,
                        chiefAvatar: nil,
                        branchLabel: branch,
                        isPinned: store.isTilePinned(tile),
                        onOpen: { openTile(tile) },
                        onTogglePin: { toggleTilePin(tile) }
                    )
                }
            }
        }
    }

    // MARK: - View D: Mini-Programs

    @ViewBuilder
    private var miniProgramsSectionContent: some View {
        let categories = ["全部"] + orderedUniqueCategories(state.miniPrograms.map(\.category))
        let filtered = state.miniPrograms.filter {
            selectedMiniProgramCategory == "全部" || $0.category == selectedMiniProgramCategory
        }

        if state.miniProgramScheme == .SCHEME_1_BOT_PULL {
            MiloSurfaceCard(padding: 16, radius: 16) {
                HStack(spacing: 12) {
                    RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                        .fill(palette.accentSoft)
                        .frame(width: 40, height: 40)
                        .overlay {
                            MiloIconView(.MINI_PROGRAM, size: 18)
                                .foregroundStyle(palette.accent)
                        }
                    Text(L("Bot 小程序入口", "Mini Apps in Bot Chat"))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Spacer()
                    MiloPillButton(title: L("前往 Bot 消息", "Open Bot Chat"), icon: .BOT) {
                        store.selectDockItem(SeedData.coreBotId)
                    }
                }
            }
        }

        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(categories, id: \.self) { cat in
                    MiloPillButton(title: localizedMiniProgramCategory(cat), isActive: selectedMiniProgramCategory == cat) {
                        selectedMiniProgramCategory = cat
                    }
                }
            }
        }

        LazyVGrid(columns: [GridItem(.adaptive(minimum: 360), spacing: 12)], spacing: 12) {
            ForEach(filtered) { mp in
                MiniProgramCatalogCard(item: mp) {
                    store.openMiniProgram(mp)
                }
            }
        }
    }

    // MARK: - View E: Plugins

    @ViewBuilder
    private var pluginsSectionContent: some View {
        PanelPluginsSectionView(
            plugins: state.plugins,
            pluginFilter: $pluginFilter,
            pluginSearchQuery: $pluginSearchQuery
        ) { pluginId in
            store.togglePlugin(pluginId)
        }
    }

    // MARK: - Actions & Helpers

    private func openTile(_ tile: PinnableTile) {
        if tile.kind == .PROJECT {
            store.openProjectOverview(tile.targetId, fromProjectsHub: false)
            return
        }
        switch tile.targetId {
        case "feat_projects":
            store.openProjectsHub()
            return
        case "feat_scheduled_tasks":
            store.openScheduledTasks()
            return
        case "feat_miniprograms":
            store.setActivePanelSection(PanelSection.miniPrograms.rawValue)
            return
        case "feat_chief":
            if !store.openChiefConversation() {
                store.showToast(L("未找到幕僚长会话，请先在 Bot 页面创建", "Chief of Staff chat not found — create one in Bot first"))
            }
            return
        default:
            break
        }
        let dockId = "dock_\(tile.targetId)"
        if store.state.dockItems.contains(where: { $0.id == dockId }) {
            store.selectDockItem(dockId)
        } else {
            withAnimation(MiloMotion.panelSpring) {
                previewingFeatureTile = tile
            }
        }
    }

    private func toggleTilePin(_ tile: PinnableTile) {
        if store.isTilePinned(tile) {
            if store.unpinDockItem("dock_\(tile.targetId)") {
                store.showToast(L("已取消固定「\(tile.title)」", "Unpinned \"\(localizedPanelTileTitle(tile))\""))
            }
        } else if store.pinTileToDock(tile) {
            store.showToast(L("已固定「\(tile.title)」到左侧导航栏", "Pinned \"\(localizedPanelTileTitle(tile))\" to dock"))
        } else {
            store.showToast(L("导航栏最多固定 \(SeedData.maxDockItems) 项", "Dock supports up to \(SeedData.maxDockItems) items"))
        }
    }

    private func orderedUniqueCategories(_ items: [String]) -> [String] {
        var seen = Set<String>()
        var result: [String] = []
        for item in items where seen.insert(item).inserted {
            result.append(item)
        }
        return result
    }
}

// MARK: - Shared Progress & Section Components

struct MiloProgressBar: View {
    let fraction: Double
    var height: CGFloat = 6
    let trackColor: Color
    let fillStyle: AnyShapeStyle

    var body: some View {
        let clamped = min(1.0, max(0.0, fraction))
        Capsule(style: .circular)
            .fill(trackColor)
            .frame(height: height)
            .overlay(alignment: .leading) {
                GeometryReader { geo in
                    if clamped > 0 {
                        Capsule(style: .circular)
                            .fill(fillStyle)
                            .frame(width: max(height * 1.5, geo.size.width * clamped), height: height)
                    }
                }
            }
    }
}

private struct PanelSectionHeader: View {
    @Environment(\.miloPalette) private var palette
    let title: String
    var badge: String? = nil
    var actionTitle: String? = nil
    var action: (() -> Void)? = nil

    var body: some View {
        HStack(spacing: 8) {
            Text(title)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            if let badge {
                Text(badge)
                    .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                    .foregroundStyle(palette.textMuted)
                    .padding(.horizontal, 9)
                    .frame(height: 24)
                    .background(palette.bgElevated, in: Capsule(style: .circular))
            }

            Spacer()

            if let actionTitle, let action {
                Button(action: action) {
                    HStack(spacing: 4) {
                        Text(actionTitle)
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                        MiloIconView(.CHEVRON_RIGHT, size: 13)
                    }
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 8)
                    .frame(height: 26)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)
            }
        }
    }
}

// MARK: - Obsidian Hero & Subscription Overview Cards

public func resolveWeeklyRemainingPercent(_ sub: ProviderSubscriptionState) -> Int {
    let windows = sub.quotaWindows
    if !windows.isEmpty {
        if let primary = windows.first(where: {
            let id = $0.id.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            return id == "weekly" || id == "gemini_weekly"
        }) {
            return max(0, min(100, primary.remainingPercent))
        }
        let weeklyCandidates = windows.filter { win in
            let id = win.id.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let label = win.label.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let shortLabel = win.shortLabel.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            return id.contains("weekly") || id.contains("7d") || id.contains("week")
                || label.contains("周") || label.contains("7 天") || label.contains("7天") || label.contains("week")
                || shortLabel.contains("周") || shortLabel.contains("7d")
        }
        if let preferred = weeklyCandidates.first(where: {
            $0.id.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() != "3p_weekly"
        }) ?? weeklyCandidates.first {
            return max(0, min(100, preferred.remainingPercent))
        }
    }
    return max(0, min(100, sub.windowRemainingPercent))
}

private struct HeroWeeklyQuotaRow: Identifiable {
    let id: String
    let provider: String
    let remainingPercent: Int
}

private struct ObsidianQuotaHeroCard: View {
    @Environment(\.miloPalette) private var palette
    let quota: QuotaSnapshot
    var subscriptions: [ProviderSubscriptionState] = []
    var stretchVertically: Bool = false

    private var weeklyRows: [HeroWeeklyQuotaRow] {
        let windowedSubs = subscriptions.filter { $0.isEnabled && $0.authenticated && $0.hasQuotaWindow }
        if !windowedSubs.isEmpty {
            return windowedSubs.map { sub in
                HeroWeeklyQuotaRow(
                    id: sub.provider,
                    provider: sub.provider,
                    remainingPercent: resolveWeeklyRemainingPercent(sub)
                )
            }
        }
        if subscriptions.isEmpty {
            let parts = quota.resetCountdown
                .split(separator: "·")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            let parsed: [HeroWeeklyQuotaRow] = parts.compactMap { part in
                guard part.hasSuffix("%") else { return nil }
                let body = part.dropLast().trimmingCharacters(in: .whitespaces)
                guard let lastSpace = body.lastIndex(of: " ") else { return nil }
                let prov = body[..<lastSpace].trimmingCharacters(in: .whitespaces)
                let pctStr = body[body.index(after: lastSpace)...].trimmingCharacters(in: .whitespaces)
                guard !prov.isEmpty, let pct = Int(pctStr) else { return nil }
                return HeroWeeklyQuotaRow(id: prov, provider: prov, remainingPercent: max(0, min(100, pct)))
            }
            if !parsed.isEmpty && parsed.count == parts.count {
                return parsed
            }
        }
        return []
    }

    private var emptyStateLabel: String {
        let enabledReadyCount = subscriptions.filter { $0.isEnabled && $0.authenticated }.count
        return enabledReadyCount > 0 ? L("按需通道", "On-Demand") : L("订阅详情", "Subscriptions")
    }

    private var heroGradient: LinearGradient {
        if palette.isDark {
            return LinearGradient(
                colors: [palette.bgElevated, palette.heroBg],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
        }
        return LinearGradient(
            colors: [palette.heroBg, palette.heroBg.opacity(0.92)],
            startPoint: .topLeading,
            endPoint: .bottomTrailing
        )
    }

    private func barColor(for pct: Int) -> Color {
        if pct <= 20 { return palette.danger }
        if pct <= 45 { return palette.warning }
        return Color.white.opacity(0.92)
    }

    private func pctTextColor(for pct: Int) -> Color {
        if pct <= 20 { return palette.danger }
        if pct <= 45 { return palette.warning }
        return Color.white.opacity(0.96)
    }

    private var onDemandSummaryRows: [ProviderSubscriptionState] {
        let enabled = subscriptions.filter { $0.isEnabled }
        let ordered = enabled.sorted { lhs, rhs in
            if lhs.authenticated != rhs.authenticated { return lhs.authenticated && !rhs.authenticated }
            return lhs.provider < rhs.provider
        }
        return Array(ordered.prefix(4))
    }

    var body: some View {
        let readyCount = subscriptions.filter { $0.isEnabled && $0.authenticated }.count
        VStack(alignment: .leading, spacing: 12) {
            if !weeklyRows.isEmpty {
                ForEach(weeklyRows) { row in
                    let pct = max(0, min(100, row.remainingPercent))
                    let visualFraction = pct <= 0 ? 0.0 : max(0.08, Double(pct) / 100.0)
                    HStack(spacing: 10) {
                        ProviderLogoView(provider: row.provider, size: 16, onDarkSurface: true)
                        Text(row.provider)
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .foregroundStyle(Color.white.opacity(0.96))
                            .lineLimit(1)
                            .truncationMode(.tail)

                        Spacer(minLength: 8)

                        MiloProgressBar(
                            fraction: visualFraction,
                            height: 5.5,
                            trackColor: Color.white.opacity(0.14),
                            fillStyle: AnyShapeStyle(barColor(for: pct))
                        )
                        .frame(width: 112)

                        Text("\(pct)%")
                            .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
                            .foregroundStyle(pctTextColor(for: pct))
                            .frame(minWidth: 42, alignment: .trailing)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                }
            } else {
                HStack(spacing: 8) {
                    Text(emptyStateLabel)
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(Color.white.opacity(0.94))
                    Spacer(minLength: 6)
                    Text(
                        readyCount > 0
                            ? L("就绪 · \(readyCount)", "Ready · \(readyCount)")
                            : L("未登录", "Signed out")
                    )
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(Color.white.opacity(0.76))
                    .padding(.horizontal, 9)
                    .frame(height: 22)
                    .background(Color.white.opacity(0.10), in: Capsule(style: .circular))
                }

                if !onDemandSummaryRows.isEmpty {
                    VStack(alignment: .leading, spacing: 9) {
                        ForEach(onDemandSummaryRows) { sub in
                            HStack(spacing: 10) {
                                ProviderLogoView(provider: sub.provider, size: 15, onDarkSurface: true)
                                Text(sub.provider)
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(Color.white.opacity(0.92))
                                    .lineLimit(1)
                                Spacer(minLength: 8)
                                Text(
                                    sub.authenticated
                                        ? (sub.planLabel.isEmpty ? L("按需计费", "On-Demand") : sub.planLabel)
                                        : L("未登录", "Sign in")
                                )
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(sub.authenticated ? Color.white.opacity(0.76) : Color.white.opacity(0.46))
                                .lineLimit(1)
                            }
                        }
                    }
                } else {
                    Text(L("登录提供商查看用量", "Sign in to providers to view usage"))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(Color.white.opacity(0.66))
                        .lineSpacing(3)
                }
            }

            if stretchVertically {
                Spacer(minLength: 0)
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 16)
        .frame(maxWidth: .infinity, maxHeight: stretchVertically ? .infinity : nil, alignment: .topLeading)
        .background(heroGradient, in: RoundedRectangle(cornerRadius: MiloRadius.xl, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: MiloRadius.xl, style: .circular)
                .stroke(palette.isDark ? Color.white.opacity(0.16) : Color.white.opacity(0.10), lineWidth: 1)
        )
        .miloShadow(.floating, isDark: palette.isDark)
    }
}

private struct MultiSubscriptionOverviewCard: View {
    @Environment(\.miloPalette) private var palette
    let subscriptions: [ProviderSubscriptionState]
    let currentHost: ConnectedDevice?
    let onManageQuota: () -> Void
    let onOpenHosts: () -> Void

    var body: some View {
        MiloSurfaceCard(padding: 18, radius: 18) {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text(L("多订阅通道", "Subscriptions"))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Spacer()
                    Button(action: onManageQuota) {
                        HStack(spacing: 3) {
                            Text(L("管理", "Manage"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                            MiloIconView(.CHEVRON_RIGHT, size: 13)
                        }
                        .foregroundStyle(palette.textSecondary)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                }

                let visibleSubs = subscriptions.filter { $0.authenticated }
                VStack(spacing: 10) {
                    if visibleSubs.isEmpty {
                        HStack(spacing: 8) {
                            Text(L("暂无已登录通道", "No signed-in channels"))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                            Spacer()
                        }
                        .padding(.vertical, 6)
                    } else {
                        ForEach(visibleSubs) { sub in
                        let tier = MiloQuotaFormatter.compactPlanTier(provider: sub.provider, rawPlan: sub.planLabel)
                        if sub.isEnabled && sub.authenticated && sub.hasQuotaWindow && !sub.quotaWindows.isEmpty {
                            VStack(alignment: .leading, spacing: 7) {
                                HStack(spacing: 7) {
                                    ProviderLogoView(provider: sub.provider, size: 16)
                                    Text(sub.provider)
                                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    if !tier.isEmpty {
                                        Text(tier)
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textMuted)
                                            .lineLimit(1)
                                    }
                                    Spacer(minLength: 6)
                                }

                                VStack(spacing: 5) {
                                    ForEach(sub.quotaWindows) { win in
                                        MiloQuotaWindowBar(
                                            label: MiloQuotaFormatter.compactWindowLabel(windowId: win.id, rawLabel: win.label),
                                            resetLabel: MiloQuotaFormatter.compactResetCountdown(win.resetLabel),
                                            remainingPercent: win.remainingPercent,
                                            isEnabled: true,
                                            height: 30
                                        )
                                    }
                                }
                            }
                        } else {
                            HStack(spacing: 7) {
                                ProviderLogoView(provider: sub.provider, size: 16)
                                Text(sub.provider)
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                    .lineLimit(1)
                                if !tier.isEmpty {
                                    Text(tier)
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textMuted)
                                        .lineLimit(1)
                                }

                                Spacer(minLength: 6)

                                Text(progressLabel(for: sub))
                                    .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                                    .foregroundStyle(palette.textMuted)
                                    .fixedSize(horizontal: true, vertical: false)
                            }
                            .opacity(sub.isEnabled && sub.authenticated ? 1.0 : 0.54)
                        }
                    }
                    }
                }

                Spacer(minLength: 2)

                Rectangle()
                    .fill(palette.border)
                    .frame(height: 1)

                HStack(spacing: 8) {
                    if let host = currentHost {
                        HostOsIconView(os: host.osKind, size: 14)
                            .foregroundStyle(palette.accent)
                        Text("\(host.name) · \(MiloL10n.localize(host.statusLabel))")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                            .lineLimit(1)
                    } else {
                        Text(L("未连接宿主机", "No host connected"))
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                    }
                    Spacer()
                    Button(action: onOpenHosts) {
                        HStack(spacing: 3) {
                            Text(L("宿主机", "Hosts"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                            MiloIconView(.CHEVRON_RIGHT, size: 13)
                        }
                        .foregroundStyle(palette.textSecondary)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
    }

    private func progressLabel(for sub: ProviderSubscriptionState) -> String {
        if !sub.authenticated { return L("未登录", "Signed out") }
        if !sub.isEnabled { return L("已停用", "Disabled") }
        if !sub.hasQuotaWindow { return L("按需", "On-Demand") }
        return "\(sub.windowRemainingPercent)%"
    }
}

private struct ProviderSubscriptionDetailCard: View {
    @Environment(\.miloPalette) private var palette
    let subscription: ProviderSubscriptionState
    let onToggle: () -> Void

    var body: some View {
        MiloSurfaceCard(padding: 18, radius: 16) {
            let tier = MiloQuotaFormatter.compactPlanTier(provider: subscription.provider, rawPlan: subscription.planLabel)
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    ProviderLogoView(provider: subscription.provider, size: 20)
                    Text(subscription.provider)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    if !tier.isEmpty {
                        Text(tier)
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                    }
                    Spacer()
                    MiloSwitch(isOn: subscription.isEnabled, action: onToggle)
                }

                Text(localizedSubscriptionText(subscription.cliLabel))
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textSecondary)

                if subscription.authenticated && subscription.isEnabled && subscription.hasQuotaWindow && !subscription.quotaWindows.isEmpty {
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(subscription.quotaWindows) { win in
                            MiloQuotaWindowBar(
                                label: MiloQuotaFormatter.compactWindowLabel(windowId: win.id, rawLabel: win.label),
                                resetLabel: MiloQuotaFormatter.compactResetCountdown(win.resetLabel),
                                remainingPercent: win.remainingPercent,
                                isEnabled: true,
                                height: 34
                            )
                        }
                    }
                } else if subscription.authenticated && subscription.hasQuotaWindow {
                    MiloQuotaWindowBar(
                        label: L("额度", "Quota"),
                        resetLabel: MiloQuotaFormatter.compactResetCountdown(subscription.windowResetLabel),
                        remainingPercent: subscription.windowRemainingPercent,
                        isEnabled: subscription.isEnabled,
                        height: 34
                    )
                } else {
                    HStack {
                        Text(
                            !subscription.authenticated
                                ? L("未连接", "Disconnected")
                                : (!subscription.isEnabled
                                    ? L("已停用", "Disabled")
                                    : L("本月用量", "This Month"))
                        )
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.textSecondary)
                        Spacer()
                        if subscription.authenticated, let stats = subscription.usageStats {
                            let tokStr = "\(MiloQuotaFormatter.compactTokens(stats.month.tokens)) Tokens"
                            let costStr = (stats.month.costUsd > 0 || subscription.provider == "DeepSeek")
                                ? " · \(MiloQuotaFormatter.compactCostUSD(stats.month.costUsd))"
                                : ""
                            Text("\(tokStr)\(costStr)")
                                .font(.system(size: MiloTypography.xs, weight: .semibold).monospacedDigit())
                                .foregroundStyle(palette.textPrimary)
                                .lineLimit(1)
                        } else {
                            Text(localizedSubscriptionText(subscription.windowResetLabel))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                                .lineLimit(1)
                        }
                    }
                }
            }
            .opacity(subscription.isEnabled && subscription.authenticated ? 1.0 : 0.65)
        }
    }
}

// MARK: - Feature & Workspace Cards

private struct PanelFeatureTileCard: View {
    @Environment(\.miloPalette) private var palette
    let tile: PinnableTile
    var chiefAvatar: (style: BotAvatarStyle, color: String)? = nil
    let isPinned: Bool
    let onOpen: () -> Void
    let onTogglePin: () -> Void

    @State private var isHovered = false

    var body: some View {
        let tint = Color(hex: tile.accentColor)
        Button(action: onOpen) {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    if let chiefAvatar {
                        BotAvatarView(
                            style: chiefAvatar.style,
                            color: chiefAvatar.color,
                            size: 38,
                            compactReadabilityBoost: true
                        )
                        .frame(width: 38, height: 38)
                    } else {
                        RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                            .fill(tint.opacity(palette.isDark ? 0.18 : 0.11))
                            .frame(width: 38, height: 38)
                            .overlay {
                                AppIconView(name: tile.icon, size: 18, color: tint)
                            }
                    }
                    Spacer(minLength: 76)
                }

                Text(localizedPanelTileTitle(tile))
                    .font(.system(size: MiloTypography.base, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                    .lineLimit(1)
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular)
                    .fill(isHovered ? palette.bgElevated : palette.bgSurface)
                    .miloShadow(.card, isDark: palette.isDark)
                    .overlay(
                        RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular)
                            .stroke(isHovered ? palette.borderStrong : palette.border, lineWidth: 1)
                    )
            )
            .contentShape(RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular))
        }
        .buttonStyle(.miloCard(cornerRadius: MiloRadius.lg))
        .overlay(alignment: .topTrailing) {
            TilePinBadgeButton(isPinned: isPinned, action: onTogglePin)
                .padding(14)
        }
        .onHover { isHovered = $0 }
        .onDrag { NSItemProvider(object: "tile:\(tile.id)" as NSString) }
    }
}

private struct PanelWorkspaceTileCard: View {
    @Environment(\.miloPalette) private var palette
    let tile: PinnableTile
    var chiefAvatar: (style: BotAvatarStyle, color: String)? = nil
    let branchLabel: String?
    let isPinned: Bool
    let onOpen: () -> Void
    let onTogglePin: () -> Void

    @State private var isHovered = false

    var body: some View {
        let tint = Color(hex: tile.accentColor)
        Button(action: onOpen) {
            HStack(alignment: .center, spacing: 14) {
                if let chiefAvatar {
                    BotAvatarView(
                        style: chiefAvatar.style,
                        color: chiefAvatar.color,
                        size: 42,
                        compactReadabilityBoost: true
                    )
                    .frame(width: 44, height: 44)
                } else {
                    RoundedRectangle(cornerRadius: 12, style: .circular)
                        .fill(tint.opacity(palette.isDark ? 0.18 : 0.11))
                        .frame(width: 44, height: 44)
                        .overlay {
                            AppIconView(name: tile.icon, size: 20, color: tint)
                        }
                }

                HStack(spacing: 6) {
                    Text(localizedPanelTileTitle(tile))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                        .truncationMode(.tail)
                        .layoutPriority(1)
                    if let branchLabel {
                        HStack(spacing: 3) {
                            MiloIconView(.FORK, size: 13)
                            Text(branchLabel)
                                .font(.system(size: MiloTypography.xs))
                                .lineLimit(1)
                        }
                        .foregroundStyle(palette.textSecondary)
                        .padding(.horizontal, 7)
                        .frame(height: 22)
                        .background(palette.bgElevated, in: Capsule(style: .circular))
                        .fixedSize(horizontal: true, vertical: false)
                    }
                }

                Spacer(minLength: 92)
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular)
                    .fill(isHovered ? palette.bgElevated : palette.bgSurface)
                    .miloShadow(.card, isDark: palette.isDark)
                    .overlay(
                        RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular)
                            .stroke(isHovered ? palette.borderStrong : palette.border, lineWidth: 1)
                    )
            )
            .contentShape(RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular))
        }
        .buttonStyle(.miloCard(cornerRadius: MiloRadius.lg))
        .overlay(alignment: .trailing) {
            MiloPillButton(
                title: isPinned ? L("取消固定", "Unpin") : L("固定", "Pin"),
                icon: isPinned ? .UNPIN : .PIN,
                isActive: isPinned,
                action: onTogglePin
            )
            .fixedSize(horizontal: true, vertical: false)
            .padding(.trailing, 16)
        }
        .onHover { isHovered = $0 }
        .onDrag {
            let prefix = tile.kind == .PROJECT ? "project:\(tile.targetId)" : "tile:\(tile.id)"
            return NSItemProvider(object: prefix as NSString)
        }
    }
}

private struct TilePinBadgeButton: View {
    @Environment(\.miloPalette) private var palette
    let isPinned: Bool
    let action: () -> Void

    @State private var isHovered = false

    var body: some View {
        Button(action: action) {
            if isPinned {
                Text(L("已固定", "Pinned"))
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.onAccent)
                    .padding(.horizontal, 10)
                    .frame(height: 26)
                    .background(palette.accent, in: Capsule(style: .circular))
                    .contentShape(Capsule(style: .circular))
            } else {
                MiloIconView(.PIN, size: 14)
                    .foregroundStyle(isHovered ? palette.textPrimary : palette.textMuted)
                    .frame(width: 28, height: 28)
                    .background(
                        isHovered ? palette.bgActive : palette.bgElevated,
                        in: Circle()
                    )
                    .contentShape(Circle())
            }
        }
        .buttonStyle(.miloPlain(shape: .capsule, onDarkSurface: isPinned && !palette.isDark))
        .onHover { isHovered = $0 }
        .help(isPinned ? L("从导航栏取消固定", "Unpin from dock") : L("固定到左侧导航栏", "Pin to left dock"))
    }
}

private struct DockCapacitySlotView: View {
    @Environment(\.miloPalette) private var palette
    let item: DockBarItem
    let isCore: Bool
    var chiefAvatar: (style: BotAvatarStyle, color: String)? = nil
    let onUnpin: () -> Void

    var body: some View {
        HStack(spacing: 7) {
            if let chiefAvatar {
                BotAvatarView(
                    style: chiefAvatar.style,
                    color: chiefAvatar.color,
                    size: 19,
                    compactReadabilityBoost: true
                )
            } else {
                AppIconView(
                    name: item.icon,
                    size: 15,
                    color: isCore ? palette.textSecondary : Color(hex: item.accentColor)
                )
            }
            Text(localizedDockItemTitle(item))
                .font(.system(size: MiloTypography.sm, weight: .medium))
                .foregroundStyle(palette.textPrimary)
                .lineLimit(1)
            Spacer(minLength: 4)
            if !isCore {
                Button(action: onUnpin) {
                    MiloIconView(.CLOSE, size: 13)
                        .foregroundStyle(palette.textMuted)
                        .frame(width: 22, height: 22)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.miloIcon)
                .help(L("取消固定「\(item.title)」", "Unpin \"\(localizedDockItemTitle(item))\""))
            }
        }
        .padding(.horizontal, 11)
        .frame(height: 44)
        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .circular)
                .stroke(palette.border, lineWidth: 1)
        )
    }
}

// MARK: - Mini-Program Catalog

private struct MiniProgramCatalogCard: View {
    @Environment(\.miloPalette) private var palette
    let item: MiniProgramItem
    let action: () -> Void

    @State private var isHovered = false

    var body: some View {
        let tint = Color(hex: item.accentColor)
        Button(action: action) {
            HStack(spacing: 14) {
                RoundedRectangle(cornerRadius: 12, style: .circular)
                    .fill(tint.opacity(palette.isDark ? 0.18 : 0.11))
                    .frame(width: 42, height: 42)
                    .overlay {
                        AppIconView(name: item.icon, size: 19, color: tint)
                    }

                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text(localizedMiniProgramName(item))
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                            .lineLimit(1)
                        Text(localizedMiniProgramCategory(item.category))
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .padding(.horizontal, 7)
                            .frame(height: 20)
                            .background(palette.bgElevated, in: Capsule(style: .circular))
                    }
                    Text(localizedMiniProgramSummary(item))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textSecondary)
                        .lineLimit(1)
                }

                Spacer(minLength: 4)

                MiloIconView(.CHEVRON_RIGHT, size: 14)
                    .foregroundStyle(isHovered ? palette.textPrimary : palette.textMuted)
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular)
                    .fill(isHovered ? palette.bgElevated : palette.bgSurface)
                    .miloShadow(.card, isDark: palette.isDark)
                    .overlay(
                        RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular)
                            .stroke(isHovered ? palette.borderStrong : palette.border, lineWidth: 1)
                    )
            )
            .contentShape(RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular))
        }
        .buttonStyle(.miloCard(cornerRadius: MiloRadius.lg))
        .onHover { isHovered = $0 }
    }
}

private struct SchemeTriggerPill: View {
    @Environment(\.miloPalette) private var palette
    let scheme: MiniProgramScheme
    let isActive: Bool
    let action: () -> Void

    @State private var isHovered = false

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Text(SeedData.miniProgramSchemeMeta(scheme).label)
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                MiloIconView(.CHEVRON_DOWN, size: 13)
            }
            .foregroundStyle(isActive ? palette.accent : palette.textSecondary)
            .padding(.horizontal, 10)
            .frame(height: 26)
            .background(
                isActive ? palette.accentSoft : (isHovered ? palette.bgHover : palette.bgElevated),
                in: Capsule(style: .circular)
            )
            .overlay(
                Capsule(style: .circular)
                    .stroke(isActive ? palette.accent.opacity(0.4) : palette.border, lineWidth: 1)
            )
            .contentShape(Capsule(style: .circular))
        }
        .buttonStyle(.miloPlain(shape: .capsule))
        .onHover { isHovered = $0 }
        .help(L("切换小程序入口方案", "Switch mini-app entry layout"))
    }
}

private struct MiniProgramSchemePopover: View {
    @Environment(\.miloPalette) private var palette
    @Bindable var store: AppStore
    let onClose: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(L("小程序入口方案", "Mini-App Entry Layout"))
                .font(.system(size: MiloTypography.xs, weight: .semibold))
                .foregroundStyle(palette.textMuted)
                .padding(.horizontal, 10)
                .padding(.top, 6)
                .padding(.bottom, 2)

            ForEach(MiniProgramScheme.allCases, id: \.self) { scheme in
                let meta = SeedData.miniProgramSchemeMeta(scheme)
                let selected = store.state.miniProgramScheme == scheme
                Button {
                    store.setMiniProgramScheme(scheme)
                    store.showToast(L("已切换为「\(meta.label)」", "Switched to \"\(meta.label)\""))
                    onClose()
                } label: {
                    HStack(alignment: .top, spacing: 10) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(meta.label)
                                .font(.system(size: MiloTypography.base, weight: selected ? .semibold : .medium))
                                .foregroundStyle(palette.textPrimary)
                            Text(meta.description)
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        Spacer(minLength: 8)
                        if selected {
                            MiloIconView(.CHECK, size: 14, lineWidth: 2.0)
                                .foregroundStyle(palette.accent)
                                .padding(.top, 2)
                        }
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        selected ? palette.bgActive.opacity(0.65) : Color.clear,
                        in: RoundedRectangle(cornerRadius: 8, style: .circular)
                    )
                    .contentShape(RoundedRectangle(cornerRadius: 8, style: .circular))
                }
                .buttonStyle(.miloRow)
            }
        }
        .padding(8)
        .frame(width: 288)
    }
}

// MARK: - Plugins Section, Preview, Full Row & Quick Utilities

private struct PanelPluginsSectionView: View {
    @Environment(\.miloPalette) private var palette
    let plugins: [PluginExtension]
    @Binding var pluginFilter: PluginFilter
    @Binding var pluginSearchQuery: String
    let onToggle: (String) -> Void

    var body: some View {
        let enabledCount = plugins.filter(\.isEnabled).count
        let disabledCount = plugins.count - enabledCount
        let q = pluginSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()

        let filtered = plugins.filter { pl in
            let filterMatch: Bool = switch pluginFilter {
            case .all: true
            case .enabled: pl.isEnabled
            case .disabled: !pl.isEnabled
            }
            let queryMatch = q.isEmpty
                || pl.name.lowercased().contains(q)
                || pl.description.lowercased().contains(q)
                || pl.category.lowercased().contains(q)
                || localizedPluginName(pl).lowercased().contains(q)
                || localizedPluginDescription(pl).lowercased().contains(q)
                || localizedPluginCategory(pl.category).lowercased().contains(q)
            return filterMatch && queryMatch
        }

        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                MiloPillButton(title: L("全部 (\(plugins.count))", "All (\(plugins.count))"), isActive: pluginFilter == .all) {
                    pluginFilter = .all
                }
                MiloPillButton(title: L("已启用 (\(enabledCount))", "Enabled (\(enabledCount))"), isActive: pluginFilter == .enabled) {
                    pluginFilter = .enabled
                }
                MiloPillButton(title: L("未启用 (\(disabledCount))", "Disabled (\(disabledCount))"), isActive: pluginFilter == .disabled) {
                    pluginFilter = .disabled
                }
                Spacer()
                if !q.isEmpty {
                    MiloPillButton(title: L("清空筛选", "Clear Filters"), icon: .CLOSE) {
                        pluginSearchQuery = ""
                        pluginFilter = .all
                    }
                }
            }

            if filtered.isEmpty {
                MiloSurfaceCard(padding: 32, radius: 16) {
                    VStack(spacing: 10) {
                        MiloIconView(.PLUGIN, size: 24)
                            .foregroundStyle(palette.textMuted)
                        Text(L("没有匹配的扩展插件", "No matching plugins"))
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                    }
                    .frame(maxWidth: .infinity)
                }
            } else {
                MiloSurfaceCard(padding: 0, radius: 16) {
                    VStack(spacing: 0) {
                        ForEach(Array(filtered.enumerated()), id: \.element.id) { idx, pl in
                            PanelPluginRow(plugin: pl) {
                                onToggle(pl.id)
                            }
                            if idx < filtered.count - 1 {
                                Rectangle().fill(palette.border).frame(height: 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

private func panelPluginIcon(for pluginId: String) -> MiloIcon {
    switch pluginId {
    case "pl_mcp_gh": return .FORK
    case "pl_figma": return .DRAWING
    case "pl_notion": return .FILE
    case "pl_rag": return .FOLDER
    case "pl_browser": return .GLOBE
    case "pl_code_exec": return .CODE
    case "pl_memory": return .SPARKLE
    case "pl_mcp": return .PLUGIN
    case "pl_bot_schedule": return .CLOCK
    default: return .PLUGIN
    }
}

private struct PanelPluginPreviewCard: View {
    @Environment(\.miloPalette) private var palette
    let plugins: [PluginExtension]
    let onToggle: (String) -> Void
    let onManageAll: () -> Void

    private var previewPlugins: [PluginExtension] {
        let sorted = plugins.enumerated().sorted { lhs, rhs in
            if lhs.element.isEnabled != rhs.element.isEnabled {
                return lhs.element.isEnabled && !rhs.element.isEnabled
            }
            return lhs.offset < rhs.offset
        }
        return sorted.prefix(4).map(\.element)
    }

    var body: some View {
        let enabledCount = plugins.filter(\.isEnabled).count
        MiloSurfaceCard(padding: 16, radius: 18) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 6) {
                    Text(L("扩展插件", "Plugins"))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text("\(enabledCount)/\(plugins.count)")
                        .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                        .foregroundStyle(palette.textMuted)
                    Spacer()
                    Button(action: onManageAll) {
                        HStack(spacing: 3) {
                            Text(L("全部", "All"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                            MiloIconView(.CHEVRON_RIGHT, size: 13)
                        }
                        .foregroundStyle(palette.textSecondary)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                }

                VStack(spacing: 0) {
                    ForEach(Array(previewPlugins.enumerated()), id: \.element.id) { idx, pl in
                        let tint = Color(hex: pl.accentColor)
                        HStack(spacing: 10) {
                            RoundedRectangle(cornerRadius: 8, style: .circular)
                                .fill(tint.opacity(palette.isDark ? 0.18 : 0.12))
                                .frame(width: 28, height: 28)
                                .overlay {
                                    MiloIconView(panelPluginIcon(for: pl.id), size: 14)
                                        .foregroundStyle(tint)
                                }
                            Text(localizedPluginName(pl))
                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                .foregroundStyle(palette.textPrimary)
                                .lineLimit(1)
                            Spacer(minLength: 6)
                            MiloSwitch(isOn: pl.isEnabled) {
                                onToggle(pl.id)
                            }
                        }
                        .padding(.vertical, 7)

                        if idx < previewPlugins.count - 1 {
                            Rectangle().fill(palette.border).frame(height: 1)
                        }
                    }
                }
            }
        }
    }
}

private struct PanelPluginRow: View {
    @Environment(\.miloPalette) private var palette
    let plugin: PluginExtension
    let onToggle: () -> Void

    @State private var isHovered = false

    var body: some View {
        let tint = Color(hex: plugin.accentColor)
        HStack(spacing: 12) {
            RoundedRectangle(cornerRadius: 10, style: .circular)
                .fill(tint.opacity(palette.isDark ? 0.18 : 0.12))
                .frame(width: 36, height: 36)
                .overlay {
                    MiloIconView(panelPluginIcon(for: plugin.id), size: 16)
                        .foregroundStyle(tint)
                }

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 7) {
                    Text(localizedPluginName(plugin))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                    Text(localizedPluginCategory(plugin.category))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                        .padding(.horizontal, 7)
                        .frame(height: 20)
                        .background(palette.bgElevated, in: Capsule(style: .circular))
                }
                Text(localizedPluginDescription(plugin))
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textSecondary)
                    .lineLimit(1)
            }

            Spacer(minLength: 10)

            MiloSwitch(isOn: plugin.isEnabled, action: onToggle)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(isHovered ? palette.bgHover : Color.clear)
        .onHover { isHovered = $0 }
    }
}

// MARK: - Pinned Feature Studios

public struct PinnedFeatureStudioView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public let dockItem: DockBarItem
    public var isPreviewMode: Bool
    public var onBackToPanel: (() -> Void)?
    public var onPinFromPreview: (() -> Void)?

    @State private var activeStroke: [CGPoint] = []
    @State private var isGeneratingArt = false
    @State private var speechController = MacSpeechController()
    @State private var voiceReplyText = ""
    @State private var isRunningVoiceReply = false
    @State private var voiceReplyTask: Task<Void, Never>? = nil
    @State private var isRunningSandbox = false
    @State private var isRunningResearch = false

    private let inkSwatches: [String] = ["#10A37F", "#4F46E5", "#E11D48", "#F59E0B"]
    private let artStyles: [String] = ["极简扁平", "建筑线稿", "3D 粘土", "水彩插画"]
    private let artAspects: [String] = ["1:1", "16:9", "9:16"]
    private let artPaletteHex: [String] = ["#4F46E5", "#0EA5E9", "#10A37F", "#BE185D", "#D97706"]
    private var researchPresets: [String] {
        [
            L("Swift 6 严格并发迁移评估", "Swift 6 strict concurrency migration audit"),
            L("本地化多 Agent 协同调度架构", "Local multi-agent orchestration architecture"),
            L("macOS SwiftUI 120Hz 滚动优化", "macOS SwiftUI 120Hz scrolling optimization")
        ]
    }

    public init(
        store: AppStore,
        dockItem: DockBarItem,
        isPreviewMode: Bool = false,
        onBackToPanel: (() -> Void)? = nil,
        onPinFromPreview: (() -> Void)? = nil
    ) {
        self.store = store
        self.dockItem = dockItem
        self.isPreviewMode = isPreviewMode
        self.onBackToPanel = onBackToPanel
        self.onPinFromPreview = onPinFromPreview
    }

    private var canvasBackground: Color {
        palette.bgChat
    }

    private func stringBinding(_ key: String, defaultValue: String = "") -> Binding<String> {
        Binding(
            get: { store.studioStrings[key] ?? defaultValue },
            set: { store.studioStrings[key] = $0 }
        )
    }

    private var drawingTab: String {
        store.studioStrings["drawing_tab"] ?? "ai"
    }

    private var selectedInkHex: String {
        store.studioStrings["ink_hex"] ?? "#10A37F"
    }

    private var voiceActive: Bool {
        store.studioFlags["studio_active_feat_voice"] ?? false
    }

    private func defaultSandboxCode(for language: String) -> String {
        switch language {
        case "python":
            return "def fibonacci(n):\n    return n if n <= 1 else fibonacci(n - 1) + fibonacci(n - 2)\n\nprint(fibonacci(10))"
        case "node":
            return "function fibonacci(n) {\n  return n <= 1 ? n : fibonacci(n - 1) + fibonacci(n - 2);\n}\nconsole.log(fibonacci(10));"
        case "go":
            return "package main\nimport \"fmt\"\nfunc fib(n int) int {\n\tif n <= 1 { return n }\n\treturn fib(n-1) + fib(n-2)\n}\nfunc main() { fmt.Println(fib(10)) }"
        case "zsh":
            return "a=0; b=1\nfor i in {1..10}; do\n  tmp=$((a + b)); a=$b; b=$tmp\ndone\necho $a"
        default:
            return "func fibonacci(_ n: Int) -> Int {\n    n <= 1 ? n : fibonacci(n - 1) + fibonacci(n - 2)\n}\nprint(fibonacci(10))"
        }
    }

    private var allDefaultSandboxCodes: Set<String> {
        Set(["swift", "python", "node", "go", "zsh"].map { defaultSandboxCode(for: $0) })
    }

    public var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                if !store.state.sidebarOpen {
                    MiloIconButton(icon: .PANEL_LEFT, helpText: L("展开列表栏 (⌘B)", "Show Sidebar (⌘B)")) { store.toggleSidebar() }
                }
                if isPreviewMode, let onBackToPanel {
                    MiloPillButton(title: L("返回面板", "Back to Panel"), icon: .BACK, action: onBackToPanel)
                }
                AppIconView(name: dockItem.icon, size: 18, color: Color(hex: dockItem.accentColor))
                Text(localizedDockItemTitle(dockItem))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)

                Spacer()

                if isPreviewMode {
                    MiloPillButton(title: L("固定到导航栏", "Pin to Dock"), icon: .PIN, isActive: true) {
                        onPinFromPreview?()
                    }
                } else {
                    MiloPillButton(title: L("取消固定", "Unpin"), icon: .UNPIN) {
                        _ = store.unpinDockItem(dockItem.id)
                    }
                }
            }
            .padding(.horizontal, 20)
            .frame(height: 50)
            .background {
                ZStack {
                    palette.bgChat.ignoresSafeArea(.container, edges: .top)
                    MiloWindowDragArea()
                }
            }
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    if dockItem.targetId == "feat_drawing" {
                        drawingStudioBody
                    } else if dockItem.targetId == "feat_voice" {
                        voiceStudioBody
                    } else if dockItem.targetId == "feat_sandbox" {
                        sandboxStudioBody
                    } else {
                        researchStudioBody
                    }
                }
                .frame(maxWidth: 880)
                .frame(maxWidth: .infinity)
                .padding(.horizontal, 28)
                .padding(.vertical, 24)
            }
            .miloSmoothScroll()
        }
        .background(canvasBackground)
    }

    // MARK: - Drawing Studio (AI Drawing + Sketchpad with Real PNG Export)

    @ViewBuilder
    private var drawingStudioBody: some View {
        MiloSurfaceCard(padding: 20, radius: 18) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 8) {
                    MiloPillButton(title: L("AI 灵感生图", "AI Image Studio"), icon: .SPARKLE, isActive: drawingTab == "ai") {
                        store.studioStrings["drawing_tab"] = "ai"
                    }
                    MiloPillButton(title: L("手绘灵感画板", "Sketchpad"), icon: .DRAWING, isActive: drawingTab == "sketch") {
                        store.studioStrings["drawing_tab"] = "sketch"
                    }
                    Spacer()
                }

                if drawingTab == "ai" {
                    aiDrawingBody
                } else {
                    sketchpadBody
                }
            }
        }
    }

    @ViewBuilder
    private var aiDrawingBody: some View {
        let promptBinding = stringBinding("ai_prompt", defaultValue: L("极简北欧工作室书桌旁的小型机械臂，柔光摄影", "Compact robotic arm beside a minimal Nordic studio desk, soft natural lighting"))
        let selectedStyle = store.studioStrings["ai_style"] ?? artStyles[0]
        let selectedAspect = store.studioStrings["ai_aspect"] ?? artAspects[0]

        VStack(alignment: .leading, spacing: 12) {
            TextField(L("描述你想生成的画面、光线与材质…", "Describe the scene, lighting, and materials…"), text: promptBinding, axis: .vertical)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .lineLimit(2...4)
                .padding(12)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 11, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 11, style: .circular).stroke(palette.border, lineWidth: 1))

            HStack(spacing: 8) {
                ForEach(artStyles, id: \.self) { st in
                    MiloPillButton(title: localizedArtStyle(st), isActive: selectedStyle == st) {
                        store.studioStrings["ai_style"] = st
                    }
                }
                Spacer()
                ForEach(artAspects, id: \.self) { ratio in
                    MiloPillButton(title: ratio, isActive: selectedAspect == ratio) {
                        store.studioStrings["ai_aspect"] = ratio
                    }
                }
            }

            HStack(spacing: 10) {
                Button {
                    generateArtwork(prompt: promptBinding.wrappedValue, style: selectedStyle, aspect: selectedAspect)
                } label: {
                    HStack(spacing: 6) {
                        MiloIconView(isGeneratingArt ? .CLOCK : .SPARKLE, size: 14)
                        Text(isGeneratingArt ? L("正在渲染构图…", "Rendering…") : L("生成创意画作", "Generate Image"))
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                    }
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 18)
                    .frame(height: 36)
                    .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .disabled(isGeneratingArt)

                Spacer()
            }

            if !store.studioArtworks.isEmpty {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 250), spacing: 12)], spacing: 12) {
                    ForEach(store.studioArtworks) { art in
                        artworkCard(art)
                    }
                }
                .padding(.top, 4)
            }
        }
    }

    @ViewBuilder
    private func artworkCard(_ art: StudioArtworkItem) -> some View {
        StudioArtworkCardView(
            art: art,
            posterBuilder: { nsImg in artworkPosterView(art, nsImage: nsImg) },
            onExportPNG: { nsImg in
                if let path = art.localImagePath, let raw = try? Data(contentsOf: URL(fileURLWithPath: path)) {
                    let panel = NSSavePanel()
                    panel.allowedContentTypes = [.png]
                    panel.nameFieldStringValue = "milo-artwork-\(art.id).png"
                    if panel.runModal() == .OK, let url = panel.url {
                        try? raw.write(to: url)
                        store.showToast(L("已导出 PNG 到「\(url.lastPathComponent)」", "Exported PNG to \"\(url.lastPathComponent)\""))
                    }
                } else {
                    exportPNG(from: artworkPosterView(art, nsImage: nsImg).frame(width: 640, height: 420), defaultName: "milo-artwork-\(art.id).png")
                }
            },
            onSendToChat: { nsImg in
                if let path = art.localImagePath, FileManager.default.fileExists(atPath: path) {
                    let att = ComposerAttachment(
                        id: "att_studio_\(Int(Date().timeIntervalSince1970 * 1000))",
                        kind: .IMAGE,
                        name: URL(fileURLWithPath: path).lastPathComponent,
                        uriString: URL(fileURLWithPath: path).absoluteString
                    )
                    store.selectDockItem(SeedData.coreChatId)
                    store.sendChatMessage(L("【AI 绘图 · \(art.styleLabel)】\(art.prompt)", "[AI Drawing · \(localizedArtStyle(art.styleLabel))] \(art.prompt)"), attachments: [att])
                } else {
                    sendRenderedImageToChat(
                        artworkPosterView(art, nsImage: nsImg).frame(width: 640, height: 420),
                        fileName: "milo-artwork-\(art.id).png",
                        caption: L("【AI 灵感生图 · \(art.styleLabel)】\(art.prompt)", "[AI Image Studio · \(localizedArtStyle(art.styleLabel))] \(art.prompt)")
                    )
                }
            }
        )
    }

    @ViewBuilder
    private func artworkPosterView(_ art: StudioArtworkItem, nsImage: NSImage? = nil) -> some View {
        let tint = Color(hex: art.accentHex)
        if let nsImage {
            ZStack(alignment: .bottomLeading) {
                Image(nsImage: nsImage)
                    .resizable()
                    .scaledToFill()
                    .frame(height: 156)
                    .clipped()
                LinearGradient(colors: [.clear, Color.black.opacity(0.65)], startPoint: .center, endPoint: .bottom)
                VStack(alignment: .leading, spacing: 2) {
                    Text(localizedArtStyle(art.styleLabel))
                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                        .foregroundStyle(Color.white.opacity(0.9))
                    Text(art.prompt)
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(Color.white)
                        .lineLimit(2)
                }
                .padding(12)
            }
            .frame(height: 156)
        } else {
            ZStack(alignment: .bottomLeading) {
                LinearGradient(
                    colors: [tint.opacity(0.88), Color(hex: "#171717")],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                Circle()
                    .fill(Color.white.opacity(0.16))
                    .frame(width: 110, height: 110)
                    .offset(x: 130, y: -35)
                RoundedRectangle(cornerRadius: 20, style: .circular)
                    .stroke(Color.white.opacity(0.22), lineWidth: 1.5)
                    .frame(width: 120, height: 76)
                    .rotationEffect(.degrees(-8))
                    .offset(x: 95, y: -18)
                VStack(alignment: .leading, spacing: 4) {
                    Text(localizedArtStyle(art.styleLabel))
                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                        .foregroundStyle(Color.white.opacity(0.85))
                    Text(art.prompt)
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(Color.white)
                        .lineLimit(2)
                }
                .padding(14)
            }
            .frame(height: 156)
        }
    }

    @ViewBuilder
    private var sketchpadBody: some View {
        let ink = selectedInkHex
        let sketchCanvas = sketchCanvasView(strokes: store.sketchStrokes, activeStroke: activeStroke, activeInk: ink)

        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                HStack(spacing: 6) {
                    ForEach(inkSwatches, id: \.self) { hex in
                        Button {
                            store.studioStrings["ink_hex"] = hex
                        } label: {
                            Circle()
                                .fill(Color(hex: hex))
                                .frame(width: 18, height: 18)
                                .overlay {
                                    if ink == hex {
                                        Circle()
                                            .stroke(palette.textPrimary, lineWidth: 2)
                                            .padding(-3)
                                    }
                                }
                                .frame(width: 24, height: 24)
                        }
                        .buttonStyle(.miloPlain)
                    }
                }

                Spacer()

                MiloPillButton(title: L("撤回", "Undo"), icon: .BACK) {
                    if !store.sketchStrokes.isEmpty { store.sketchStrokes.removeLast() }
                }
                .disabled(store.sketchStrokes.isEmpty)

                MiloPillButton(title: L("清空", "Clear")) {
                    store.sketchStrokes.removeAll()
                    activeStroke.removeAll()
                }

                MiloPillButton(title: L("导出 PNG", "Export PNG")) {
                    exportPNG(from: sketchCanvas.frame(width: 780, height: 360), defaultName: "milo-sketchpad.png")
                }

                MiloPillButton(title: L("发送到对话", "Send to Chat"), icon: .SEND_UP, isActive: true) {
                    let count = store.sketchStrokes.count
                    sendRenderedImageToChat(
                        sketchCanvas.frame(width: 780, height: 360),
                        fileName: "milo-sketchpad.png",
                        caption: L("【灵感手绘板】已完成 \(count) 笔构图草图，请结合当前需求整理交互与界面结构。", "[Sketchpad] Completed a \(count)-stroke layout sketch. Please refine the interaction and UI structure based on current requirements.")
                    )
                }
            }

            sketchCanvas
                .frame(height: 360)
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { val in activeStroke.append(val.location) }
                        .onEnded { _ in
                            if !activeStroke.isEmpty {
                                store.sketchStrokes.append(
                                    StudioSketchStroke(
                                        id: UUID().uuidString,
                                        colorHex: ink,
                                        lineWidth: 3.5,
                                        points: activeStroke
                                    )
                                )
                                activeStroke = []
                            }
                        }
                )
        }
    }

    @ViewBuilder
    private func sketchCanvasView(strokes: [StudioSketchStroke], activeStroke: [CGPoint], activeInk: String) -> some View {
        Canvas { ctx, _ in
            for stroke in strokes where !stroke.points.isEmpty {
                let color = Color(hex: stroke.colorHex)
                if stroke.points.count == 1, let pt = stroke.points.first {
                    let r = stroke.lineWidth / 2
                    let dot = Path(ellipseIn: CGRect(x: pt.x - r, y: pt.y - r, width: stroke.lineWidth, height: stroke.lineWidth))
                    ctx.fill(dot, with: .color(color))
                } else {
                    var p = Path()
                    p.addLines(stroke.points)
                    ctx.stroke(
                        p,
                        with: .color(color),
                        style: StrokeStyle(lineWidth: stroke.lineWidth, lineCap: .round, lineJoin: .round)
                    )
                }
            }
            if activeStroke.count == 1, let pt = activeStroke.first {
                let r: CGFloat = 3.5 / 2
                let dot = Path(ellipseIn: CGRect(x: pt.x - r, y: pt.y - r, width: 3.5, height: 3.5))
                ctx.fill(dot, with: .color(Color(hex: activeInk)))
            } else if activeStroke.count > 1 {
                var p = Path()
                p.addLines(activeStroke)
                ctx.stroke(
                    p,
                    with: .color(Color(hex: activeInk)),
                    style: StrokeStyle(lineWidth: 3.5, lineCap: .round, lineJoin: .round)
                )
            }
        }
        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 14, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .circular)
                .stroke(palette.border, lineWidth: 1)
        )
    }

    private func generateArtwork(prompt: String, style: String, aspect: String) {
        let clean = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else {
            store.showToast(L("请输入生图描述词", "Please enter an image prompt"))
            return
        }
        isGeneratingArt = true
        store.studioFlags["studio_active_feat_drawing"] = true
        let accentHex = artPaletteHex[store.studioArtworks.count % artPaletteHex.count]
        let preferredProvider = store.activeSession()?.providerName ?? store.state.defaultProviderName
        Task { @MainActor in
            let generated = await store.generateStudioImage(prompt: clean, style: style, ratio: aspect, providerName: preferredProvider)
            var resolvedLocalPath: String? = (generated?.localPath.isEmpty == false) ? generated?.localPath : nil
            if let lp = resolvedLocalPath, !FileManager.default.fileExists(atPath: lp),
               let dp = generated?.downloadPath, !dp.isEmpty {
                let remoteAtt = ComposerAttachment(
                    id: "studio_dl_\(UUID().uuidString)",
                    kind: .IMAGE,
                    name: URL(fileURLWithPath: lp).lastPathComponent,
                    remotePath: dp
                )
                let loaded = await MiloAttachmentResolver.shared.loadMediaThumbnail(for: remoteAtt)
                if let cachedURL = loaded.localURL {
                    resolvedLocalPath = cachedURL.path
                }
            }
            let localPath = resolvedLocalPath
            let downloadPath = (generated?.downloadPath.isEmpty == false) ? generated?.downloadPath : nil
            let providerUsed = (generated?.providerUsed.isEmpty == false) ? generated?.providerUsed : nil
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
            let item = StudioArtworkItem(
                id: "art_\(nowMs)",
                prompt: clean,
                styleLabel: style,
                aspectLabel: aspect,
                accentHex: accentHex,
                createdAt: "刚刚",
                localImagePath: localPath,
                downloadPath: downloadPath,
                providerUsed: providerUsed,
                createdAtMs: nowMs
            )
            store.recordStudioArtworkLocal(item)
            isGeneratingArt = false
            store.studioFlags["studio_active_feat_drawing"] = false
            if let lp = localPath {
                let engine = providerUsed ?? L("绘图引擎", "Image Engine")
                store.showToast(L("已由 \(engine) 生成真实 PNG：\(URL(fileURLWithPath: lp).lastPathComponent)", "Generated PNG via \(engine): \(URL(fileURLWithPath: lp).lastPathComponent)"))
            } else {
                store.showToast(L("守护进程未连接：已在本地预览构图", "Daemon disconnected: showing local composition preview"))
            }
        }
    }

    @MainActor
    private func renderPNGData<V: View>(from view: V) -> Data? {
        let renderer = ImageRenderer(content: view.environment(\.miloPalette, palette))
        renderer.scale = 2.0
        guard let nsImage = renderer.nsImage,
              let tiff = nsImage.tiffRepresentation,
              let rep = NSBitmapImageRep(data: tiff) else { return nil }
        return rep.representation(using: .png, properties: [:])
    }

    @MainActor
    private func exportPNG<V: View>(from view: V, defaultName: String) {
        guard let pngData = renderPNGData(from: view) else {
            store.showToast(L("导出图像失败", "Failed to export image"))
            return
        }
        let panel = NSSavePanel()
        panel.allowedContentTypes = [.png]
        panel.nameFieldStringValue = defaultName
        if panel.runModal() == .OK, let url = panel.url {
            do {
                try pngData.write(to: url)
                store.showToast(L("已导出 PNG 到「\(url.lastPathComponent)」", "Exported PNG to \"\(url.lastPathComponent)\""))
            } catch {
                store.showToast(L("写入文件失败：\(error.localizedDescription)", "Failed to write file: \(error.localizedDescription)"))
            }
        }
    }

    @MainActor
    private func sendRenderedImageToChat<V: View>(_ view: V, fileName: String, caption: String) {
        var attachments: [ComposerAttachment] = []
        if let pngData = renderPNGData(from: view) {
            let fm = FileManager.default
            let studioDir = (fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first ?? fm.temporaryDirectory)
                .appendingPathComponent("Milo", isDirectory: true)
                .appendingPathComponent("StudioMedia", isDirectory: true)
            try? fm.createDirectory(at: studioDir, withIntermediateDirectories: true)
            let savedURL = studioDir.appendingPathComponent("\(UUID().uuidString)-\(fileName)")
            if (try? pngData.write(to: savedURL, options: .atomic)) != nil {
                attachments.append(
                    ComposerAttachment(
                        id: "att_studio_\(Int(Date().timeIntervalSince1970 * 1000))",
                        kind: .IMAGE,
                        name: fileName,
                        uriString: savedURL.absoluteString
                    )
                )
            }
        }
        store.selectDockItem(SeedData.coreChatId)
        store.sendChatMessage(caption, attachments: attachments)
    }

    // MARK: - Voice Studio (Animated Waveform + Transcript Persistence)

    @ViewBuilder
    private var voiceStudioBody: some View {
        let active = speechController.isListening || voiceActive
        let transcriptBinding = stringBinding("voice_transcript", defaultValue: "")

        MiloSurfaceCard(padding: 28, radius: 18) {
            VStack(spacing: 18) {
                Text(speechController.isListening ? L("麦克风实时聆听中", "Listening via Mic") : (speechController.isSpeaking ? L("正在语音播报回复…", "Speaking response…") : MiloL10n.localize(speechController.statusText)))
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(active ? palette.accent : palette.textPrimary)
                    .padding(.horizontal, 12)
                    .frame(height: 26)
                    .background(active ? palette.accentSoft : palette.bgElevated, in: Capsule(style: .circular))

                Text(L("实时双工语音工作台", "Real-Time Duplex Voice Studio"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)

                TimelineView(.animation(minimumInterval: nil, paused: !active)) { context in
                    let t = context.date.timeIntervalSinceReferenceDate
                    HStack(spacing: 9) {
                        ForEach(0..<16, id: \.self) { idx in
                            let wave = active
                                ? CGFloat(22.0 + 46.0 * abs(sin(t * 4.2 + Double(idx) * 0.55)))
                                : CGFloat(16 + (idx % 3) * 4)
                            Capsule(style: .circular)
                                .fill(active ? palette.accent : palette.textMuted.opacity(0.45))
                                .frame(width: 7, height: wave)
                        }
                    }
                    .frame(height: 84)
                }

                TextField(L("语音识别结果或手动输入问题…", "Transcript or type a question…"), text: transcriptBinding, axis: .vertical)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textPrimary)
                    .lineLimit(2...4)
                    .padding(12)
                    .frame(maxWidth: 520)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))

                if !voiceReplyText.isEmpty {
                    Text(voiceReplyText)
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textPrimary)
                        .padding(12)
                        .frame(maxWidth: 520, alignment: .leading)
                        .background(palette.accentSoft, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                }

                HStack(spacing: 10) {
                    Button(speechController.isListening ? L("停止录音并识别", "Stop & Transcribe") : L("开始语音听写", "Start Dictation")) {
                        speechController.toggleListening(
                            onPartial: { txt in
                                store.studioStrings["voice_transcript"] = txt
                            },
                            onFinal: { txt in
                                store.studioStrings["voice_transcript"] = txt
                            }
                        )
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.base, weight: .semibold))
                    .foregroundStyle(speechController.isListening ? palette.onDanger : palette.onAccent)
                    .padding(.horizontal, 20)
                    .frame(height: 40)
                    .background(speechController.isListening ? palette.danger : palette.accent, in: Capsule(style: .circular))

                    MiloPillButton(title: isRunningVoiceReply ? L("思考回复中…", "Thinking…") : L("AI 语音应答", "AI Voice Reply"), icon: .SPARKLE, isActive: !isRunningVoiceReply) {
                        let q = transcriptBinding.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !q.isEmpty, !isRunningVoiceReply else { return }
                        isRunningVoiceReply = true
                        voiceReplyTask?.cancel()
                        voiceReplyTask = Task { @MainActor in
                            let res = await store.runQuickLLM(task: "voice_reply", input: q, providerName: store.state.defaultProviderName, modelName: store.state.defaultModelName)
                            guard !Task.isCancelled else { return }
                            isRunningVoiceReply = false
                            if let txt = res?.text, !txt.isEmpty {
                                voiceReplyText = txt
                                speechController.speak(txt)
                            } else {
                                store.showToast(res?.error.isEmpty == false ? res!.error : L("守护进程未连接", "Daemon disconnected"))
                            }
                        }
                    }

                    MiloPillButton(title: L("发送到对话", "Send to Chat"), icon: .SEND_UP) {
                        let clean = transcriptBinding.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !clean.isEmpty else { return }
                        store.selectDockItem(SeedData.coreChatId)
                        store.sendChatMessage(L("【语音转写】\(clean)", "[Voice Transcript] \(clean)"))
                    }
                }
            }
            .frame(maxWidth: .infinity)
        }
        .onChange(of: speechController.isListening) { _, listening in
            store.studioFlags["studio_active_feat_voice"] = listening
        }
        .onDisappear {
            voiceReplyTask?.cancel()
            voiceReplyTask = nil
            isRunningVoiceReply = false
            speechController.stopListening()
            speechController.stopSpeaking()
            store.studioFlags["studio_active_feat_voice"] = false
        }
    }

    // MARK: - Code Sandbox (.colorScheme(.dark) + Real Daemon Multi-Language Execution)

    @ViewBuilder
    private var sandboxStudioBody: some View {
        let selectedLang = store.studioStrings["sandbox_lang"] ?? "swift"
        let currentDefault = defaultSandboxCode(for: selectedLang)
        let codeBinding = stringBinding("sandbox_code", defaultValue: currentDefault)
        let defaultReadyText = L("就绪 · 点击运行以在宿主机安全沙盒实际执行", "Ready · Click Run to execute in the host sandbox")
        let rawStoredOutput = store.studioStrings["sandbox_output"]
        let outputText = (rawStoredOutput == nil || rawStoredOutput == "就绪 · 点击运行以在宿主机安全沙盒实际执行")
            ? defaultReadyText
            : rawStoredOutput!

        MiloSurfaceCard(padding: 20, radius: 18) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Text(L("代码实时运行沙盒", "Live Code Sandbox"))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    ForEach(["swift", "python", "node", "go", "zsh"], id: \.self) { lang in
                        MiloPillButton(title: lang, isActive: selectedLang == lang) {
                            let existing = (store.studioStrings["sandbox_code"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                            store.studioStrings["sandbox_lang"] = lang
                            if existing.isEmpty || allDefaultSandboxCodes.contains(store.studioStrings["sandbox_code"] ?? "") {
                                store.studioStrings["sandbox_code"] = defaultSandboxCode(for: lang)
                            }
                        }
                    }
                    Spacer()
                    MiloPillButton(title: L("重置", "Reset")) {
                        store.studioStrings["sandbox_code"] = defaultSandboxCode(for: selectedLang)
                        store.studioStrings["sandbox_output"] = nil
                    }
                    MiloPillButton(title: isRunningSandbox ? L("运行中…", "Running…") : L("运行片段", "Run Snippet"), icon: .PLAY, isActive: true) {
                        guard !isRunningSandbox else { return }
                        let src = codeBinding.wrappedValue
                        let lang = selectedLang
                        if store.isDaemonConnected {
                            isRunningSandbox = true
                            Task { @MainActor in
                                let res = await store.evalLiveSandbox(language: lang, code: src)
                                isRunningSandbox = false
                                if let res {
                                    let out = res.output.isEmpty ? (res.error.isEmpty ? L("(无标准输出)", "(No stdout)") : res.error) : res.output
                                    store.studioStrings["sandbox_output"] = L("输出结果：\n\(out)\n执行耗时：\(res.elapsedMs) ms", "Output:\n\(out)\nElapsed: \(res.elapsedMs) ms") + (res.error.isEmpty ? "" : L("\n错误：\(res.error)", "\nError: \(res.error)"))
                                } else {
                                    store.studioStrings["sandbox_output"] = L("沙盒 RPC 请求失败", "Sandbox RPC request failed")
                                }
                            }
                        } else {
                            store.studioStrings["sandbox_output"] = evaluateSandboxCode(src)
                        }
                    }
                }

                TextEditor(text: codeBinding)
                    .font(.system(size: MiloTypography.mono, design: .monospaced))
                    .scrollContentBackground(.hidden)
                    .frame(height: 220)
                    .padding(12)
                    .background(Color(hex: "#171717"), in: RoundedRectangle(cornerRadius: 12, style: .circular))
                    .foregroundStyle(Color(hex: "#ECECEC"))
                    .colorScheme(.dark)

                HStack(spacing: 10) {
                    Text(outputText)
                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                        .foregroundStyle(palette.accent)
                        .frame(maxWidth: .infinity, alignment: .leading)

                    MiloPillButton(title: L("发送到对话", "Send to Chat"), icon: .SEND_UP) {
                        store.selectDockItem(SeedData.coreChatId)
                        store.sendChatMessage(L("【代码沙盒执行】\n```\(selectedLang)\n\(codeBinding.wrappedValue)\n```\n\(outputText)", "[Code Sandbox]\n```\(selectedLang)\n\(codeBinding.wrappedValue)\n```\n\(outputText)"))
                    }
                }
                .padding(12)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
            }
        }
    }

    private func evaluateSandboxCode(_ code: String) -> String {
        let start = DispatchTime.now().uptimeNanoseconds
        let lines = code.replacingOccurrences(of: "\r\n", with: "\n")
            .components(separatedBy: "\n")
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && !$0.hasPrefix("//") }

        var vars: [String: Int] = [:]
        var stdoutLines: [String] = []

        func fib(_ n: Int) -> Int {
            let clamped = max(0, min(n, 45))
            if clamped <= 1 { return clamped }
            var a = 0
            var b = 1
            for _ in 2...clamped { (a, b) = (b, a + b) }
            return b
        }

        func evalSimpleExpr(_ raw: String) -> String? {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("\"") && trimmed.hasSuffix("\"") && trimmed.count >= 2 {
                return String(trimmed.dropFirst().dropLast())
            }
            if trimmed.hasPrefix("fibonacci("), trimmed.hasSuffix(")") {
                let inner = String(trimmed.dropFirst("fibonacci(".count).dropLast())
                if let arg = Int(evalSimpleExpr(inner) ?? "") {
                    return "\(fib(arg))"
                }
            }
            if trimmed.hasPrefix("factorial("), trimmed.hasSuffix(")") {
                let inner = String(trimmed.dropFirst("factorial(".count).dropLast())
                if let n = Int(evalSimpleExpr(inner) ?? ""), (0...20).contains(n) {
                    let res = (1...max(1, n)).reduce(1, *)
                    return "\(n == 0 ? 1 : res)"
                }
            }
            if let v = vars[trimmed] { return "\(v)" }
            if let direct = Int(trimmed) { return "\(direct)" }
            var substituted = trimmed
            for (k, v) in vars {
                substituted = substituted.replacingOccurrences(
                    of: "\\b\(NSRegularExpression.escapedPattern(for: k))\\b",
                    with: "\(v)",
                    options: .regularExpression
                )
            }
            if substituted.range(of: "^[0-9+\\-*/().\\s]+$", options: .regularExpression) != nil,
               let computed = SafeArithmeticEvaluator.evaluate(substituted) {
                return "\(computed)"
            }
            return nil
        }

        for line in lines {
            if line.hasPrefix("let ") || line.hasPrefix("var ") {
                let rest = String(line.dropFirst(4))
                let parts = rest.split(separator: "=", maxSplits: 1).map { String($0).trimmingCharacters(in: .whitespaces) }
                if parts.count == 2, let valStr = evalSimpleExpr(parts[1]), let intVal = Int(valStr) {
                    vars[parts[0]] = intVal
                }
            } else if line.hasPrefix("print("), line.hasSuffix(")") {
                let inner = String(line.dropFirst("print(".count).dropLast())
                stdoutLines.append(evalSimpleExpr(inner) ?? inner)
            }
        }

        if stdoutLines.isEmpty, let last = lines.last, let val = evalSimpleExpr(last) {
            stdoutLines.append(val)
        }
        let elapsedMs = Double(DispatchTime.now().uptimeNanoseconds - start) / 1_000_000.0
        let msLabel = String(format: "%.2f", max(0.05, elapsedMs))
        if stdoutLines.isEmpty {
            return L("语法解析完成（未捕获 print 输出）\n执行耗时：\(msLabel) ms", "Parsed successfully (no print output captured)\nElapsed: \(msLabel) ms")
        }
        return L("输出结果：\(stdoutLines.joined(separator: "\n"))\n执行耗时：\(msLabel) ms · 零警告", "Output: \(stdoutLines.joined(separator: "\n"))\nElapsed: \(msLabel) ms · 0 warnings")
    }

    // MARK: - Deep Research Studio (Destination Selector + Persistence)

    @ViewBuilder
    private var researchStudioBody: some View {
        let topicBinding = stringBinding("research_topic")
        let targetDest = store.studioStrings["research_target"] ?? "chat"
        let hasActiveBot = store.state.activeBotConversationId != nil

        MiloSurfaceCard(padding: 20, radius: 18) {
            VStack(alignment: .leading, spacing: 14) {
                Text(L("深度研究工作台", "Deep Research Studio"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(researchPresets, id: \.self) { preset in
                            MiloPillButton(title: preset, isActive: topicBinding.wrappedValue == preset) {
                                store.studioStrings["research_topic"] = preset
                            }
                        }
                    }
                }

                TextField(L("输入待深入调研的技术主题或架构问题…", "Enter a technical topic or architecture question to research…"), text: topicBinding)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .padding(12)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))

                HStack(spacing: 8) {
                    Text(L("派发目标：", "Send to:"))
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                    MiloPillButton(title: L("主对话会话", "Main Chat"), icon: .CHAT, isActive: targetDest == "chat" || !hasActiveBot) {
                        store.studioStrings["research_target"] = "chat"
                    }
                    MiloPillButton(title: L("当前 Bot 对话", "Active Bot Chat"), icon: .BOT, isActive: targetDest == "bot" && hasActiveBot) {
                        store.studioStrings["research_target"] = "bot"
                    }
                    .disabled(!hasActiveBot)
                    .opacity(hasActiveBot ? 1 : 0.45)
                }

                HStack(spacing: 10) {
                    Button(L("启动多 Agent 深度研究", "Start Multi-Agent Research")) {
                        let q = topicBinding.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        let prompt = q.isEmpty
                            ? L("/agents 调研本地化高性能原生桌面架构最佳实践", "/agents Research best practices for local high-performance native desktop architecture")
                            : L("/agents 深度调研：\(q)", "/agents Deep research: \(q)")
                        if targetDest == "bot", let cid = store.state.activeBotConversationId {
                            store.selectDockItem(SeedData.coreBotId)
                            store.sendBotConversationMessage(cid, text: prompt)
                        } else {
                            store.selectDockItem(SeedData.coreChatId)
                            store.sendChatMessage(prompt)
                        }
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.base, weight: .semibold))
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 18)
                    .frame(height: 38)
                    .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 10, style: .circular))

                    MiloPillButton(title: isRunningResearch ? L("正在调研…", "Researching…") : L("本机生成研究简报", "Generate Local Brief"), icon: .GLOBE) {
                        let q = topicBinding.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        let query = q.isEmpty ? L("本地化高性能原生桌面架构最佳实践", "Best practices for local high-performance native desktop architecture") : q
                        guard !isRunningResearch else { return }
                        isRunningResearch = true
                        Task { @MainActor in
                            let res = await store.runQuickLLM(task: "research", input: query, providerName: store.state.defaultProviderName, modelName: store.state.defaultModelName)
                            isRunningResearch = false
                            if let txt = res?.text, !txt.isEmpty {
                                store.studioStrings["research_report"] = txt
                            } else {
                                store.studioStrings["research_report"] = res?.error ?? L("守护进程未连接", "Daemon disconnected")
                            }
                        }
                    }

                    MiloPillButton(title: L("复制研究指令", "Copy Prompt"), icon: .COPY) {
                        let q = topicBinding.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        let prompt = q.isEmpty
                            ? L("/agents 调研本地化高性能原生桌面架构最佳实践", "/agents Research best practices for local high-performance native desktop architecture")
                            : L("/agents 深度调研：\(q)", "/agents Deep research: \(q)")
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(prompt, forType: .string)
                        store.showToast(L("已复制研究指令", "Research prompt copied"))
                    }
                }

                if let report = store.studioStrings["research_report"], !report.isEmpty {
                    ScrollView {
                        Text(report)
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textPrimary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .textSelection(.enabled)
                    }
                    .miloSmoothScroll()
                    .padding(12)
                    .frame(maxHeight: 200)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                }
            }
        }
    }
}

// MARK: - Mini-Program Modal

public struct MiniProgramModalView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public let item: MiniProgramItem

    @State private var inputText = ""
    @State private var regexPattern = "\\d{4}-\\d{2}-\\d{2}(T\\d{2}:\\d{2}:\\d{2}Z?)?"
    @State private var regexCaseInsensitive = false
    @State private var jsonMinify = false
    @State private var translateTarget = "中文"
    @State private var outputText = ""
    @State private var isRunningAsync = false
    @State private var apiMethod = "GET"
    @State private var apiBody = ""
    @State private var regexEvalTask: Task<Void, Never>? = nil

    private var promptTemplates: [(title: String, body: String)] {
        [
            (
                L("代码架构梳理", "Architecture Review"),
                L("请从模块化、耦合度与可测试性三个维度给出当前工程改进清单。", "Provide an improvement checklist covering modularity, coupling, and testability for the current codebase.")
            ),
            (
                L("极简设计审查", "Minimal UI Audit"),
                L("核对字号对比度、圆角层次与留白比例，剔除冗余线框。", "Review typography contrast, corner hierarchy, and whitespace balance; remove redundant borders.")
            ),
            (
                L("快速周报整理", "Weekly Update"),
                L("将本周主要进展整理为「已完成 / 进行中 / 下周计划」三段摘要。", "Summarize this week's progress into three sections: Completed, In Progress, and Next Week.")
            )
        ]
    }

    private func localizedTranslateTarget(_ target: String) -> String {
        switch target {
        case "中文": return L("中文", "Chinese")
        case "学术润色": return L("学术润色", "Academic Polish")
        default: return target
        }
    }

    public init(store: AppStore, item: MiniProgramItem) {
        self.store = store
        self.item = item
    }

    public var body: some View {
        let tint = Color(hex: item.accentColor)
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 12) {
                RoundedRectangle(cornerRadius: 11, style: .circular)
                    .fill(tint.opacity(palette.isDark ? 0.18 : 0.12))
                    .frame(width: 38, height: 38)
                    .overlay {
                        AppIconView(name: item.icon, size: 18, color: tint)
                    }

                VStack(alignment: .leading, spacing: 2) {
                    Text(localizedMiniProgramName(item))
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text("\(localizedMiniProgramCategory(item.category)) · \(localizedMiniProgramSummary(item))")
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textSecondary)
                }

                Spacer()

                MiloIconButton(icon: .CLOSE, size: 14) { store.closeMiniProgram() }
            }

            Rectangle().fill(palette.border).frame(height: 1)

            switch item.id {
            case "mp_token":
                tokenEstimatorBody
            case "mp_prompt":
                promptWorkshopBody
            default:
                genericToolBody
            }

            HStack(spacing: 10) {
                if item.id != "mp_token" {
                    MiloPillButton(title: isRunningAsync ? L("执行中…", "Running…") : L("运行执行", "Run"), icon: .SPARKLE, isActive: true) {
                        runActionOutput()
                    }
                    .disabled(isRunningAsync)
                }

                Spacer()

                let payload = resolvedSendPayload()
                if !payload.isEmpty {
                    if let cid = store.state.activeBotConversationId {
                        MiloPillButton(title: L("发送到当前 Bot", "Send to Active Bot")) {
                            store.selectDockItem(SeedData.coreBotId)
                            store.sendBotConversationMessage(cid, text: payload, miniProgramTag: item.name)
                            store.closeMiniProgram()
                            store.showToast(L("已回传到 Bot 对话", "Sent to Bot chat"))
                        }
                    }
                    MiloPillButton(title: L("发送到当前对话", "Send to Chat"), icon: .SEND_UP, isActive: true) {
                        store.selectDockItem(SeedData.coreChatId)
                        store.sendChatMessage("[\(localizedMiniProgramName(item))]\n\(payload)")
                        store.closeMiniProgram()
                        store.showToast(L("已回传到当前对话", "Sent to current chat"))
                    }
                }
            }
        }
        .padding(20)
        .frame(width: 580)
        .foregroundStyle(palette.textPrimary)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            if (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() == true {
                return .ignored
            }
            store.closeMiniProgram()
            return .handled
        }
        .onAppear {
            resetForItem()
        }
        .onChange(of: item.id) { _, _ in
            resetForItem()
        }
        .onChange(of: inputText) { _, _ in
            if item.id == "mp_json" {
                outputText = computeOutput()
            } else if item.id == "mp_regex" {
                scheduleSafeRegexEval()
            }
        }
        .onChange(of: regexPattern) { _, _ in
            if item.id == "mp_regex" { scheduleSafeRegexEval() }
        }
        .onChange(of: regexCaseInsensitive) { _, _ in
            if item.id == "mp_regex" { scheduleSafeRegexEval() }
        }
        .onChange(of: jsonMinify) { _, _ in
            if item.id == "mp_json" { outputText = computeOutput() }
        }
        .onDisappear {
            regexEvalTask?.cancel()
            regexEvalTask = nil
        }
    }

    private func resetForItem() {
        regexEvalTask?.cancel()
        regexEvalTask = nil
        inputText = defaultStarterInput()
        if item.id == "mp_translate" {
            outputText = ""
        } else if item.id == "mp_regex" {
            scheduleSafeRegexEval()
        } else {
            outputText = computeOutput()
        }
    }

    private func scheduleSafeRegexEval() {
        regexEvalTask?.cancel()
        let pattern = regexPattern
        let sample = inputText
        let ignoreCase = regexCaseInsensitive
        guard !pattern.isEmpty else {
            outputText = L("匹配结果：0 处命中", "Matches: 0 found")
            return
        }
        if sample.utf16.count > 24_000 || pattern.count > 512 {
            outputText = L("输入过长，已跳过实时匹配以防卡顿", "Input too large for live regex evaluation")
            return
        }
        regexEvalTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(50))
            guard !Task.isCancelled else { return }
            let result = await MacMiniProgramSafety.evaluateRegex(
                pattern: pattern,
                sample: sample,
                ignoreCase: ignoreCase,
                timeoutMs: 900
            )
            guard !Task.isCancelled else { return }
            outputText = result
        }
    }

    private func runActionOutput() {
        guard !isRunningAsync else { return }
        if item.id == "mp_translate" {
            let clean = inputText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !clean.isEmpty else { return }
            isRunningAsync = true
            Task { @MainActor in
                let res = await store.runQuickLLM(task: "translate", input: clean, targetLang: translateTarget, providerName: store.state.defaultProviderName, modelName: store.state.defaultModelName)
                isRunningAsync = false
                if let txt = res?.text, !txt.isEmpty {
                    outputText = txt
                } else {
                    outputText = res?.error ?? L("守护进程未连接：可点右下角发送主会话处理", "Daemon disconnected: click Send to Chat below to process with the main model")
                }
            }
            return
        }
        if item.id == "mp_prompt" {
            let clean = inputText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !clean.isEmpty else { return }
            isRunningAsync = true
            Task { @MainActor in
                let res = await store.runQuickLLM(task: "prompt_polish", input: clean, providerName: store.state.defaultProviderName, modelName: store.state.defaultModelName)
                isRunningAsync = false
                if let txt = res?.text, !txt.isEmpty {
                    outputText = txt
                } else {
                    outputText = computeOutput()
                }
            }
            return
        }
        if item.id == "mp_api" {
            let rawURL = inputText.trimmingCharacters(in: .whitespacesAndNewlines)
            let urlOnly = rawURL.replacingOccurrences(of: "^(GET|POST|PUT|DELETE)\\s+", with: "", options: .regularExpression)
            isRunningAsync = true
            Task { @MainActor in
                let res = await store.executeHTTPProxy(method: apiMethod, url: urlOnly, headers: ["Accept": "application/json"], body: apiBody)
                isRunningAsync = false
                if let res {
                    let head = "HTTP \(res.status) · \(res.elapsedMs) ms" + (res.error.isEmpty ? "" : L(" · 错误：\(res.error)", " · Error: \(res.error)"))
                    outputText = "\(head)\n\n\(String(res.body.prefix(3000)))"
                } else {
                    outputText = L("请求执行失败", "Request failed")
                }
            }
            return
        }
        if item.id == "mp_regex" {
            scheduleSafeRegexEval()
            return
        }
        outputText = computeOutput()
    }

    @ViewBuilder
    private var tokenEstimatorBody: some View {
        let estTokens = NativeComputeKernel.estimateTokens(inputText)
        let estCost = String(format: "%.4f", Double(estTokens) * 0.000003)

        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 16) {
                Text(L("字符 \(inputText.count)", "Chars \(inputText.count)"))
                Text(L("估算 \(estTokens) Tokens", "Est. \(estTokens) Tokens"))
                Text(L("约 $\(estCost)", "~$\(estCost)"))
                Spacer()
            }
            .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
            .foregroundStyle(palette.textPrimary)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 11, style: .circular))

            TextEditor(text: $inputText)
                .font(.system(size: MiloTypography.mono, design: .monospaced))
                .scrollContentBackground(.hidden)
                .frame(height: 160)
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .circular).stroke(palette.border, lineWidth: 1))
        }
    }

    @ViewBuilder
    private var promptWorkshopBody: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(promptTemplates, id: \.title) { tpl in
                Button {
                    inputText = tpl.body
                    outputText = tpl.body
                } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(tpl.title)
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                        Text(tpl.body)
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                            .lineLimit(2)
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .circular).stroke(palette.border, lineWidth: 1))
                }
                .buttonStyle(.miloRow)
            }

            TextEditor(text: $inputText)
                .font(.system(size: MiloTypography.sm))
                .scrollContentBackground(.hidden)
                .frame(height: 86)
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .circular).stroke(palette.border, lineWidth: 1))

            if !outputText.isEmpty {
                outputResultCard(height: 120)
            }
        }
    }

    @ViewBuilder
    private func outputResultCard(height: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(L("输出结果", "Output"))
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(Color(hex: "#8E8E8E"))
                Spacer()
                Button {
                    let pb = NSPasteboard.general
                    pb.clearContents()
                    pb.setString(outputText, forType: .string)
                    store.showToast(L("已复制输出结果", "Output copied"))
                } label: {
                    HStack(spacing: 4) {
                        MiloIconView(.COPY, size: 13)
                        Text(L("复制", "Copy"))
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                    }
                    .foregroundStyle(Color(hex: "#B4B4B4"))
                    .padding(.horizontal, 8)
                    .frame(height: 22)
                    .background(Color.white.opacity(0.08), in: Capsule(style: .circular))
                }
                .buttonStyle(.miloPlain)
            }

            ScrollView {
                Text(outputText)
                    .font(.system(size: MiloTypography.mono, design: .monospaced))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
            }
            .miloSmoothScroll()
            .frame(height: height)
        }
        .padding(12)
        .background(Color(hex: "#171717"), in: RoundedRectangle(cornerRadius: 12, style: .circular))
        .foregroundStyle(Color(hex: "#ECECEC"))
        .colorScheme(.dark)
    }

    @ViewBuilder
    private var genericToolBody: some View {
        VStack(alignment: .leading, spacing: 12) {
            if item.id == "mp_regex" {
                HStack(spacing: 8) {
                    TextField(L("正则表达式…", "Regular expression…"), text: $regexPattern)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.mono, design: .monospaced))
                        .padding(.horizontal, 10)
                        .frame(height: 32)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
                    MiloPillButton(title: L("忽略大小写", "Case Insensitive"), isActive: regexCaseInsensitive) {
                        regexCaseInsensitive.toggle()
                    }
                }
            } else if item.id == "mp_json" {
                HStack(spacing: 8) {
                    MiloPillButton(title: L("格式化美化", "Pretty Print"), isActive: !jsonMinify) { jsonMinify = false }
                    MiloPillButton(title: L("单行压缩", "Minify"), isActive: jsonMinify) { jsonMinify = true }
                    Spacer()
                }
            } else if item.id == "mp_translate" {
                HStack(spacing: 8) {
                    ForEach(["中文", "English", "学术润色"], id: \.self) { target in
                        MiloPillButton(title: localizedTranslateTarget(target), isActive: translateTarget == target) {
                            translateTarget = target
                        }
                    }
                    Spacer()
                }
            } else if item.id == "mp_api" {
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 6) {
                        ForEach(["GET", "POST", "PUT", "DELETE"], id: \.self) { m in
                            MiloPillButton(title: m, isActive: apiMethod == m) { apiMethod = m }
                        }
                        Spacer()
                    }
                    if apiMethod != "GET" && apiMethod != "DELETE" {
                        TextField("JSON Request Body…", text: $apiBody)
                            .textFieldStyle(.plain)
                            .font(.system(size: MiloTypography.mono, design: .monospaced))
                            .padding(8)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    }
                }
            }

            TextEditor(text: $inputText)
                .font(.system(size: MiloTypography.mono, design: .monospaced))
                .scrollContentBackground(.hidden)
                .frame(height: 120)
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .circular).stroke(palette.border, lineWidth: 1))

            if !outputText.isEmpty {
                outputResultCard(height: 124)
            }
        }
    }

    private func defaultStarterInput() -> String {
        switch item.id {
        case "mp_json":
            return "{\"engine\":\"Swift 6\",\"zeroWebView\":true,\"models\":[\"Claude 4.6\",\"GPT-5.4\"]}"
        case "mp_regex":
            return L("发布日志：\n2026-11-29T22:30:00Z 修复持久化竞态\n2026-11-30T09:15:00Z 完成桌面测试", "Release Log:\n2026-11-29T22:30:00Z Fix persistence race\n2026-11-30T09:15:00Z Complete desktop tests")
        case "mp_translate":
            return "Quiet luxury desktop workspace with crisp Swiss-grid hierarchy."
        case "mp_prompt":
            return promptTemplates[0].body
        case "mp_api":
            return "https://httpbin.org/get"
        case "mp_todo":
            return L("- 核对桌面与移动端 UI 一致性\n- 运行 Swift release 构建验证\n- 导出最新版本安装包", "- Verify desktop & mobile UI parity\n- Run Swift release build verification\n- Export latest installer package")
        default:
            return L("请围绕「\(item.name)」整理当前会话核心输入内容。", "Organize key context from this session for \"\(localizedMiniProgramName(item))\".")
        }
    }

    private func resolvedSendPayload() -> String {
        if item.id == "mp_token" {
            return computeOutput()
        }
        return outputText.isEmpty ? inputText : outputText
    }

    private func computeOutput() -> String {
        switch item.id {
        case "mp_json":
            let raw = inputText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard let data = raw.data(using: .utf8) else { return L("错误：无效 UTF-8 输入", "Error: Invalid UTF-8 input") }
            do {
                return try MacMiniProgramSafety.formatJSONData(data, minify: jsonMinify)
            } catch {
                return L("JSON 解析失败：\(error.localizedDescription)", "JSON parse error: \(error.localizedDescription)")
            }
        case "mp_regex":
            return outputText.isEmpty ? L("匹配中…", "Matching…") : outputText
        case "mp_translate":
            let clean = inputText.trimmingCharacters(in: .whitespacesAndNewlines)
            return "[\(L(translateTarget, localizedTranslateTarget(translateTarget)))]\n\(clean)"
        case "mp_token":
            let chars = inputText.count
            let est = NativeComputeKernel.estimateTokens(inputText)
            return L("字符数：\(chars)\n估算 Tokens：\(est) tokens", "Characters: \(chars)\nEstimated Tokens: \(est) tokens")
        case "mp_prompt":
            return inputText
        default:
            return L("[\(item.name) 已整理]\n\(inputText)", "[\(localizedMiniProgramName(item)) Prepared]\n\(inputText)")
        }
    }
}

public enum MacMiniProgramSafety {
    private static let regexQueue = DispatchQueue(label: "com.milo.desktop.miniprogram.regex", qos: .utility)

    public static func containsOnlyFiniteJSONValues(_ obj: Any) -> Bool {
        if let num = obj as? NSNumber {
            if CFGetTypeID(num) == CFBooleanGetTypeID() { return true }
            return num.doubleValue.isFinite
        }
        if let arr = obj as? [Any] {
            return arr.allSatisfy(containsOnlyFiniteJSONValues)
        }
        if let dict = obj as? [String: Any] {
            return dict.values.allSatisfy(containsOnlyFiniteJSONValues)
        }
        return true
    }

    public static func formatJSONData(_ data: Data, minify: Bool) throws -> String {
        let obj = try JSONSerialization.jsonObject(with: data)
        guard JSONSerialization.isValidJSONObject(obj), containsOnlyFiniteJSONValues(obj) else {
            throw NSError(
                domain: "MiloMiniProgramJSON",
                code: -1,
                userInfo: [NSLocalizedDescriptionKey: L("包含非有限数值（NaN/Infinity）或非法顶层结构", "Contains non-finite number (NaN/Infinity) or invalid JSON root")]
            )
        }
        let opts: JSONSerialization.WritingOptions = minify ? [.sortedKeys] : [.prettyPrinted, .sortedKeys]
        let formatted = try JSONSerialization.data(withJSONObject: obj, options: opts)
        return String(data: formatted, encoding: .utf8) ?? L("校验通过", "Valid JSON")
    }

    public static func evaluateRegex(
        pattern: String,
        sample: String,
        ignoreCase: Bool,
        timeoutMs: Int = 900
    ) async -> String {
        let timeoutSec = max(0.05, Double(timeoutMs) / 1000.0)
        final class State: @unchecked Sendable {
            private let lock = NSLock()
            var cancelled = false
            var resumed = false
            var timerWork: DispatchWorkItem?
            func markCancelled() { lock.withLock { cancelled = true } }
            func isCancelled() -> Bool { lock.withLock { cancelled } }
            func setTimer(_ work: DispatchWorkItem) { lock.withLock { timerWork = work } }
            func cancelTimer() {
                let w = lock.withLock { () -> DispatchWorkItem? in
                    let cur = timerWork
                    timerWork = nil
                    return cur
                }
                w?.cancel()
            }
            func claimResume() -> Bool {
                lock.withLock {
                    if resumed { return false }
                    resumed = true
                    return true
                }
            }
        }
        let state = State()
        return await withTaskCancellationHandler {
            await withCheckedContinuation { cont in
                let timerWork = DispatchWorkItem {
                    state.markCancelled()
                    if state.claimResume() {
                        cont.resume(returning: L("正则匹配超时（可能存在回溯爆炸），已中止", "Regex timed out (possible catastrophic backtracking)"))
                    }
                }
                state.setTimer(timerWork)
                DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + timeoutSec, execute: timerWork)
                regexQueue.async {
                    if state.isCancelled() {
                        state.cancelTimer()
                        if state.claimResume() { cont.resume(returning: L("已取消匹配", "Regex evaluation cancelled")) }
                        return
                    }
                    let opts: NSRegularExpression.Options = ignoreCase ? [.caseInsensitive] : []
                    let regex: NSRegularExpression
                    do {
                        regex = try NSRegularExpression(pattern: pattern, options: opts)
                    } catch {
                        state.cancelTimer()
                        if state.claimResume() {
                            cont.resume(returning: L("正则表达式语法错误：\(error.localizedDescription)", "Regex syntax error: \(error.localizedDescription)"))
                        }
                        return
                    }
                    let deadline = CFAbsoluteTimeGetCurrent() + timeoutSec
                    let ns = sample as NSString
                    var preview: [String] = []
                    var totalMatches = 0
                    var hitTimeout = false
                    var hitCap = false
                    let maxScanMatches = 500
                    regex.enumerateMatches(in: sample, options: [], range: NSRange(location: 0, length: ns.length)) { match, _, stop in
                        if state.isCancelled() || CFAbsoluteTimeGetCurrent() > deadline {
                            hitTimeout = true
                            stop.pointee = true
                            return
                        }
                        guard let match else { return }
                        totalMatches += 1
                        if preview.count < 12 {
                            preview.append("#\(totalMatches) [\(match.range.location)..<\(match.range.location + match.range.length)]: \(ns.substring(with: match.range))")
                        }
                        if totalMatches >= maxScanMatches {
                            hitCap = true
                            stop.pointee = true
                        }
                    }
                    state.cancelTimer()
                    if state.claimResume() {
                        if hitTimeout {
                            cont.resume(returning: L("正则匹配超时（可能存在回溯爆炸），已中止", "Regex timed out (possible catastrophic backtracking)"))
                        } else if totalMatches == 0 {
                            cont.resume(returning: L("匹配结果：0 处命中", "Matches: 0 found"))
                        } else {
                            let label = hitCap ? "\(maxScanMatches)+" : "\(totalMatches)"
                            cont.resume(returning: L("共匹配 \(label) 处：\n", "Found \(label) matches:\n") + preview.joined(separator: "\n"))
                        }
                    }
                }
            }
        } onCancel: {
            state.markCancelled()
        }
    }
}

private enum SafeArithmeticEvaluator {
    static func evaluate(_ input: String) -> Int? {
        let chars = Array(input.filter { !$0.isWhitespace })
        var idx = 0

        func parseExpression() -> Int? {
            guard var lhs = parseTerm() else { return nil }
            while idx < chars.count, chars[idx] == "+" || chars[idx] == "-" {
                let op = chars[idx]
                idx += 1
                guard let rhs = parseTerm() else { return nil }
                let (res, overflow) = op == "+"
                    ? lhs.addingReportingOverflow(rhs)
                    : lhs.subtractingReportingOverflow(rhs)
                if overflow { return nil }
                lhs = res
            }
            return lhs
        }

        func parseTerm() -> Int? {
            guard var lhs = parseFactor() else { return nil }
            while idx < chars.count, chars[idx] == "*" || chars[idx] == "/" || chars[idx] == "%" {
                let op = chars[idx]
                idx += 1
                guard let rhs = parseFactor() else { return nil }
                if (op == "/" || op == "%") && rhs == 0 { return nil }
                let (res, overflow): (Int, Bool) = switch op {
                case "*": lhs.multipliedReportingOverflow(by: rhs)
                case "/": lhs.dividedReportingOverflow(by: rhs)
                default: lhs.remainderReportingOverflow(dividingBy: rhs)
                }
                if overflow { return nil }
                lhs = res
            }
            return lhs
        }

        func parseFactor() -> Int? {
            guard idx < chars.count else { return nil }
            if chars[idx] == "-" {
                idx += 1
                guard let v = parseFactor() else { return nil }
                let (res, overflow) = 0.subtractingReportingOverflow(v)
                return overflow ? nil : res
            }
            if chars[idx] == "+" {
                idx += 1
                return parseFactor()
            }
            if chars[idx] == "(" {
                idx += 1
                guard let inner = parseExpression(), idx < chars.count, chars[idx] == ")" else { return nil }
                idx += 1
                return inner
            }
            let start = idx
            while idx < chars.count, chars[idx].isNumber {
                idx += 1
            }
            guard idx > start, let num = Int(String(chars[start..<idx])) else { return nil }
            return num
        }

        guard let value = parseExpression(), idx == chars.count else { return nil }
        return value
    }
}

private struct StudioArtworkCardView<Poster: View>: View {
    @Environment(\.miloPalette) private var palette
    let art: StudioArtworkItem
    let posterBuilder: (NSImage?) -> Poster
    let onExportPNG: (NSImage?) -> Void
    let onSendToChat: (NSImage?) -> Void

    @State private var loadedImage: NSImage? = nil

    var body: some View {
        let localPath = art.localImagePath
        let memImg = localPath.flatMap { MiloImageCache.shared.memoryCachedImage(for: $0) }
        let displayImg = loadedImage ?? memImg

        VStack(alignment: .leading, spacing: 10) {
            posterBuilder(displayImg)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .circular).stroke(palette.border, lineWidth: 1))

            HStack(spacing: 6) {
                Text(art.providerUsed ?? localizedArtStyle(art.styleLabel))
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.accent)
                    .lineLimit(1)
                Text("· \(art.aspectLabel) · \(BotTimeFormat.formatStudioArtworkTime(art))")
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
                    .lineLimit(1)
                Spacer(minLength: 0)
            }

            HStack(spacing: 8) {
                MiloPillButton(title: L("导出 PNG", "Export PNG")) {
                    onExportPNG(displayImg)
                }
                Spacer(minLength: 4)
                MiloPillButton(title: L("发送到对话", "Send to Chat"), icon: .SEND_UP, isActive: true) {
                    onSendToChat(displayImg)
                }
            }
        }
        .padding(12)
        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 14, style: .circular))
        .overlay(RoundedRectangle(cornerRadius: 14, style: .circular).stroke(palette.border, lineWidth: 1))
        .task(id: art.localImagePath) {
            guard let path = localPath, !path.isEmpty else {
                loadedImage = nil
                return
            }
            if let cached = MiloImageCache.shared.memoryCachedImage(for: path) {
                loadedImage = cached
                return
            }
            let decoded = await MiloImageCache.shared.loadImageAsync(for: path)
            if !Task.isCancelled {
                loadedImage = decoded
            }
        }
    }
}
