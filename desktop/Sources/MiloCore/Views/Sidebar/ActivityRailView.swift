import SwiftUI
import UniformTypeIdentifiers

public struct ActivityRailView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore

    @State private var dropTargeted = false
    @State private var showUsagePopover = false
    @Namespace private var activePillNamespace

    public init(store: AppStore) {
        self.store = store
    }

    private var state: AppState { store.state }

    private var totalUnreadBots: Int {
        AppStore.visibleUnreadBotCount(in: state)
    }

    private var isActivelyViewingChatPage: Bool {
        state.activeDockId == SeedData.coreChatId && state.chatSubPage == .CHAT && state.viewingProjectId == nil
    }

    /// Dot only for things that need the user's attention (finished-but-unread replies),
    /// not for background activity that is merely running.
    private var hasUnreadChatCompletion: Bool {
        state.sessions.contains {
            $0.hasUnreadCompletion && !$0.isArchived && (!isActivelyViewingChatPage || $0.id != state.activeSessionId)
        }
    }

    private var railBackgroundColor: Color {
        state.sidebarOpen ? palette.bgRail : palette.bgChat
    }

    public var body: some View {
        VStack(spacing: 6) {
            // The window already insets content below the 32pt titlebar strip.
            // 3pt + 4pt group padding puts the first 38pt icon on the same
            // center line as the 52pt page headers.
            VStack(spacing: 6) {
                let dockSlice = Array(state.dockItems.prefix(SeedData.maxDockItems))
                let matchedActiveId = dockSlice.first(where: { isDockItemActive($0) })?.id
                ForEach(dockSlice) { item in
                    railDockButton(for: item, isMatchedPillOwner: item.id == matchedActiveId)
                }

                if dropTargeted && state.dockItems.count < SeedData.maxDockItems {
                    RoundedRectangle(cornerRadius: 12, style: .circular)
                        .fill(palette.accentSoft)
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .circular)
                                .stroke(palette.accent, style: StrokeStyle(lineWidth: 1.4, dash: [4, 3]))
                        )
                        .frame(width: 38, height: 38)
                        .overlay {
                            MiloIconView(.PLUS, size: 15, lineWidth: 2.0)
                                .foregroundStyle(palette.accent)
                        }
                }
            }
            .padding(.vertical, 4)
            .padding(.horizontal, 4)
            .background(
                dropTargeted ? palette.accentSoft.opacity(0.65) : Color.clear,
                in: RoundedRectangle(cornerRadius: 12, style: .circular)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .circular)
                    .stroke(dropTargeted ? palette.accent.opacity(0.5) : Color.clear, lineWidth: 1.2)
            )

            Rectangle()
                .fill(palette.border)
                .frame(width: 24, height: 1)
                .padding(.vertical, 4)

            // Codex quick vertical workspace shortcuts (matches Codex far-left rail)
            RailShortcutButton(
                icon: .FOLDER,
                isActive: state.activeDockId == SeedData.coreChatId
                    && (state.chatSubPage == .PROJECTS_HUB || state.chatSubPage == .PROJECT_OVERVIEW)
                    && !state.dockItems.contains { $0.kind == .PINNED_PROJECT && $0.targetId == state.viewingProjectId },
                helpText: L("项目", "Projects")
            ) {
                store.openProjectsHub()
            }

            RailShortcutButton(
                icon: .CLOCK,
                isActive: state.activeDockId == SeedData.coreChatId && state.chatSubPage == .SCHEDULED_TASKS,
                helpText: L("定时任务", "Scheduled Tasks")
            ) {
                store.openScheduledTasks()
            }

            RailShortcutButton(
                icon: .SEARCH,
                isActive: state.searchModalOpen,
                helpText: L("全局搜索 (⌘K)", "Global Search (⌘K)")
            ) {
                store.setSearchModalOpen(true)
            }

            Spacer(minLength: 0)

            // Bottom: quota ring popover + settings (theme lives in Settings > 外观)
            RailQuotaButton(
                remainingPercent: state.quota.remainingPercent,
                helpText: L("额度 \(state.quota.remainingPercent)%", "Quota \(state.quota.remainingPercent)%")
            ) {
                showUsagePopover.toggle()
            }
            .popover(isPresented: $showUsagePopover, arrowEdge: .trailing) {
                RailUsagePopoverView(
                    store: store,
                    onOpenSettings: {
                        showUsagePopover = false
                        store.openSettings(.SUBSCRIPTIONS)
                    },
                    onOpenQuotaPanel: {
                        showUsagePopover = false
                        store.setActivePanelSection("QUOTA")
                        store.selectDockItem(SeedData.corePanelId)
                    }
                )
                .environment(\.miloPalette, palette)
                .environment(\.miloLanguage, store.effectiveLanguage)
                .miloPopoverChrome()
            }

            RailAvatarSettingsButton(
                helpText: L("偏好设置 (⌘,)", "Preferences (⌘,)")
            ) {
                store.openSettings(.APPEARANCE)
            }
        }
        .padding(.top, 3)
        .padding(.bottom, 12)
        .frame(width: 52)
        .frame(maxHeight: .infinity)
        .background(railBackgroundColor.ignoresSafeArea(.container, edges: .top))
        .animation(MiloMotion.snappySpring, value: state.activeDockId)
        .animation(MiloMotion.snappySpring, value: state.chatSubPage)
        .animation(MiloMotion.snappySpring, value: state.searchModalOpen)
        .contentShape(Rectangle())
        .onDrop(of: [.utf8PlainText, .plainText, .text], isTargeted: $dropTargeted) { providers in
            handleRailDrop(providers)
        }
    }

    private func isDockItemActive(_ item: DockBarItem) -> Bool {
        if item.id == SeedData.coreChatId {
            return state.activeDockId == SeedData.coreChatId && state.chatSubPage == .CHAT
        }
        if item.kind == .PINNED_PROJECT {
            return state.activeDockId == item.id
                || (state.chatSubPage == .PROJECT_OVERVIEW && state.viewingProjectId == item.targetId)
        }
        if item.kind == .PINNED_FEATURE {
            switch item.targetId {
            case "feat_projects":
                return state.activeDockId == SeedData.coreChatId && state.chatSubPage == .PROJECTS_HUB
            case "feat_scheduled_tasks":
                return state.activeDockId == SeedData.coreChatId && state.chatSubPage == .SCHEDULED_TASKS
            case "feat_chief":
                return state.activeDockId == SeedData.coreBotId
                    && state.botViewMode == .CHAT
                    && state.activeBotConversationId != nil
                    && state.activeBotConversationId == store.chiefConversationId()
            case "feat_miniprograms":
                return state.activeDockId == item.id
                    || (state.activeDockId == SeedData.corePanelId && state.activePanelSection == PanelSection.miniPrograms.rawValue)
            default:
                return state.activeDockId == item.id
            }
        }
        return state.activeDockId == item.id
    }

    @ViewBuilder
    private func railDockButton(for item: DockBarItem, isMatchedPillOwner: Bool) -> some View {
        let isCore = item.kind == .CORE_CHAT || item.kind == .CORE_BOT || item.kind == .CORE_PANEL
        let isActive = isDockItemActive(item)

        let activity: ActivityIndicatorState = {
            if item.id == SeedData.coreChatId {
                return hasUnreadChatCompletion ? .COMPLETED_DOT : .NONE
            }
            if item.kind == .PINNED_PROJECT {
                return store.projectActivityState(item.targetId)
            }
            if item.kind == .PINNED_FEATURE {
                if item.targetId == "feat_chief" {
                    switch store.chiefRunState() {
                    case .RUNNING: return .RUNNING
                    case .APPROVAL_PAUSED, .QUESTION_PENDING, .TAKEOVER_REQUIRED: return .COMPLETED_DOT
                    default: return .NONE
                    }
                }
                return (store.studioFlags["studio_active_\(item.targetId)"] ?? false) ? .RUNNING : .NONE
            }
            return .NONE
        }()

        let unreadBadge: Int = {
            if item.id == SeedData.coreBotId { return totalUnreadBots }
            if item.kind == .PINNED_FEATURE && item.targetId == "feat_chief" { return store.chiefUnreadCount() }
            return 0
        }()

        let tip: String = {
            let title = MiloL10n.localize(item.title)
            if item.id == SeedData.coreBotId && totalUnreadBots > 0 {
                return L("\(title)（\(totalUnreadBots) 条未读）", "\(title) (\(totalUnreadBots) unread)")
            }
            if item.kind == .PINNED_FEATURE && item.targetId == "feat_chief" && unreadBadge > 0 {
                return L("\(title)（\(unreadBadge) 条未读）", "\(title) (\(unreadBadge) unread)")
            }
            return title
        }()

        let chiefAvatar: (style: BotAvatarStyle, color: String)? =
            (item.kind == .PINNED_FEATURE && item.targetId == "feat_chief")
            ? store.chiefAvatarStyleAndColor()
            : nil

        RailDockItemButton(
            item: item,
            chiefAvatar: chiefAvatar,
            isActive: isActive,
            isMatchedPillOwner: isMatchedPillOwner,
            isCore: isCore,
            activity: activity,
            unreadBadgeCount: unreadBadge,
            badgeCutoutColor: railBackgroundColor,
            activePillNamespace: activePillNamespace,
            helpText: tip,
            onSelect: { store.selectDockItem(item.id) },
            onUnpin: { store.unpinDockItem(item.id) },
            onReorderFrom: { draggedDockId in
                store.reorderDockItem(fromId: draggedDockId, toId: item.id)
            },
            onDropPinnablePayload: { payload in
                if let toast = store.handleRailDropPayload(payload) {
                    store.showToast(toast)
                }
            }
        )
    }

    private func handleRailDrop(_ providers: [NSItemProvider]) -> Bool {
        guard let provider = providers.first else { return false }
        let typeId = UTType.plainText.identifier
        guard provider.canLoadObject(ofClass: NSString.self) || provider.hasItemConformingToTypeIdentifier(typeId) else {
            return false
        }
        let processPayload: @Sendable (String) -> Void = { raw in
            let payload = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard payload.hasPrefix("panel:") || payload.hasPrefix("tile:") || payload.hasPrefix("project:") else {
                return
            }
            Task { @MainActor in
                if let toast = store.handleRailDropPayload(payload) {
                    store.showToast(toast)
                }
            }
        }
        if provider.canLoadObject(ofClass: NSString.self) {
            provider.loadObject(ofClass: NSString.self) { item, _ in
                guard let payload = item as? String else { return }
                processPayload(payload)
            }
            return true
        }
        provider.loadItem(forTypeIdentifier: typeId, options: nil) { item, _ in
            let payload: String? = if let s = item as? String {
                s
            } else if let data = item as? Data {
                String(data: data, encoding: .utf8)
            } else {
                nil
            }
            if let payload { processPayload(payload) }
        }
        return true
    }
}

