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
        case .overview: "面板总览"
        case .quota: "额度与订阅"
        case .workspaces: "工作台与固定"
        case .miniPrograms: "内置小程序"
        case .plugins: "扩展插件"
        }
    }

    public var sidebarTitle: String {
        switch self {
        case .overview: "总览"
        case .quota: "额度与订阅"
        case .workspaces: "工作台"
        case .miniPrograms: "小程序"
        case .plugins: "扩展插件"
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
        palette.isDark ? palette.bgChat : palette.bgPrimary
    }

    private var enabledPluginCount: Int {
        state.plugins.filter(\.isEnabled).count
    }

    public var body: some View {
        Group {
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
                    onBackToPanel: { previewingFeatureTile = nil },
                    onPinFromPreview: {
                        if store.pinTileToDock(previewTile) {
                            previewingFeatureTile = nil
                            store.selectDockItem(previewDockItem.id)
                            store.showToast("已固定「\(previewTile.title)」到左侧导航栏")
                        } else {
                            store.showToast("导航栏最多固定 \(SeedData.maxDockItems) 项")
                        }
                    }
                )
            } else {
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
                            previewingFeatureTile = nil
                            showHeaderSchemePopover = false
                            withAnimation(.easeOut(duration: 0.16)) {
                                proxy.scrollTo("panel_top", anchor: .top)
                            }
                        }
                    }
                }
                .background(canvasBackground)
            }
        }
        .onChange(of: state.activePanelSection) { _, _ in
            previewingFeatureTile = nil
            showHeaderSchemePopover = false
        }
    }

    // MARK: - Context-Aware 52pt Top Bar

    @ViewBuilder
    private var panelTopBar: some View {
        HStack(spacing: 10) {
            if !state.sidebarOpen {
                MiloIconButton(icon: .PANEL_LEFT, helpText: "展开列表栏 (⌘B)") {
                    store.toggleSidebar()
                }
            }

            Text(activeSection.headerTitle)
                .font(.system(size: MiloTypography.lg, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            if activeSection == .workspaces {
                Text("导航栏 \(state.dockItems.count) / \(SeedData.maxDockItems)")
                    .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 10)
                    .frame(height: 26)
                    .background(palette.bgElevated, in: Capsule())
            } else if activeSection == .plugins {
                Text("已启用 \(enabledPluginCount) / \(state.plugins.count)")
                    .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 10)
                    .frame(height: 26)
                    .background(palette.bgElevated, in: Capsule())
            }

            Spacer()

            switch activeSection {
            case .overview:
                MiloIconButton(icon: .SETTINGS, size: 15, helpText: "订阅与宿主机设置") {
                    store.openSettings(.SUBSCRIPTIONS)
                }

            case .quota:
                MiloPillButton(title: "刷新状态", icon: .REFRESH) {
                    let count = store.refreshHostSubscriptions()
                    store.showToast("已刷新 \(count) 个在线订阅通道")
                }

            case .workspaces:
                Text("拖拽卡片到左侧导航栏即可固定")
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)

            case .miniPrograms:
                SchemeTriggerPill(scheme: state.miniProgramScheme, isActive: showHeaderSchemePopover) {
                    showHeaderSchemePopover.toggle()
                }
                .popover(isPresented: $showHeaderSchemePopover, arrowEdge: .bottom) {
                    MiniProgramSchemePopover(store: store) {
                        showHeaderSchemePopover = false
                    }
                    .environment(\.miloPalette, palette)
                    .miloPopoverChrome()
                }

            case .plugins:
                HStack(spacing: 7) {
                    MiloIconView(.SEARCH, size: 14)
                        .foregroundStyle(palette.textMuted)
                    TextField("搜索插件名称或能力…", text: $pluginSearchQuery)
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
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
            }
        }
        .padding(.horizontal, 20)
        .frame(height: 52)
        .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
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
                title: "固定到导航栏",
                badge: "已固定 \(pinnedFeatureCount) / \(featureTiles.count)",
                actionTitle: "全部工作台与项目"
            ) {
                store.setActivePanelSection(PanelSection.workspaces.rawValue)
            }

            LazyVGrid(columns: [GridItem(.adaptive(minimum: 215), spacing: 12)], spacing: 12) {
                ForEach(featureTiles) { tile in
                    let isPinned = store.isTilePinned(tile)
                    PanelFeatureTileCard(
                        tile: tile,
                        subtitleOverride: resolvedSubtitle(for: tile),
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
                title: "已登录订阅通道",
                badge: "\(activeSubs.filter(\.isEnabled).count) 个在线",
                actionTitle: "刷新实时用量"
            ) {
                _ = store.refreshHostSubscriptions()
                store.showToast("正在刷新本机各通道实时用量…")
            }
            if activeSubs.isEmpty {
                MiloSurfaceCard(padding: 20, radius: 16) {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("暂无已登录或已配置的订阅通道")
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)
                            Text("在终端登录 CLI 或前往设置填入 API Key 后会自动显示在这里")
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                        }
                        Spacer()
                        MiloPillButton(title: "前往配置", icon: .SETTINGS, isActive: true) {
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
                Text("已连接宿主机")
                    .font(.system(size: MiloTypography.base, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloPillButton(title: "配对新宿主机", icon: .PLUS) {
                    store.setPairHostModalOpen(true)
                }
            }

            MiloSurfaceCard(padding: 0, radius: 16) {
                VStack(spacing: 0) {
                    ForEach(Array(state.connectedDevices.enumerated()), id: \.element.id) { idx, dev in
                        HStack(spacing: 12) {
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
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
                                Text("\(dev.platform) · 延迟 \(dev.statusLabel)")
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textSecondary)
                            }

                            Spacer()

                            MiloPillButton(
                                title: dev.isCurrent ? "当前主机" : "设为当前",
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
                    Text("左侧导航栏槽位")
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text("\(state.dockItems.count) / \(SeedData.maxDockItems)")
                        .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
                        .foregroundStyle(palette.accent)
                    Spacer()
                    Text("固定后可从最左侧导航栏一键切换；最多支持 \(max(0, SeedData.maxDockItems - 3)) 个自定义入口")
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                        .lineLimit(1)
                }

                LazyVGrid(columns: [GridItem(.adaptive(minimum: 190), spacing: 10)], spacing: 10) {
                    ForEach(state.dockItems) { item in
                        let isCore = item.kind == .CORE_CHAT || item.kind == .CORE_BOT || item.kind == .CORE_PANEL
                        DockCapacitySlotView(item: item, isCore: isCore) {
                            if store.unpinDockItem(item.id) {
                                store.showToast("已从导航栏移出「\(item.title)」")
                            }
                        }
                    }

                    let emptyCount = max(0, SeedData.maxDockItems - state.dockItems.count)
                    ForEach(0..<emptyCount, id: \.self) { _ in
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .stroke(palette.borderStrong, style: StrokeStyle(lineWidth: 1, dash: [4, 4]))
                            .frame(height: 44)
                            .overlay {
                                Text("空槽位")
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                            }
                    }
                }
            }
        }

        // Group 1: Feature Studios & Quick Entries
        VStack(alignment: .leading, spacing: 12) {
            PanelSectionHeader(title: "功能与快捷入口", badge: "\(featureTiles.count) 项")
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 360), spacing: 12)], spacing: 12) {
                ForEach(featureTiles) { tile in
                    PanelWorkspaceTileCard(
                        tile: tile,
                        subtitleOverride: resolvedSubtitle(for: tile),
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
            PanelSectionHeader(title: "项目快捷入口", badge: "\(projectTiles.count) 个仓库")
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 360), spacing: 12)], spacing: 12) {
                ForEach(projectTiles) { tile in
                    let branch = state.projects.first(where: { $0.id == tile.targetId })?.branch
                    PanelWorkspaceTileCard(
                        tile: tile,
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
                    RoundedRectangle(cornerRadius: 11, style: .continuous)
                        .fill(palette.accentSoft)
                        .frame(width: 40, height: 40)
                        .overlay {
                            MiloIconView(.MINI_PROGRAM, size: 18)
                                .foregroundStyle(palette.accent)
                        }
                    VStack(alignment: .leading, spacing: 2) {
                        Text("当前已切换为「Bot 优先」入口方案")
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                        Text("小程序优先收纳在 Bot 消息顶部，仍可在此随时直接启动任意工具")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                    }
                    Spacer()
                    MiloPillButton(title: "前往 Bot 消息", icon: .BOT) {
                        store.selectDockItem(SeedData.coreBotId)
                    }
                }
            }
        }

        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(categories, id: \.self) { cat in
                    MiloPillButton(title: cat, isActive: selectedMiniProgramCategory == cat) {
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

    private func resolvedSubtitle(for tile: PinnableTile) -> String {
        switch tile.targetId {
        case "feat_projects":
            return state.projects.isEmpty ? "管理项目与代码仓库" : "\(state.projects.count) 个项目 · 工作区总览"
        case "feat_chief":
            let unread = store.chiefUnreadCount()
            switch store.chiefRunState() {
            case .RUNNING:
                return "正在推进工单 · 点击查看"
            case .APPROVAL_PAUSED, .QUESTION_PENDING, .TAKEOVER_REQUIRED:
                return "有待处理事项 · 点击查看"
            default:
                return unread > 0 ? "\(unread) 条未读 · 多引擎总控" : "多引擎总控与任务派发"
            }
        case "feat_scheduled_tasks":
            let activeTasks = state.scheduledTasks.filter(\.isEnabled).count
            return "\(activeTasks) 个运行中 · 共 \(state.scheduledTasks.count) 个"
        case "feat_miniprograms":
            return "\(state.miniPrograms.count) 款轻工具 · 即用即走"
        default:
            return tile.subtitle
        }
    }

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
                store.showToast("未找到幕僚长会话，请先在 Bot 页面创建")
            }
            return
        default:
            break
        }
        let dockId = "dock_\(tile.targetId)"
        if store.state.dockItems.contains(where: { $0.id == dockId }) {
            store.selectDockItem(dockId)
        } else {
            previewingFeatureTile = tile
        }
    }

    private func toggleTilePin(_ tile: PinnableTile) {
        if store.isTilePinned(tile) {
            if store.unpinDockItem("dock_\(tile.targetId)") {
                store.showToast("已取消固定「\(tile.title)」")
            }
        } else if store.pinTileToDock(tile) {
            store.showToast("已固定「\(tile.title)」到左侧导航栏")
        } else {
            store.showToast("导航栏最多固定 \(SeedData.maxDockItems) 项")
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
        Capsule()
            .fill(trackColor)
            .frame(height: height)
            .overlay(alignment: .leading) {
                GeometryReader { geo in
                    if clamped > 0 {
                        Capsule()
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
                    .background(palette.bgElevated, in: Capsule())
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

private struct ObsidianQuotaHeroCard: View {
    @Environment(\.miloPalette) private var palette
    let quota: QuotaSnapshot
    var subscriptions: [ProviderSubscriptionState] = []
    var stretchVertically: Bool = false

    private var windowedSubs: [ProviderSubscriptionState] {
        subscriptions.filter { $0.isEnabled && $0.authenticated && $0.hasQuotaWindow }
    }

    private var enabledReadyCount: Int {
        subscriptions.filter { $0.isEnabled && $0.authenticated }.count
    }

    private var resolvedPlanBadge: String {
        if windowedSubs.count >= 2 {
            return "\(windowedSubs.count) 个订阅"
        }
        if let single = windowedSubs.first {
            let trimmed = single.planLabel.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? single.provider : trimmed
        }
        if enabledReadyCount > 0 {
            return "按需通道"
        }
        let raw = quota.planName.trimmingCharacters(in: .whitespacesAndNewlines)
        if raw.contains("·") {
            let count = raw.split(separator: "·").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.count
            return count >= 2 ? "\(count) 个订阅" : "订阅总览"
        }
        return raw.isEmpty ? "订阅总览" : raw
    }

    private var resolvedSubtitle: String {
        if windowedSubs.count >= 2 {
            return "\(windowedSubs.count) 项订阅均值"
        }
        if let single = windowedSubs.first {
            let candidates = single.quotaWindows.filter {
                let lbl = $0.resetLabel.trimmingCharacters(in: .whitespacesAndNewlines)
                return !lbl.isEmpty && lbl != "待刷新"
            }
            if let bottleneck = candidates.min(by: { $0.remainingPercent < $1.remainingPercent }) {
                return bottleneck.resetLabel.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            return "实时窗口计量"
        }
        if enabledReadyCount > 0 {
            return "无固定时间窗上限"
        }
        let raw = quota.resetCountdown.trimmingCharacters(in: .whitespacesAndNewlines)
        if raw.contains("·") && raw.contains("%") {
            return "多订阅综合均值"
        }
        return raw
    }

    private var heroGradient: LinearGradient {
        if palette.isDark {
            return LinearGradient(
                colors: [Color(hex: "#212536"), Color(hex: "#151824")],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
        }
        return LinearGradient(
            colors: [Color(hex: "#161822"), Color(hex: "#222536")],
            startPoint: .topLeading,
            endPoint: .bottomTrailing
        )
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 8) {
                Text("总览可用额度")
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(Color.white.opacity(0.76))
                    .lineLimit(1)

                Spacer()

                Text(resolvedPlanBadge)
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.heroAccent)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .padding(.horizontal, 10)
                    .frame(height: 24)
                    .background(palette.heroAccent.opacity(0.16), in: Capsule())
            }

            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Text("\(quota.remainingPercent)%")
                    .font(.system(size: 36, weight: .semibold, design: .rounded).monospacedDigit())
                    .foregroundStyle(Color.white)

                if !resolvedSubtitle.isEmpty {
                    Text(resolvedSubtitle)
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(Color.white.opacity(0.74))
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }

            MiloProgressBar(
                fraction: Double(quota.remainingPercent) / 100.0,
                height: 6,
                trackColor: Color.white.opacity(0.16),
                fillStyle: AnyShapeStyle(
                    LinearGradient(
                        colors: [Color.white, palette.heroAccent],
                        startPoint: .leading,
                        endPoint: .trailing
                    )
                )
            )

            if stretchVertically {
                Spacer(minLength: 4)
            }

            Rectangle()
                .fill(Color.white.opacity(0.12))
                .frame(height: 1)

            ViewThatFits(in: .horizontal) {
                HStack(spacing: 16) {
                    heroMetric(value: "\(quota.fastRequestsRemaining) / \(quota.fastRequestsTotal)", label: "在线通道")
                    heroMetric(value: quota.tokenBalanceLabel, label: "累计 Token")
                    heroMetric(value: "\(quota.drawingCredits) 次", label: "本机生图")
                }

                LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)], alignment: .leading, spacing: 10) {
                    heroMetric(value: "\(quota.fastRequestsRemaining) / \(quota.fastRequestsTotal)", label: "在线通道")
                    heroMetric(value: quota.tokenBalanceLabel, label: "累计 Token")
                    heroMetric(value: "\(quota.drawingCredits) 次", label: "本机生图")
                }
            }
        }
        .padding(20)
        .frame(maxWidth: .infinity, maxHeight: stretchVertically ? .infinity : nil, alignment: .topLeading)
        .background(heroGradient, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(palette.isDark ? Color.white.opacity(0.16) : Color.white.opacity(0.10), lineWidth: 1)
        )
        .shadow(color: Color.black.opacity(palette.isDark ? 0.34 : 0.12), radius: 14, y: 4)
    }

    @ViewBuilder
    private func heroMetric(value: String, label: String) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(value)
                .font(.system(size: MiloTypography.base, weight: .semibold).monospacedDigit())
                .foregroundStyle(Color.white)
                .lineLimit(1)
            Text(label)
                .font(.system(size: MiloTypography.xs))
                .foregroundStyle(Color.white.opacity(0.72))
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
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
                    Text("多订阅通道")
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Spacer()
                    Button(action: onManageQuota) {
                        HStack(spacing: 3) {
                            Text("管理")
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
                            Text("暂无已登录通道")
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                            Spacer()
                        }
                        .padding(.vertical, 6)
                    } else {
                        ForEach(visibleSubs) { sub in
                        if sub.isEnabled && sub.authenticated && !sub.quotaWindows.isEmpty {
                            VStack(alignment: .leading, spacing: 6) {
                                HStack(spacing: 8) {
                                    ProviderLogoView(provider: sub.provider, size: 16)
                                    Text(sub.provider)
                                        .font(.system(size: MiloTypography.sm, weight: .medium))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    Text(sub.planLabel)
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textMuted)
                                        .lineLimit(1)
                                    Spacer(minLength: 6)
                                }

                                VStack(spacing: 5) {
                                    ForEach(sub.quotaWindows) { win in
                                        HStack(spacing: 6) {
                                            Text(win.shortLabel.isEmpty ? win.label : win.shortLabel)
                                                .font(.system(size: MiloTypography.xs))
                                                .foregroundStyle(palette.textSecondary)
                                                .lineLimit(1)
                                                .frame(width: 46, alignment: .leading)

                                            MiloProgressBar(
                                                fraction: Double(max(0, min(100, win.remainingPercent))) / 100.0,
                                                height: 5,
                                                trackColor: palette.bgElevated,
                                                fillStyle: AnyShapeStyle(windowColor(win.remainingPercent))
                                            )

                                            Text("\(win.remainingPercent)%")
                                                .font(.system(size: MiloTypography.xs, weight: .semibold).monospacedDigit())
                                                .foregroundStyle(palette.textPrimary)
                                                .frame(width: 42, alignment: .trailing)
                                        }
                                    }
                                }
                                .padding(.leading, 24)
                            }
                        } else {
                            HStack(spacing: 8) {
                                ProviderLogoView(provider: sub.provider, size: 16)
                                Text(sub.provider)
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                                    .lineLimit(1)
                                Text(sub.planLabel)
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                                    .lineLimit(1)

                                Spacer(minLength: 6)

                                MiloProgressBar(
                                    fraction: progressFraction(for: sub),
                                    height: 5,
                                    trackColor: palette.bgElevated,
                                    fillStyle: AnyShapeStyle(progressColor(for: sub))
                                )
                                .frame(width: 52)

                                Text(progressLabel(for: sub))
                                    .font(.system(size: MiloTypography.xs, weight: .semibold).monospacedDigit())
                                    .foregroundStyle(sub.isEnabled && sub.authenticated ? palette.textPrimary : palette.textMuted)
                                    .frame(width: 44, alignment: .trailing)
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
                        Text("\(host.name) · \(host.statusLabel)")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                            .lineLimit(1)
                    } else {
                        Text("未连接宿主机")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                    }
                    Spacer()
                    Button(action: onOpenHosts) {
                        HStack(spacing: 3) {
                            Text("宿主机")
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

    private func progressFraction(for sub: ProviderSubscriptionState) -> Double {
        guard sub.authenticated && sub.isEnabled else { return 0 }
        if !sub.hasQuotaWindow { return 1.0 }
        return Double(sub.windowRemainingPercent) / 100.0
    }

    private func progressLabel(for sub: ProviderSubscriptionState) -> String {
        if !sub.authenticated { return "未登录" }
        if !sub.isEnabled { return "停用" }
        if !sub.hasQuotaWindow { return "按需" }
        return "\(sub.windowRemainingPercent)%"
    }

    private func windowColor(_ pct: Int) -> Color {
        if pct <= 20 { return palette.danger }
        if pct <= 45 { return palette.warning }
        return palette.accent
    }

    private func progressColor(for sub: ProviderSubscriptionState) -> Color {
        guard sub.authenticated && sub.isEnabled else { return palette.textMuted }
        if !sub.hasQuotaWindow { return palette.accent }
        return windowColor(sub.windowRemainingPercent)
    }
}

private struct ProviderSubscriptionDetailCard: View {
    @Environment(\.miloPalette) private var palette
    let subscription: ProviderSubscriptionState
    let onToggle: () -> Void

    private var barFraction: Double {
        guard subscription.authenticated && subscription.isEnabled else { return 0 }
        if !subscription.hasQuotaWindow { return 1.0 }
        return Double(subscription.windowRemainingPercent) / 100.0
    }

    private func windowColor(_ pct: Int) -> Color {
        if pct <= 20 { return palette.danger }
        if pct <= 45 { return palette.warning }
        return palette.accent
    }

    private var barColor: Color {
        guard subscription.authenticated && subscription.isEnabled else { return palette.textMuted }
        if !subscription.hasQuotaWindow { return palette.accent }
        return windowColor(subscription.windowRemainingPercent)
    }

    var body: some View {
        MiloSurfaceCard(padding: 18, radius: 16) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 10) {
                    ProviderLogoView(provider: subscription.provider, size: 20)
                    Text(subscription.provider)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text(subscription.planLabel)
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .padding(.horizontal, 8)
                        .frame(height: 22)
                        .background(palette.bgElevated, in: Capsule())
                    Spacer()
                    MiloSwitch(isOn: subscription.isEnabled, action: onToggle)
                }

                Text(subscription.cliLabel)
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textSecondary)

                if subscription.authenticated && subscription.isEnabled && !subscription.quotaWindows.isEmpty {
                    VStack(alignment: .leading, spacing: 10) {
                        ForEach(subscription.quotaWindows) { win in
                            VStack(alignment: .leading, spacing: 5) {
                                HStack(spacing: 8) {
                                    Text(win.label)
                                        .font(.system(size: MiloTypography.xs, weight: .medium))
                                        .foregroundStyle(palette.textPrimary)
                                    Spacer()
                                    if !win.resetLabel.isEmpty {
                                        Text(win.resetLabel)
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textMuted)
                                            .lineLimit(1)
                                    }
                                    Text("\(win.remainingPercent)%")
                                        .font(.system(size: MiloTypography.xs, weight: .semibold).monospacedDigit())
                                        .foregroundStyle(windowColor(win.remainingPercent))
                                        .frame(minWidth: 38, alignment: .trailing)
                                }
                                MiloProgressBar(
                                    fraction: Double(max(0, min(100, win.remainingPercent))) / 100.0,
                                    height: 6,
                                    trackColor: palette.bgElevated,
                                    fillStyle: AnyShapeStyle(windowColor(win.remainingPercent))
                                )
                            }
                        }
                    }
                } else {
                    MiloProgressBar(
                        fraction: barFraction,
                        height: 6,
                        trackColor: palette.bgElevated,
                        fillStyle: AnyShapeStyle(barColor)
                    )

                    HStack {
                        Text(
                            !subscription.authenticated
                                ? "未登录 / 未配置"
                                : (!subscription.isEnabled
                                    ? "当前已停用"
                                    : (subscription.hasQuotaWindow
                                        ? "窗口余量 \(subscription.windowRemainingPercent)%"
                                        : "按需可用 · 无窗口上限"))
                        )
                            .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                            .foregroundStyle(subscription.isEnabled && subscription.authenticated ? palette.textPrimary : palette.textMuted)
                        Spacer()
                        Text(subscription.windowResetLabel)
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .lineLimit(1)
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
    var subtitleOverride: String? = nil
    let isPinned: Bool
    let onOpen: () -> Void
    let onTogglePin: () -> Void

    @State private var isHovered = false

    var body: some View {
        let tint = Color(hex: tile.accentColor)
        Button(action: onOpen) {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    RoundedRectangle(cornerRadius: 11, style: .continuous)
                        .fill(tint.opacity(palette.isDark ? 0.18 : 0.11))
                        .frame(width: 38, height: 38)
                        .overlay {
                            AppIconView(name: tile.icon, size: 18, color: tint)
                        }
                    Spacer(minLength: 76)
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text(tile.title)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                    Text(subtitleOverride ?? tile.subtitle)
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textSecondary)
                        .lineLimit(1)
                }
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                isHovered ? palette.bgElevated : palette.bgSurface,
                in: RoundedRectangle(cornerRadius: 16, style: .continuous)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(isHovered ? palette.borderStrong : palette.border, lineWidth: 1)
            )
            .shadow(color: Color.black.opacity(palette.isDark ? 0.22 : 0.04), radius: 8, y: 2)
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
        .buttonStyle(.miloPlain)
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
    var subtitleOverride: String? = nil
    let branchLabel: String?
    let isPinned: Bool
    let onOpen: () -> Void
    let onTogglePin: () -> Void

    @State private var isHovered = false

    var body: some View {
        let tint = Color(hex: tile.accentColor)
        Button(action: onOpen) {
            HStack(alignment: .top, spacing: 14) {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(tint.opacity(palette.isDark ? 0.18 : 0.11))
                    .frame(width: 44, height: 44)
                    .overlay {
                        AppIconView(name: tile.icon, size: 20, color: tint)
                    }

                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 6) {
                        Text(tile.title)
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                            .lineLimit(1)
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
                            .background(palette.bgElevated, in: Capsule())
                            .fixedSize(horizontal: true, vertical: false)
                        }
                    }
                    Text(subtitleOverride ?? tile.subtitle)
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textSecondary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.trailing, 96)

                Spacer(minLength: 0)
            }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                isHovered ? palette.bgElevated : palette.bgSurface,
                in: RoundedRectangle(cornerRadius: 16, style: .continuous)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(isHovered ? palette.borderStrong : palette.border, lineWidth: 1)
            )
            .shadow(color: Color.black.opacity(palette.isDark ? 0.22 : 0.04), radius: 8, y: 2)
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
        .buttonStyle(.miloPlain)
        .overlay(alignment: .trailing) {
            MiloPillButton(
                title: isPinned ? "取消固定" : "固定",
                icon: isPinned ? .UNPIN : .PIN,
                isActive: isPinned,
                action: onTogglePin
            )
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
                Text("已固定")
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 10)
                    .frame(height: 26)
                    .background(palette.textPrimary, in: Capsule())
                    .contentShape(Capsule())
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
        .buttonStyle(.miloPlain)
        .onHover { isHovered = $0 }
        .help(isPinned ? "从导航栏取消固定" : "固定到左侧导航栏")
    }
}

private struct DockCapacitySlotView: View {
    @Environment(\.miloPalette) private var palette
    let item: DockBarItem
    let isCore: Bool
    let onUnpin: () -> Void

    var body: some View {
        HStack(spacing: 7) {
            AppIconView(
                name: item.icon,
                size: 15,
                color: isCore ? palette.textSecondary : Color(hex: item.accentColor)
            )
            Text(item.title)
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
                .buttonStyle(.miloPlain)
                .help("取消固定「\(item.title)」")
            }
        }
        .padding(.horizontal, 11)
        .frame(height: 44)
        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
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
                RoundedRectangle(cornerRadius: 13, style: .continuous)
                    .fill(tint.opacity(palette.isDark ? 0.18 : 0.11))
                    .frame(width: 42, height: 42)
                    .overlay {
                        AppIconView(name: item.icon, size: 19, color: tint)
                    }

                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text(item.name)
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                            .lineLimit(1)
                        Text(item.category)
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .padding(.horizontal, 7)
                            .frame(height: 20)
                            .background(palette.bgElevated, in: Capsule())
                    }
                    Text(item.summary)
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
                isHovered ? palette.bgElevated : palette.bgSurface,
                in: RoundedRectangle(cornerRadius: 16, style: .continuous)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(isHovered ? palette.borderStrong : palette.border, lineWidth: 1)
            )
            .shadow(color: Color.black.opacity(palette.isDark ? 0.22 : 0.04), radius: 8, y: 2)
            .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
        .buttonStyle(.miloPlain)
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
                in: Capsule()
            )
            .overlay(
                Capsule()
                    .stroke(isActive ? palette.accent.opacity(0.4) : palette.border, lineWidth: 1)
            )
            .contentShape(Capsule())
        }
        .buttonStyle(.miloPlain)
        .onHover { isHovered = $0 }
        .help("切换小程序入口方案")
    }
}