private struct RailDockItemButton: View {
    @Environment(\.miloPalette) private var palette
    let item: DockBarItem
    var chiefAvatar: (style: BotAvatarStyle, color: String)? = nil
    let isActive: Bool
    let isMatchedPillOwner: Bool
    let isCore: Bool
    let activity: ActivityIndicatorState
    let unreadBadgeCount: Int
    let badgeCutoutColor: Color
    let activePillNamespace: Namespace.ID
    let helpText: String
    let onSelect: () -> Void
    let onUnpin: () -> Void
    let onReorderFrom: (String) -> Void
    let onDropPinnablePayload: (String) -> Void

    @State private var isHovered = false
    @State private var isDropTargeted = false

    private var borderlessActivePillFill: Color {
        palette.isDark ? Color.white.opacity(0.11) : Color.black.opacity(0.068)
    }

    /// Same as the Android borderless dock: draw the item's own icon, bolder when active.
    private var iconColor: Color {
        if isActive { return isCore ? palette.textPrimary : Color(hex: item.accentColor) }
        return isHovered ? palette.textPrimary : palette.textSecondary
    }

    var body: some View {
        let baseButton = Button(action: onSelect) {
            ZStack(alignment: .topTrailing) {
                ZStack {
                    if isDropTargeted {
                        RoundedRectangle(cornerRadius: 12, style: .circular)
                            .fill(palette.accentSoft)
                            .overlay(
                                RoundedRectangle(cornerRadius: 12, style: .circular)
                                    .stroke(palette.accent, lineWidth: 1.2)
                            )
                    } else if isActive && isMatchedPillOwner {
                        RoundedRectangle(cornerRadius: 12, style: .circular)
                            .fill(borderlessActivePillFill)
                            .matchedGeometryEffect(id: "miloRailActivePill", in: activePillNamespace)
                    } else if isActive {
                        RoundedRectangle(cornerRadius: 12, style: .circular)
                            .fill(borderlessActivePillFill)
                    } else if isHovered {
                        RoundedRectangle(cornerRadius: 12, style: .circular)
                            .fill(palette.bgHover)
                    }

                    if let chiefAvatar {
                        BotAvatarView(
                            style: chiefAvatar.style,
                            color: chiefAvatar.color,
                            size: 24,
                            compactReadabilityBoost: true
                        )
                    } else {
                        MiloIconView(item.icon.miloIcon, size: 20, lineWidth: isActive ? 2.1 : 1.75)
                            .foregroundStyle(iconColor)
                    }
                }
                .frame(width: 38, height: 38)

                if unreadBadgeCount > 0 {
                    Text(unreadBadgeCount > 99 ? "99+" : "\(unreadBadgeCount)")
                        .font(.system(size: MiloTypography.xs, weight: .bold).monospacedDigit())
                        .foregroundStyle(palette.onDanger)
                        .padding(.horizontal, 4.5)
                        .frame(minWidth: 18)
                        .frame(height: 18)
                        .background(palette.danger, in: Capsule(style: .circular))
                        .overlay(Capsule(style: .circular).stroke(badgeCutoutColor, lineWidth: 1.5))
                        .scaleEffect(0.76, anchor: .topTrailing)
                        .offset(x: 3, y: -2)
                } else if activity != .NONE {
                    ActivityDotView(activity: activity, size: 7)
                        .overlay(Circle().stroke(badgeCutoutColor, lineWidth: 1.5))
                        .offset(x: -3, y: 3)
                }
            }
            .frame(width: 38, height: 38)
            .contentShape(RoundedRectangle(cornerRadius: 12, style: .circular))
        }
        .buttonStyle(.miloPlain)
        .onHover { isHovered = $0 }
        .help(helpText)

        if isCore {
            baseButton
        } else {
            baseButton
                .onDrag {
                    NSItemProvider(object: "dock:\(item.id)" as NSString)
                }
                .onDrop(of: [.utf8PlainText, .plainText, .text], isTargeted: $isDropTargeted) { providers in
                    guard let provider = providers.first else { return false }
                    if provider.canLoadObject(ofClass: NSString.self) {
                        provider.loadObject(ofClass: NSString.self) { rawItem, _ in
                            guard let payload = (rawItem as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) else { return }
                            Task { @MainActor in
                                if payload.hasPrefix("dock:") {
                                    onReorderFrom(String(payload.dropFirst(5)))
                                } else if payload.hasPrefix("panel:") || payload.hasPrefix("tile:") || payload.hasPrefix("project:") {
                                    onDropPinnablePayload(payload)
                                }
                            }
                        }
                        return true
                    }
                    return false
                }
                .contextMenu {
                    Button(L("从导航栏取消固定", "Unpin from Rail")) { onUnpin() }
                }
        }
    }
}

private struct RailShortcutButton: View {
    @Environment(\.miloPalette) private var palette
    let icon: MiloIcon
    let isActive: Bool
    let helpText: String
    let action: () -> Void

    @State private var isHovered = false

    private var borderlessActivePillFill: Color {
        palette.isDark ? Color.white.opacity(0.11) : Color.black.opacity(0.068)
    }

    var body: some View {
        Button(action: action) {
            ZStack {
                if isActive {
                    RoundedRectangle(cornerRadius: 12, style: .circular)
                        .fill(borderlessActivePillFill)
                } else if isHovered {
                    RoundedRectangle(cornerRadius: 12, style: .circular)
                        .fill(palette.bgHover)
                }
                MiloIconView(icon, size: 19, lineWidth: isActive ? 2.1 : 1.75)
                    .foregroundStyle(isActive ? palette.textPrimary : (isHovered ? palette.textPrimary : palette.textSecondary))
            }
            .frame(width: 38, height: 38)
            .contentShape(RoundedRectangle(cornerRadius: 12, style: .circular))
        }
        .buttonStyle(.miloPlain)
        .onHover { isHovered = $0 }
        .help(helpText)
    }
}

private struct RailQuotaButton: View {
    @Environment(\.miloPalette) private var palette
    let remainingPercent: Int
    let helpText: String
    let action: () -> Void