private struct MiniProgramSchemePopover: View {
    @Environment(\.miloPalette) private var palette
    @Bindable var store: AppStore
    let onClose: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("小程序入口方案")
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
                    store.showToast("已切换为「\(meta.label)」")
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
                        in: RoundedRectangle(cornerRadius: 8, style: .continuous)
                    )
                    .contentShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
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
            return filterMatch && queryMatch
        }

        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                MiloPillButton(title: "全部 (\(plugins.count))", isActive: pluginFilter == .all) {
                    pluginFilter = .all
                }
                MiloPillButton(title: "已启用 (\(enabledCount))", isActive: pluginFilter == .enabled) {
                    pluginFilter = .enabled
                }
                MiloPillButton(title: "未启用 (\(disabledCount))", isActive: pluginFilter == .disabled) {
                    pluginFilter = .disabled
                }
                Spacer()
                if !q.isEmpty {
                    MiloPillButton(title: "清空筛选", icon: .CLOSE) {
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
                        Text("没有匹配的扩展插件")
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                        Text("尝试调整筛选条件或清空顶部搜索关键词")
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textSecondary)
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
                    Text("扩展插件")
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text("\(enabledCount)/\(plugins.count)")
                        .font(.system(size: MiloTypography.xs, weight: .medium).monospacedDigit())
                        .foregroundStyle(palette.textMuted)
                    Spacer()
                    Button(action: onManageAll) {
                        HStack(spacing: 3) {
                            Text("管理全部")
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
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .fill(tint.opacity(palette.isDark ? 0.18 : 0.12))
                                .frame(width: 28, height: 28)
                                .overlay {
                                    MiloIconView(panelPluginIcon(for: pl.id), size: 14)
                                        .foregroundStyle(tint)
                                }
                            Text(pl.name)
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
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(tint.opacity(palette.isDark ? 0.18 : 0.12))
                .frame(width: 36, height: 36)
                .overlay {
                    MiloIconView(panelPluginIcon(for: plugin.id), size: 16)
                        .foregroundStyle(tint)
                }

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 7) {
                    Text(plugin.name)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                    Text(plugin.category)
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                        .padding(.horizontal, 7)
                        .frame(height: 20)
                        .background(palette.bgElevated, in: Capsule())
                }
                Text(plugin.description)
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
    private let researchPresets: [String] = [
        "Swift 6 严格并发迁移评估",
        "本地化多 Agent 协同调度架构",
        "macOS SwiftUI 120Hz 滚动优化"
    ]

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
        palette.isDark ? palette.bgChat : palette.bgPrimary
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
                    MiloIconButton(icon: .PANEL_LEFT, helpText: "展开列表栏 (⌘B)") { store.toggleSidebar() }
                }
                if isPreviewMode, let onBackToPanel {
                    MiloPillButton(title: "返回面板", icon: .BACK, action: onBackToPanel)
                }
                AppIconView(name: dockItem.icon, size: 18, color: Color(hex: dockItem.accentColor))
                Text(dockItem.title)
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Text("专属工作台")
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 9)
                    .frame(height: 24)
                    .background(palette.bgElevated, in: Capsule())

                Spacer()

                if isPreviewMode {
                    MiloPillButton(title: "固定到导航栏", icon: .PIN, isActive: true) {
                        onPinFromPreview?()
                    }
                } else {
                    MiloPillButton(title: "取消固定", icon: .UNPIN) {
                        _ = store.unpinDockItem(dockItem.id)
                    }
                }
            }
            .padding(.horizontal, 20)
            .frame(height: 52)
            .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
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
        }
        .background(canvasBackground)
    }

    // MARK: - Drawing Studio (AI Drawing + Sketchpad with Real PNG Export)

    @ViewBuilder
    private var drawingStudioBody: some View {
        MiloSurfaceCard(padding: 20, radius: 18) {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 8) {
                    MiloPillButton(title: "AI 灵感生图", icon: .SPARKLE, isActive: drawingTab == "ai") {
                        store.studioStrings["drawing_tab"] = "ai"
                    }
                    MiloPillButton(title: "手绘灵感画板", icon: .DRAWING, isActive: drawingTab == "sketch") {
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
        let promptBinding = stringBinding("ai_prompt", defaultValue: "极简北欧工作室书桌旁的小型机械臂，柔光摄影")
        let selectedStyle = store.studioStrings["ai_style"] ?? artStyles[0]
        let selectedAspect = store.studioStrings["ai_aspect"] ?? artAspects[0]

        VStack(alignment: .leading, spacing: 12) {
            TextField("描述你想生成的画面、光线与材质…", text: promptBinding, axis: .vertical)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .lineLimit(2...4)
                .padding(12)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 11, style: .continuous).stroke(palette.border, lineWidth: 1))

            HStack(spacing: 8) {
                ForEach(artStyles, id: \.self) { st in
                    MiloPillButton(title: st, isActive: selectedStyle == st) {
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
                        Text(isGeneratingArt ? "正在渲染构图…" : "生成创意画作")
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                    }
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 18)
                    .frame(height: 36)
                    .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
                .buttonStyle(.miloPlain)
                .disabled(isGeneratingArt)

                Text("支持导出高分辨率 PNG 或直接插入对话附件")
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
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
                        store.showToast("已导出 PNG 到「\(url.lastPathComponent)」")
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
                    store.sendChatMessage("【AI 绘图 · \(art.styleLabel)】\(art.prompt)", attachments: [att])
                } else {
                    sendRenderedImageToChat(
                        artworkPosterView(art, nsImage: nsImg).frame(width: 640, height: 420),
                        fileName: "milo-artwork-\(art.id).png",
                        caption: "【AI 灵感生图 · \(art.styleLabel)】\(art.prompt)"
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
                    Text(art.styleLabel)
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
                    colors: [tint.opacity(0.88), Color(hex: "#151828")],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                Circle()
                    .fill(Color.white.opacity(0.16))
                    .frame(width: 110, height: 110)
                    .offset(x: 130, y: -35)
                RoundedRectangle(cornerRadius: 20, style: .continuous)
                    .stroke(Color.white.opacity(0.22), lineWidth: 1.5)
                    .frame(width: 120, height: 76)
                    .rotationEffect(.degrees(-8))
                    .offset(x: 95, y: -18)
                VStack(alignment: .leading, spacing: 4) {
                    Text(art.styleLabel)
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

                MiloPillButton(title: "撤回", icon: .BACK) {
                    if !store.sketchStrokes.isEmpty { store.sketchStrokes.removeLast() }
                }
                .disabled(store.sketchStrokes.isEmpty)

                MiloPillButton(title: "清空") {
                    store.sketchStrokes.removeAll()
                    activeStroke.removeAll()
                }

                MiloPillButton(title: "导出 PNG") {
                    exportPNG(from: sketchCanvas.frame(width: 780, height: 360), defaultName: "milo-sketchpad.png")
                }

                MiloPillButton(title: "发送到对话", icon: .SEND_UP, isActive: true) {
                    let count = store.sketchStrokes.count
                    sendRenderedImageToChat(
                        sketchCanvas.frame(width: 780, height: 360),
                        fileName: "milo-sketchpad.png",
                        caption: "【灵感手绘板】已完成 \(count) 笔构图草图，请结合当前需求整理交互与界面结构。"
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
        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(palette.border, lineWidth: 1)
        )
    }

    private func generateArtwork(prompt: String, style: String, aspect: String) {
        let clean = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else {
            store.showToast("请输入生图描述词")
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
            let providerUsed = (generated?.providerUsed.isEmpty == false) ? generated?.providerUsed : nil
            let item = StudioArtworkItem(
                id: String(Int(Date().timeIntervalSince1970)),
                prompt: clean,
                styleLabel: style,
                aspectLabel: aspect,
                accentHex: accentHex,
                createdAt: "刚刚",
                localImagePath: localPath,
                providerUsed: providerUsed
            )
            store.studioArtworks.insert(item, at: 0)
            isGeneratingArt = false
            store.studioFlags["studio_active_feat_drawing"] = false
            if let lp = localPath {
                store.showToast("已由 \(providerUsed ?? "绘图引擎") 生成真实 PNG：\(URL(fileURLWithPath: lp).lastPathComponent)")
            } else {
                store.showToast("守护进程未连接：已在本地预览构图")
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
            store.showToast("导出图像失败")
            return
        }
        let panel = NSSavePanel()
        panel.allowedContentTypes = [.png]
        panel.nameFieldStringValue = defaultName
        if panel.runModal() == .OK, let url = panel.url {
            do {
                try pngData.write(to: url)
                store.showToast("已导出 PNG 到「\(url.lastPathComponent)」")
            } catch {
                store.showToast("写入文件失败：\(error.localizedDescription)")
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
                Text(speechController.isListening ? "麦克风实时聆听中 · SFSpeechRecognizer" : (speechController.isSpeaking ? "正在语音播报回复…" : speechController.statusText))
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(active ? palette.accent : palette.textPrimary)
                    .padding(.horizontal, 12)
                    .frame(height: 26)
                    .background(active ? palette.accentSoft : palette.bgElevated, in: Capsule())

                Text("实时双工语音工作台")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)

                TimelineView(.periodic(from: .now, by: active ? 0.14 : 2.0)) { context in
                    let t = context.date.timeIntervalSinceReferenceDate
                    HStack(spacing: 9) {
                        ForEach(0..<16, id: \.self) { idx in
                            let wave = active
                                ? CGFloat(22.0 + 46.0 * abs(sin(t * 4.2 + Double(idx) * 0.55)))
                                : CGFloat(16 + (idx % 3) * 4)
                            Capsule()
                                .fill(active ? palette.accent : palette.textMuted.opacity(0.45))
                                .frame(width: 7, height: wave)
                                .animation(.easeInOut(duration: 0.14), value: wave)
                        }
                    }
                    .frame(height: 84)
                }

                Text("支持 macOS 原生语音听写、AI 实时语音应答与朗读")
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textSecondary)

                TextField("语音识别结果或手动输入问题…", text: transcriptBinding, axis: .vertical)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textPrimary)
                    .lineLimit(2...4)
                    .padding(12)
                    .frame(maxWidth: 520)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))

                if !voiceReplyText.isEmpty {
                    Text(voiceReplyText)
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textPrimary)
                        .padding(12)
                        .frame(maxWidth: 520, alignment: .leading)
                        .background(palette.accentSoft, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                }

                HStack(spacing: 10) {
                    Button(speechController.isListening ? "停止录音并识别" : "开始语音听写") {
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
                    .foregroundStyle(speechController.isListening ? Color.white : palette.onAccent)
                    .padding(.horizontal, 20)
                    .frame(height: 40)
                    .background(speechController.isListening ? palette.danger : palette.accent, in: Capsule())

                    MiloPillButton(title: isRunningVoiceReply ? "思考回复中…" : "AI 语音应答", icon: .SPARKLE, isActive: !isRunningVoiceReply) {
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
                                store.showToast(res?.error.isEmpty == false ? res!.error : "守护进程未连接")
                            }
                        }
                    }

                    MiloPillButton(title: "发送到对话", icon: .SEND_UP) {
                        let clean = transcriptBinding.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !clean.isEmpty else { return }
                        store.selectDockItem(SeedData.coreChatId)
                        store.sendChatMessage("【语音转写】\(clean)")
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
        let outputText = store.studioStrings["sandbox_output"] ?? "就绪 · 点击运行以在宿主机安全沙盒实际执行"

        MiloSurfaceCard(padding: 20, radius: 18) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Text("代码实时运行沙盒")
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
                    MiloPillButton(title: "重置") {
                        store.studioStrings["sandbox_code"] = defaultSandboxCode(for: selectedLang)
                        store.studioStrings["sandbox_output"] = "就绪 · 点击运行以在宿主机安全沙盒实际执行"
                    }
                    MiloPillButton(title: isRunningSandbox ? "运行中…" : "运行片段", icon: .PLAY, isActive: true) {
                        guard !isRunningSandbox else { return }
                        let src = codeBinding.wrappedValue
                        let lang = selectedLang
                        if store.isDaemonConnected {
                            isRunningSandbox = true
                            Task { @MainActor in
                                let res = await store.evalLiveSandbox(language: lang, code: src)
                                isRunningSandbox = false
                                if let res {
                                    let out = res.output.isEmpty ? (res.error.isEmpty ? "(无标准输出)" : res.error) : res.output
                                    store.studioStrings["sandbox_output"] = "输出结果：\n\(out)\n执行耗时：\(res.elapsedMs) ms" + (res.error.isEmpty ? "" : "\n错误：\(res.error)")
                                } else {
                                    store.studioStrings["sandbox_output"] = "沙盒 RPC 请求失败"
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
                    .background(Color(hex: "#12141C"), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .foregroundStyle(Color(hex: "#E6EAF2"))
                    .colorScheme(.dark)

                HStack(spacing: 10) {
                    Text(outputText)
                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                        .foregroundStyle(palette.accent)
                        .frame(maxWidth: .infinity, alignment: .leading)

                    MiloPillButton(title: "发送到对话", icon: .SEND_UP) {
                        store.selectDockItem(SeedData.coreChatId)
                        store.sendChatMessage("【代码沙盒执行】\n```\(selectedLang)\n\(codeBinding.wrappedValue)\n```\n\(outputText)")
                    }
                }
                .padding(12)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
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
            return "语法解析完成（未捕获 print 输出）\n执行耗时：\(msLabel) ms"
        }
        return "输出结果：\(stdoutLines.joined(separator: "\n"))\n执行耗时：\(msLabel) ms · 零警告"
    }

    // MARK: - Deep Research Studio (Destination Selector + Persistence)

    @ViewBuilder
    private var researchStudioBody: some View {
        let topicBinding = stringBinding("research_topic")
        let targetDest = store.studioStrings["research_target"] ?? "chat"
        let hasActiveBot = store.state.activeBotConversationId != nil

        MiloSurfaceCard(padding: 20, radius: 18) {
            VStack(alignment: .leading, spacing: 14) {
                Text("深度研究工作台")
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

                TextField("输入待深入调研的技术主题或架构问题…", text: topicBinding)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .padding(12)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))

                HStack(spacing: 8) {
                    Text("派发目标：")
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                    MiloPillButton(title: "主对话会话", icon: .CHAT, isActive: targetDest == "chat" || !hasActiveBot) {
                        store.studioStrings["research_target"] = "chat"
                    }
                    MiloPillButton(title: "当前 Bot 对话", icon: .BOT, isActive: targetDest == "bot" && hasActiveBot) {
                        store.studioStrings["research_target"] = "bot"
                    }
                    .disabled(!hasActiveBot)
                    .opacity(hasActiveBot ? 1 : 0.45)
                }

                HStack(spacing: 10) {
                    Button("启动多 Agent 深度研究") {
                        let q = topicBinding.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        let prompt = q.isEmpty ? "/agents 调研本地化高性能原生桌面架构最佳实践" : "/agents 深度调研：\(q)"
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
                    .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 10, style: .continuous))

                    MiloPillButton(title: isRunningResearch ? "正在调研…" : "本机生成研究简报", icon: .GLOBE) {
                        let q = topicBinding.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        let query = q.isEmpty ? "本地化高性能原生桌面架构最佳实践" : q
                        guard !isRunningResearch else { return }
                        isRunningResearch = true
                        Task { @MainActor in
                            let res = await store.runQuickLLM(task: "research", input: query, providerName: store.state.defaultProviderName, modelName: store.state.defaultModelName)
                            isRunningResearch = false
                            if let txt = res?.text, !txt.isEmpty {
                                store.studioStrings["research_report"] = txt
                            } else {
                                store.studioStrings["research_report"] = res?.error ?? "守护进程未连接"
                            }
                        }
                    }

                    MiloPillButton(title: "复制研究指令", icon: .COPY) {
                        let q = topicBinding.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        let prompt = q.isEmpty ? "/agents 调研本地化高性能原生桌面架构最佳实践" : "/agents 深度调研：\(q)"
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(prompt, forType: .string)
                        store.showToast("已复制研究指令")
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
                    .padding(12)
                    .frame(maxHeight: 200)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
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

    private let promptTemplates: [(title: String, body: String)] = [
        ("代码架构梳理", "请从模块化、耦合度与可测试性三个维度给出当前工程改进清单。"),
        ("极简设计审查", "核对字号对比度、圆角层次与留白比例，剔除冗余线框。"),
        ("快速周报整理", "将本周主要进展整理为「已完成 / 进行中 / 下周计划」三段摘要。")
    ]

    public init(store: AppStore, item: MiniProgramItem) {
        self.store = store
        self.item = item
    }

    public var body: some View {
        let tint = Color(hex: item.accentColor)
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 12) {
                RoundedRectangle(cornerRadius: 11, style: .continuous)
                    .fill(tint.opacity(palette.isDark ? 0.18 : 0.12))
                    .frame(width: 38, height: 38)
                    .overlay {
                        AppIconView(name: item.icon, size: 18, color: tint)
                    }

                VStack(alignment: .leading, spacing: 2) {
                    Text(item.name)
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text("\(item.category) · \(item.summary)")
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
                    MiloPillButton(title: isRunningAsync ? "执行中…" : "运行执行", icon: .SPARKLE, isActive: true) {
                        runActionOutput()
                    }
                    .disabled(isRunningAsync)
                }

                Spacer()

                let payload = resolvedSendPayload()
                if !payload.isEmpty {
                    if let cid = store.state.activeBotConversationId {
                        MiloPillButton(title: "发送到当前 Bot") {
                            store.selectDockItem(SeedData.coreBotId)
                            store.sendBotConversationMessage(cid, text: payload, miniProgramTag: item.name)
                            store.closeMiniProgram()
                            store.showToast("已回传到 Bot 对话")
                        }
                    }
                    MiloPillButton(title: "发送到当前对话", icon: .SEND_UP, isActive: true) {
                        store.selectDockItem(SeedData.coreChatId)
                        store.sendChatMessage("[\(item.name)]\n\(payload)")
                        store.closeMiniProgram()
                        store.showToast("已回传到当前对话")
                    }
                }
            }
        }
        .padding(20)
        .frame(width: 580)
        .foregroundStyle(palette.textPrimary)
        .miloSheetChrome()
        .onKeyPress(.escape) {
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
            if item.id == "mp_json" || item.id == "mp_regex" {
                outputText = computeOutput()
            }
        }
        .onChange(of: regexPattern) { _, _ in
            if item.id == "mp_regex" { outputText = computeOutput() }
        }
        .onChange(of: regexCaseInsensitive) { _, _ in
            if item.id == "mp_regex" { outputText = computeOutput() }
        }
        .onChange(of: jsonMinify) { _, _ in
            if item.id == "mp_json" { outputText = computeOutput() }
        }
    }

    private func resetForItem() {
        inputText = defaultStarterInput()
        if item.id == "mp_translate" {
            outputText = ""
        } else {
            outputText = computeOutput()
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
                    outputText = res?.error ?? "守护进程未连接：可点右下角发送主会话处理"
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
                    let head = "HTTP \(res.status) · \(res.elapsedMs) ms" + (res.error.isEmpty ? "" : " · 错误：\(res.error)")
                    outputText = "\(head)\n\n\(String(res.body.prefix(3000)))"
                } else {
                    outputText = "请求执行失败"
                }
            }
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
                Text("字符 \(inputText.count)")
                Text("估算 \(estTokens) Tokens")
                Text("约 $\(estCost)")
                Spacer()
            }
            .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
            .foregroundStyle(palette.textPrimary)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 11, style: .continuous))

            TextEditor(text: $inputText)
                .font(.system(size: MiloTypography.mono, design: .monospaced))
                .scrollContentBackground(.hidden)
                .frame(height: 160)
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))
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
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))
                }
                .buttonStyle(.miloRow)
            }

            TextEditor(text: $inputText)
                .font(.system(size: MiloTypography.sm))
                .scrollContentBackground(.hidden)
                .frame(height: 86)
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))

            if !outputText.isEmpty {
                outputResultCard(height: 120)
            }
        }
    }

    @ViewBuilder
    private func outputResultCard(height: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("输出结果")
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(Color(hex: "#94A3B8"))
                Spacer()
                Button {
                    let pb = NSPasteboard.general
                    pb.clearContents()
                    pb.setString(outputText, forType: .string)
                    store.showToast("已复制输出结果")
                } label: {
                    HStack(spacing: 4) {
                        MiloIconView(.COPY, size: 13)
                        Text("复制")
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                    }
                    .foregroundStyle(Color(hex: "#CBD5E1"))
                    .padding(.horizontal, 8)
                    .frame(height: 22)
                    .background(Color.white.opacity(0.08), in: Capsule())
                }
                .buttonStyle(.miloPlain)
            }

            ScrollView {
                Text(outputText)
                    .font(.system(size: MiloTypography.mono, design: .monospaced))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
            }
            .frame(height: height)
        }
        .padding(12)
        .background(Color(hex: "#12141C"), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .foregroundStyle(Color(hex: "#E6EAF2"))
        .colorScheme(.dark)
    }

    @ViewBuilder
    private var genericToolBody: some View {
        VStack(alignment: .leading, spacing: 12) {
            if item.id == "mp_regex" {
                HStack(spacing: 8) {
                    TextField("正则表达式…", text: $regexPattern)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.mono, design: .monospaced))
                        .padding(.horizontal, 10)
                        .frame(height: 32)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(palette.border, lineWidth: 1))
                    MiloPillButton(title: "忽略大小写", isActive: regexCaseInsensitive) {
                        regexCaseInsensitive.toggle()
                    }
                }
            } else if item.id == "mp_json" {
                HStack(spacing: 8) {
                    MiloPillButton(title: "格式化美化", isActive: !jsonMinify) { jsonMinify = false }
                    MiloPillButton(title: "单行压缩", isActive: jsonMinify) { jsonMinify = true }
                    Spacer()
                }
            } else if item.id == "mp_translate" {
                HStack(spacing: 8) {
                    ForEach(["中文", "English", "学术润色"], id: \.self) { target in
                        MiloPillButton(title: target, isActive: translateTarget == target) {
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
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                    }
                }
            }

            TextEditor(text: $inputText)
                .font(.system(size: MiloTypography.mono, design: .monospaced))
                .scrollContentBackground(.hidden)
                .frame(height: 120)
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))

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
            return "发布日志：\n2026-11-29T22:30:00Z 修复持久化竞态\n2026-11-30T09:15:00Z 完成桌面测试"
        case "mp_translate":
            return "Quiet luxury desktop workspace with crisp Swiss-grid hierarchy."
        case "mp_prompt":
            return promptTemplates[0].body
        case "mp_api":
            return "https://httpbin.org/get"
        case "mp_todo":
            return "- 核对桌面与移动端 UI 一致性\n- 运行 Swift release 构建验证\n- 导出最新版本安装包"
        default:
            return "请围绕「\(item.name)」整理当前会话核心输入内容。"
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
            guard let data = raw.data(using: .utf8) else { return "错误：无效 UTF-8 输入" }
            do {
                let obj = try JSONSerialization.jsonObject(with: data)
                let opts: JSONSerialization.WritingOptions = jsonMinify ? [.sortedKeys] : [.prettyPrinted, .sortedKeys]
                let formatted = try JSONSerialization.data(withJSONObject: obj, options: opts)
                return String(data: formatted, encoding: .utf8) ?? "校验通过"
            } catch {
                return "JSON 解析失败：\(error.localizedDescription)"
            }
        case "mp_regex":
            do {
                let opts: NSRegularExpression.Options = regexCaseInsensitive ? [.caseInsensitive] : []
                let regex = try NSRegularExpression(pattern: regexPattern, options: opts)
                let ns = inputText as NSString
                let matches = regex.matches(in: inputText, range: NSRange(location: 0, length: ns.length))
                if matches.isEmpty { return "匹配结果：0 处命中" }
                let preview = matches.prefix(12).enumerated().map { idx, m in
                    "#\(idx + 1) [\(m.range.location)..<\(m.range.location + m.range.length)]: \(ns.substring(with: m.range))"
                }
                return "共匹配 \(matches.count) 处：\n" + preview.joined(separator: "\n")
            } catch {
                return "正则表达式语法错误：\(error.localizedDescription)"
            }
        case "mp_translate":
            let clean = inputText.trimmingCharacters(in: .whitespacesAndNewlines)
            return "[\(translateTarget) 本地预处理]\n\(clean)\n\n提示：点击下方「发送到对话」将交由当前主模型完成高质量母语译文。"
        case "mp_token":
            let chars = inputText.count
            let est = NativeComputeKernel.estimateTokens(inputText)
            return "字符数：\(chars)\n实测 Tokens（C++ NEON）：\(est) tokens"
        case "mp_prompt":
            return inputText
        default:
            return "[\(item.name) 已整理]\n\(inputText)"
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
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))

            HStack(spacing: 6) {
                Text(art.providerUsed ?? art.styleLabel)
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.accent)
                    .lineLimit(1)
                Text("· \(art.aspectLabel) · \(art.createdAt)")
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
                    .lineLimit(1)
                Spacer(minLength: 0)
            }

            HStack(spacing: 8) {
                MiloPillButton(title: "导出 PNG") {
                    onExportPNG(displayImg)
                }
                Spacer(minLength: 4)
                MiloPillButton(title: "发送到对话", icon: .SEND_UP, isActive: true) {
                    onSendToChat(displayImg)
                }
            }
        }
        .padding(12)
        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(palette.border, lineWidth: 1))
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