    @State private var isHovered = false

    var body: some View {
        // The ring is a "used" gauge (green -> orange -> red as it fills),
        // matching RailUsagePopoverView & Settings thresholds (remaining <= 45% warn, <= 20% danger).
        let usedFraction = 1.0 - Double(max(0, min(100, remainingPercent))) / 100.0
        Button(action: action) {
            ContextRingGaugeView(fraction: usedFraction, size: 22, warningThreshold: 0.55, dangerThreshold: 0.80)
                .frame(width: 38, height: 38)
                .background(
                    isHovered ? palette.bgHover : Color.clear,
                    in: RoundedRectangle(cornerRadius: 12, style: .circular)
                )
                .contentShape(RoundedRectangle(cornerRadius: 12, style: .circular))
                .animation(MiloMotion.hover, value: isHovered)
        }
        .buttonStyle(.miloPlain)
        .onHover { isHovered = $0 }
        .help(helpText)
    }
}

private struct RailAvatarSettingsButton: View {
    @Environment(\.miloPalette) private var palette
    let helpText: String
    let action: () -> Void

    @State private var isHovered = false

    var body: some View {
        Button(action: action) {
            MiloIconView(.SETTINGS, size: 19, lineWidth: 1.75)
                .foregroundStyle(isHovered ? palette.textPrimary : palette.textSecondary)
                .frame(width: 38, height: 38)
                .background(
                    isHovered ? palette.bgHover : Color.clear,
                    in: RoundedRectangle(cornerRadius: 12, style: .circular)
                )
                .contentShape(RoundedRectangle(cornerRadius: 12, style: .circular))
                .animation(MiloMotion.hover, value: isHovered)
        }
        .buttonStyle(.miloPlain)
        .onHover { isHovered = $0 }
        .help(helpText)
    }
}

private struct RailUsagePopoverView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable var store: AppStore
    let onOpenSettings: () -> Void
    let onOpenQuotaPanel: () -> Void

    private var loggedInSubs: [ProviderSubscriptionState] {
        store.state.providerSubscriptions.filter { $0.authenticated }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Text(L("用量", "Usage"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloIconButton(icon: .REFRESH, size: 15, helpText: L("刷新用量", "Refresh usage")) {
                    _ = store.refreshHostSubscriptions()
                    store.showToast(L("正在刷新本机实时用量…", "Refreshing live usage…"))
                }
            }

            if loggedInSubs.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    Text(L("暂无已登录订阅", "No signed-in subscriptions"))
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textPrimary)
                    Text(L("请在终端登录 CLI 或前往设置填入 API Key。", "Sign in to a CLI in Terminal or configure an API Key in Settings."))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                }
                .padding(.vertical, 6)
            } else {
                ScrollView(.vertical, showsIndicators: true) {
                    VStack(alignment: .leading, spacing: 14) {
                        ForEach(loggedInSubs) { sub in
                            let tier = MiloQuotaFormatter.compactPlanTier(provider: sub.provider, rawPlan: sub.planLabel)
                            let showBars = sub.isEnabled && sub.hasQuotaWindow
                            VStack(alignment: .leading, spacing: 8) {
                                HStack(spacing: 7) {
                                    ProviderLogoView(provider: sub.provider, size: 17)
                                    Text(sub.provider)
                                        .font(.system(size: MiloTypography.base, weight: .semibold))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    if !tier.isEmpty {
                                        Text(tier)
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textMuted)
                                            .lineLimit(1)
                                    }
                                    Spacer(minLength: 6)
                                    if !showBars {
                                        let summaryText: String = {
                                            if !sub.isEnabled { return L("已停用", "Disabled") }
                                            if let stats = sub.usageStats {
                                                let m = stats.month
                                                let tok = "\(MiloQuotaFormatter.compactTokens(m.tokens)) Tokens"
                                                if m.costUsd > 0 || sub.provider == "DeepSeek" {
                                                    return "\(tok) · \(MiloQuotaFormatter.compactCostUSD(m.costUsd))"
                                                }
                                                return tok
                                            }
                                            return L("按需", "On-Demand")
                                        }()
                                        Text(summaryText)
                                            .font(.system(size: MiloTypography.xs).monospacedDigit())
                                            .foregroundStyle(palette.textMuted)
                                    }
                                }

                                if showBars {
                                    if !sub.quotaWindows.isEmpty {
                                        VStack(spacing: 6) {
                                            ForEach(sub.quotaWindows) { win in
                                                MiloQuotaWindowBar(
                                                    label: MiloQuotaFormatter.compactWindowLabel(windowId: win.id, rawLabel: win.label),
                                                    resetLabel: MiloQuotaFormatter.compactResetCountdown(win.resetLabel),
                                                    remainingPercent: win.remainingPercent,
                                                    isEnabled: true,
                                                    height: 34
                                                )
                                            }
                                        }
                                    } else {
                                        MiloQuotaWindowBar(
                                            label: L("额度", "Quota"),
                                            resetLabel: MiloQuotaFormatter.compactResetCountdown(sub.windowResetLabel),
                                            remainingPercent: sub.windowRemainingPercent,
                                            isEnabled: true,
                                            height: 34
                                        )
                                    }
                                }
                            }
                            .opacity(sub.isEnabled ? 1.0 : 0.56)
                        }
                    }
                    .padding(.trailing, 2)
                }
                .frame(maxHeight: 440)
            }

            Rectangle()
                .fill(palette.border)
                .frame(height: 1)

            HStack {
                Button(action: onOpenQuotaPanel) {
                    Text(L("额度面板", "Quota"))
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)

                Spacer()

                Button(action: onOpenSettings) {
                    HStack(spacing: 3) {
                        Text(L("设置", "Settings"))
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                        MiloIconView(.CHEVRON_RIGHT, size: 13)
                    }
                    .foregroundStyle(palette.textSecondary)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)
            }
        }
        .padding(16)
        .frame(width: 336)
    }
}
