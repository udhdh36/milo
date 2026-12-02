import SwiftUI

// MARK: - Codex-Style Project Context Menu Builder

@MainActor
public enum MiloProjectMenuBuilder {
    public static func entries(
        for project: ProjectItem,
        store: AppStore,
        onEditProject: @escaping () -> Void,
        onCreateSection: @escaping () -> Void,
        onRemoveProject: @escaping () -> Void
    ) -> [MiloContextMenuEntry] {
        let isDocked = store.state.dockItems.contains { $0.kind == .PINNED_PROJECT && $0.targetId == project.id }

        return [
            .item(
                id: "open_overview",
                title: "项目概览",
                icon: .PANEL,
                shortcutHint: "G",
                shortcutKey: "g"
            ) {
                store.openProjectOverview(project.id)
            },
            .item(
                id: "dock_pin",
                title: isDocked ? "从导航栏取消固定" : "固定到导航栏",
                icon: isDocked ? .UNPIN : .PIN
            ) {
                if isDocked {
                    if store.unpinDockItem("dock_\(project.id)") {
                        store.showToast("已从左侧导航栏取消固定「\(project.name)」")
                    }
                } else if let tile = store.state.pinnableTiles.first(where: { $0.kind == .PROJECT && $0.targetId == project.id }) {
                    if store.pinTileToDock(tile) {
                        store.showToast("已固定「\(project.name)」到左侧导航栏")
                    } else {
                        store.showToast("导航栏已满 \(SeedData.maxDockItems) 项，请先右键取消固定一项")
                    }
                }
            },
            .divider(id: "div_0"),
            .item(
                id: "pin",
                title: project.isPinned ? "取消置顶" : "置顶",
                icon: project.isPinned ? .UNPIN : .PIN,
                shortcutHint: "P",
                shortcutKey: "p"
            ) {
                let pinned = store.toggleProjectPinned(project.id)
                store.showToast(pinned ? "已置顶「\(project.name)」" : "已取消置顶「\(project.name)」")
            },
            .item(
                id: "edit",
                title: "编辑",
                icon: .SETTINGS,
                shortcutHint: "E",
                shortcutKey: "e",
                action: onEditProject
            ),
            .divider(id: "div_1"),
            .submenu(
                id: "sections",
                title: "分区",
                icon: .LIST_SECTIONS,
                children: sectionSubmenuEntries(
                    for: project,
                    store: store,
                    isDocked: isDocked,
                    onCreateSection: onCreateSection
                )
            ),
            .item(
                id: "finder",
                title: "在 Finder 中显示",
                icon: .FOLDER,
                shortcutHint: "O",
                shortcutKey: "o"
            ) {
                #if canImport(AppKit)
                MiloWorkspaceLauncher.revealProjectInFinder(
                    workspacePath: project.workspacePath,
                    projectName: project.name,
                    store: store
                )
                #endif
            },
            .divider(id: "div_2"),
            .item(
                id: "archive_chats",
                title: "归档聊天",
                icon: .ARCHIVE,
                shortcutHint: "A",
                shortcutKey: "a"
            ) {
                let count = store.archiveProjectSessions(project.id)
                if count > 0 {
                    store.showToast("已归档「\(project.name)」下的 \(count) 个聊天")
                } else {
                    store.showToast("「\(project.name)」下暂无可归档的聊天")
                }
            },
            .divider(id: "div_3"),
            .item(
                id: "remove_project",
                title: "移除项目",
                icon: .CLOSE,
                isDestructive: true,
                action: onRemoveProject
            )
        ]
    }

    public static func sectionSubmenuEntries(
        for project: ProjectItem,
        store: AppStore,
        isDocked: Bool = false,
        onCreateSection: @escaping () -> Void
    ) -> [MiloContextMenuEntry] {
        let currentSection = store.effectiveProjectSection(project)
        var items: [MiloContextMenuEntry] = store.projectSectionNames().map { sec in
            .item(
                id: "sec_\(sec)",
                title: sec,
                icon: nil,
                isSelected: currentSection == sec
            ) {
                store.setProjectSection(project.id, sectionName: sec)
                store.showToast("已移入分区「\(sec)」")
            }
        }
        items.append(.divider(id: "sec_div_create"))
        items.append(
            .item(
                id: "sec_new",
                title: "新建分区…",
                icon: .PLUS,
                action: onCreateSection
            )
        )
        return items
    }
}

// MARK: - Codex-Style Session Context Menu Builder

@MainActor
public enum MiloSessionMenuBuilder {
    public static func entries(
        for session: ChatSession,
        store: AppStore,
        onStartRename: @escaping () -> Void,
        onCreateProjectAndMove: @escaping () -> Void,
        onCreateSessionSection: @escaping () -> Void,
        onOpenAdvancedForkSheet: @escaping () -> Void,
        onDeleteForever: @escaping () -> Void
    ) -> [MiloContextMenuEntry] {
        [
            .item(
                id: "rename",
                title: "重命名",
                icon: .EDIT,
                shortcutHint: "R",
                shortcutKey: "r",
                action: onStartRename
            ),
            .item(
                id: "pin",
                title: session.isPinned ? "取消置顶" : "置顶",
                icon: session.isPinned ? .UNPIN : .PIN,
                shortcutHint: "P",
                shortcutKey: "p"
            ) {
                let pinned = store.toggleSessionPinned(session.id)
                store.showToast(pinned ? "已置顶聊天" : "已取消置顶")
            },
            .item(
                id: "unread",
                title: session.hasUnreadCompletion ? "标记为已读" : "标记为未读",
                icon: session.hasUnreadCompletion ? .EYE_OFF : .EYE,
                shortcutHint: "U",
                shortcutKey: "u"
            ) {
                let unread = store.toggleSessionUnread(session.id)
                store.showToast(unread ? "已标记为未读" : "已标记为已读")
            },
            .submenu(
                id: "project",
                title: "项目",
                icon: .FOLDER_INPUT,
                children: projectSubmenuEntries(
                    for: session,
                    store: store,
                    onCreateProjectAndMove: onCreateProjectAndMove
                )
            ),
            .submenu(
                id: "section",
                title: "分区",
                icon: .LIST_SECTIONS,
                children: sectionSubmenuEntries(
                    for: session,
                    store: store,
                    onCreateSessionSection: onCreateSessionSection
                )
            ),
            .divider(id: "div_1"),
            .submenu(
                id: "branch",
                title: "创建聊天分支",
                icon: .BRANCH_SPLIT,
                children: branchSubmenuEntries(
                    for: session,
                    store: store,
                    onOpenAdvancedForkSheet: onOpenAdvancedForkSheet
                )
            ),
            .divider(id: "div_2"),
            .item(
                id: "share",
                title: "分享",
                icon: .SHARE_UP
            ) {
                #if canImport(AppKit)
                MiloWorkspaceLauncher.shareSession(session, store: store)
                #endif
            },
            .submenu(
                id: "copy",
                title: "复制",
                icon: .COPY,
                children: copySubmenuEntries(for: session, store: store)
            ),
            .divider(id: "div_3"),
            .item(
                id: "open_window",
                title: "在新窗口中打开",
                icon: .WINDOW_PLUS,
                shortcutHint: "W",
                shortcutKey: "w"
            ) {
                #if canImport(AppKit)
                MiloSessionWindowManager.shared.openSessionInNewWindow(sessionId: session.id, store: store)
                #endif
            },
            .divider(id: "div_4"),
            .item(
                id: "lock",
                title: session.isLocked ? "解锁聊天" : "锁定保护",
                icon: .LOCK,
                shortcutHint: "L",
                shortcutKey: "l"
            ) {
                let locked = store.toggleSessionLocked(session.id)
                store.showToast(locked ? "已锁定保护，禁止误删" : "已解除锁定")
            },
            .item(
                id: "archive",
                title: session.isArchived ? "恢复归档" : "归档",
                icon: .ARCHIVE,
                shortcutHint: "A",
                shortcutKey: "a"
            ) {
                let archived = store.toggleSessionArchived(session.id)
                store.showToast(archived ? "已归档聊天" : "已恢复聊天")
            },
            .item(
                id: "delete_forever",
                title: "永久删除",
                icon: .TRASH,
                isDestructive: true,
                action: onDeleteForever
            )
        ]
    }

    public static func projectSubmenuEntries(
        for session: ChatSession,
        store: AppStore,
        onCreateProjectAndMove: @escaping () -> Void
    ) -> [MiloContextMenuEntry] {
        var items: [MiloContextMenuEntry] = [
            .item(
                id: "proj_none",
                title: "无项目",
                icon: nil,
                isSelected: session.projectId == nil
            ) {
                _ = store.moveSessionToProject(session.id, targetProjectId: nil)
                store.showToast("已移出项目文件夹")
            }
        ]
        if !store.state.projects.isEmpty {
            items.append(.divider(id: "proj_div_list"))
            for proj in store.state.projects {
                items.append(
                    .item(
                        id: "proj_\(proj.id)",
                        title: proj.name,
                        icon: .FOLDER,
                        isSelected: session.projectId == proj.id
                    ) {
                        _ = store.moveSessionToProject(session.id, targetProjectId: proj.id)
                        store.showToast("已移入「\(proj.name)」")
                    }
                )
            }
        }
        items.append(.divider(id: "proj_div_new"))
        items.append(
            .item(
                id: "proj_create",
                title: "新建项目…",
                icon: .PLUS,
                action: onCreateProjectAndMove
            )
        )
        return items
    }

    public static func sectionSubmenuEntries(
        for session: ChatSession,
        store: AppStore,
        onCreateSessionSection: @escaping () -> Void
    ) -> [MiloContextMenuEntry] {
        let current = store.effectiveSessionSection(session)
        var items: [MiloContextMenuEntry] = store.sessionSectionNames().map { sec in
            .item(
                id: "ssec_\(sec)",
                title: sec,
                icon: nil,
                isSelected: current == sec
            ) {
                _ = store.setSessionSection(session.id, sectionName: sec)
                store.showToast("已归入分区「\(sec)」")
            }
        }
        items.append(.divider(id: "ssec_div_new"))
        items.append(
            .item(
                id: "ssec_create",
                title: "新建分区…",
                icon: .PLUS,
                action: onCreateSessionSection
            )
        )
        return items
    }

    public static func branchSubmenuEntries(
        for session: ChatSession,
        store: AppStore,
        onOpenAdvancedForkSheet: @escaping () -> Void
    ) -> [MiloContextMenuEntry] {
        var items: [MiloContextMenuEntry] = [
            .item(
                id: "branch_here",
                title: "直接创建聊天分支",
                icon: .BRANCH_SPLIT
            ) {
                _ = store.forkSessionFromMessage(
                    sourceSessionId: session.id,
                    upToMessageId: nil,
                    targetProjectId: session.projectId
                )
                store.showToast("已创建聊天分支")
            }
        ]
        if session.projectId != nil {
            items.append(
                .item(
                    id: "branch_standalone",
                    title: "分支为独立聊天",
                    icon: .BRANCH_SPLIT
                ) {
                    _ = store.forkSessionFromMessage(
                        sourceSessionId: session.id,
                        upToMessageId: nil,
                        targetProjectId: nil
                    )
                    store.showToast("已创建独立聊天分支")
                }
            )
        }
        items.append(.divider(id: "branch_div_adv"))
        items.append(
            .item(
                id: "branch_advanced",
                title: "选择消息节点分叉…",
                icon: .FORK,
                action: onOpenAdvancedForkSheet
            )
        )
        return items
    }

    public static func copySubmenuEntries(
        for session: ChatSession,
        store: AppStore
    ) -> [MiloContextMenuEntry] {
        let lastReply = session.messages.last(where: { !$0.isUser })?.text ?? session.messages.last?.text ?? session.title
        return [
            .item(
                id: "copy_last",
                title: "复制最后一条回复",
                icon: .CHAT
            ) {
                #if canImport(AppKit)
                MiloWorkspaceLauncher.copyToClipboard(lastReply, toastMessage: "已复制最后一条回复", store: store)
                #endif
            },
            .item(
                id: "copy_markdown",
                title: "复制完整对话",
                icon: .FILE
            ) {
                #if canImport(AppKit)
                let md = store.exportSessionMarkdown(session.id)
                MiloWorkspaceLauncher.copyToClipboard(md, toastMessage: "已复制完整 Markdown 对话", store: store)
                #endif
            },
            .item(
                id: "copy_title",
                title: "复制聊天标题",
                icon: .SELECT_TEXT
            ) {
                #if canImport(AppKit)
                MiloWorkspaceLauncher.copyToClipboard(session.title, toastMessage: "已复制聊天标题", store: store)
                #endif
            },
            .item(
                id: "copy_id",
                title: "复制会话 ID",
                icon: .CODE
            ) {
                #if canImport(AppKit)
                MiloWorkspaceLauncher.copyToClipboard(session.id, toastMessage: "已复制会话 ID", store: store)
                #endif
            }
        ]
    }
}

// MARK: - Sidebar View

private struct SideChatCreateTarget: Identifiable {
    let id = UUID()
    let conversationId: String?
    let botId: String?
    let defaultTitle: String
}

public struct SidebarView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public var sidebarWidth: CGFloat = 256
    public let onCreateProject: () -> Void
    public let onCreateBotOrGroup: (Bool) -> Void

    @State private var collapsedSections: Set<String> = []
    @State private var expandedProjects: [String: Bool] = [:]
    @State private var showAllProjectThreads: Set<String> = []
    @State private var archivedOpen = false
    @State private var activityFilterOnly = false
    @State private var showAppMenuPopover = false
    @State private var renamingSessionId: String? = nil
    @State private var renameDraft = ""
    @State private var editingProject: ProjectItem? = nil
    @State private var deletingProject: ProjectItem? = nil
    @State private var moveSessionIdForNewProject: String? = nil
    @State private var showCreateProjectAndMoveSheet = false
    @State private var creatingSectionForProject: ProjectItem? = nil
    @State private var creatingSectionForSession: ChatSession? = nil
    @State private var forkingSession: ChatSession? = nil
    @State private var deletingSession: ChatSession? = nil
    @State private var showBotSearch = false
    @FocusState private var botSearchFocused: Bool
    @State private var showBotCreatePopover = false
    @State private var renamingBotConv: BotConversation? = nil
    @State private var renamingBotContact: BotContact? = nil
    @State private var creatingSideChatTarget: SideChatCreateTarget? = nil
    @State private var deletingBotConv: BotConversation? = nil
    @State private var deletingBotContact: BotContact? = nil

    public init(
        store: AppStore,
        sidebarWidth: CGFloat = 256,
        onCreateProject: @escaping () -> Void,
        onCreateBotOrGroup: @escaping (Bool) -> Void
    ) {
        self.store = store
        self.sidebarWidth = sidebarWidth
        self.onCreateProject = onCreateProject
        self.onCreateBotOrGroup = onCreateBotOrGroup
    }

    private var state: AppState { store.state }

    private var isChatSidebarMode: Bool {
        if state.activeDockId == SeedData.coreBotId { return false }
        if state.activeDockId == SeedData.corePanelId { return false }
        if state.dockItems.contains(where: { $0.id == state.activeDockId && ($0.kind == .PINNED_FEATURE || $0.kind == .PINNED_PANEL_SECTION) }) {
            return false
        }
        return true
    }

    private var totalUnreadBots: Int {
        AppStore.visibleUnreadBotCount(in: state)
    }

    private func matchesActivityFilter(_ sess: ChatSession) -> Bool {
        if !activityFilterOnly { return true }
        return store.sessionActivityState(sess) != .NONE || sess.isRunning || sess.hasUnreadCompletion
    }

    private func sortPinnedFirst(_ items: [ChatSession]) -> [ChatSession] {
        items.filter(\.isPinned) + items.filter { !$0.isPinned }
    }

    private var standaloneSessions: [ChatSession] {
        let raw = state.sessions.filter { $0.projectId == nil && !$0.isArchived && $0.parentSessionId == nil && matchesActivityFilter($0) }
        return sortPinnedFirst(raw)
    }

    public var body: some View {
        VStack(spacing: 0) {
            // Header row: same 52pt height as the page headers so all columns line up.
            HStack(spacing: 6) {
                Button {
                    showAppMenuPopover.toggle()
                } label: {
                    HStack(spacing: 5) {
                        Text("Milo")
                            .font(.system(size: MiloTypography.lg, weight: .bold))
                            .foregroundStyle(palette.textPrimary)
                        MiloIconView(.CHEVRON_DOWN, size: 13)
                            .foregroundStyle(palette.textMuted)
                    }
                    .padding(.horizontal, 6)
                    .frame(height: 30)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)
                .popover(isPresented: $showAppMenuPopover, arrowEdge: .bottom) {
                    VStack(spacing: 2) {
                        MiloPopoverMenuRow(title: "新聊天", subtitle: "⌘N", leading: {
                            MiloIconView(.NEW_CHAT, size: 15).foregroundStyle(palette.textSecondary)
                        }) {
                            showAppMenuPopover = false
                            store.openOrReuseBlankStandaloneSession()
                        }
                        MiloPopoverMenuRow(title: "新建研发项目…", leading: {
                            MiloIconView(.FOLDER, size: 15).foregroundStyle(palette.textSecondary)
                        }) {
                            showAppMenuPopover = false
                            onCreateProject()
                        }
                        MiloPopoverMenuRow(title: "全局搜索", subtitle: "⌘K", leading: {
                            MiloIconView(.SEARCH, size: 15).foregroundStyle(palette.textSecondary)
                        }) {
                            showAppMenuPopover = false
                            store.setSearchModalOpen(true)
                        }
                        Rectangle().fill(palette.border).frame(height: 1).padding(.vertical, 3)
                        MiloPopoverMenuRow(title: "偏好设置…", subtitle: "⌘,", leading: {
                            MiloIconView(.SETTINGS, size: 15).foregroundStyle(palette.textSecondary)
                        }) {
                            showAppMenuPopover = false
                            store.openSettings(.APPEARANCE)
                        }
                    }
                    .padding(6)
                    .frame(width: 210)
                    .miloPopoverChrome()
                }

                Spacer()

                HStack(spacing: 2) {
                    if isChatSidebarMode {
                        MiloIconButton(
                            icon: .BACK,
                            size: 13,
                            isDisabled: !store.canGoBackSession,
                            helpText: "上一个会话"
                        ) {
                            store.goBackSession()
                        }
                        MiloIconButton(
                            icon: .CHEVRON_RIGHT,
                            size: 13,
                            isDisabled: !store.canGoForwardSession,
                            helpText: "下一个会话"
                        ) {
                            store.goForwardSession()
                        }

                        MiloIconButton(
                            icon: .LIST_FILTER,
                            size: 14,
                            isActive: activityFilterOnly,
                            helpText: "活动视图：查看未读、进行中或待回复的聊天"
                        ) {
                            activityFilterOnly.toggle()
                        }
                    } else if state.activeDockId == SeedData.coreBotId {
                        MiloIconButton(
                            icon: .SEARCH,
                            size: 14,
                            isActive: showBotSearch || !state.botSearchQuery.isEmpty,
                            helpText: "搜索助手、群聊或职责"
                        ) {
                            if showBotSearch || !state.botSearchQuery.isEmpty {
                                botSearchFocused = false
                                showBotSearch = false
                                store.setBotSearchQuery("")
                            } else {
                                showBotSearch = true
                                DispatchQueue.main.async {
                                    botSearchFocused = true
                                }
                            }
                        }

                        MiloIconButton(
                            icon: .PLUS,
                            size: 15,
                            isActive: showBotCreatePopover,
                            helpText: "创建助手或群聊"
                        ) {
                            showBotCreatePopover.toggle()
                        }
                        .popover(isPresented: $showBotCreatePopover, arrowEdge: .bottom) {
                            VStack(spacing: 2) {
                                MiloPopoverMenuRow(title: "创建助手", leading: {
                                    MiloIconView(.BOT, size: 15).foregroundStyle(palette.textSecondary)
                                }) {
                                    showBotCreatePopover = false
                                    onCreateBotOrGroup(false)
                                }
                                MiloPopoverMenuRow(title: "创建群聊", leading: {
                                    MiloIconView(.USERS, size: 15).foregroundStyle(palette.textSecondary)
                                }) {
                                    showBotCreatePopover = false
                                    onCreateBotOrGroup(true)
                                }
                            }
                            .padding(6)
                            .frame(width: 184)
                            .foregroundStyle(palette.textPrimary)
                            .miloPopoverChrome()
                        }
                    }

                    MiloIconButton(icon: .PANEL_LEFT, size: 15, helpText: "收起列表栏 (⌘B)") {
                        store.toggleSidebar()
                    }
                }
            }
            .padding(.horizontal, 10)
            .frame(height: 52)

            // Primary action & pinned headers
            if state.activeDockId == SeedData.coreBotId {
                if showBotSearch || !state.botSearchQuery.isEmpty {
                    HStack(spacing: 7) {
                        MiloIconView(.SEARCH, size: 14)
                            .foregroundStyle(palette.textMuted)
                        TextField("搜索助手、群聊或职责…", text: Binding(
                            get: { state.botSearchQuery },
                            set: { store.setBotSearchQuery($0) }
                        ))
                        .textFieldStyle(.plain)
                        .focused($botSearchFocused)
                        .font(.system(size: MiloTypography.sm))
                        .onAppear {
                            if showBotSearch { botSearchFocused = true }
                        }
                        .onKeyPress(.escape) {
                            botSearchFocused = false
                            showBotSearch = false
                            store.setBotSearchQuery("")
                            return .handled
                        }
                        if !state.botSearchQuery.isEmpty {
                            Button {
                                store.setBotSearchQuery("")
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
                    .frame(height: 32)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                    .padding(.horizontal, 10)
                    .padding(.bottom, 8)
                }

                HStack(spacing: 2) {
                    botSegmentBtn("消息", badge: totalUnreadBots > 0 ? totalUnreadBots : nil, active: state.activeBotSubTab == .MESSAGES) {
                        store.selectBotSubTab(.MESSAGES)
                    }
                    botSegmentBtn("联系人", badge: nil, active: state.activeBotSubTab == .CONTACTS) {
                        store.selectBotSubTab(.CONTACTS)
                    }
                }
                .padding(3)
                .background(palette.segmentedTrack, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .padding(.horizontal, 10)
                .padding(.bottom, state.activeBotSubTab == .MESSAGES ? 8 : 6)

                if state.activeBotSubTab == .MESSAGES {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 4) {
                            ForEach([
                                (BotListFilter.ALL, "全部"),
                                (.ACTION_NEEDED, "待处理"),
                                (.GROUPS, "群聊"),
                                (.BY_HOST, "按主机")
                            ], id: \.0) { filter, label in
                                let active = state.botListFilter == filter
                                Button(label) {
                                    store.setBotListFilter(filter)
                                }
                                .buttonStyle(.miloPlain)
                                .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                                .foregroundStyle(active ? palette.textPrimary : palette.textSecondary)
                                .padding(.horizontal, 10)
                                .frame(height: 26)
                                .background(
                                    active ? palette.segmentedActive : Color.clear,
                                    in: Capsule()
                                )
                                .overlay(
                                    Capsule()
                                        .stroke(active ? palette.borderStrong : Color.clear, lineWidth: 1)
                                )
                            }
                        }
                        .padding(.horizontal, 10)
                    }
                    .padding(.bottom, 4)
                }
            } else if isChatSidebarMode {
                SidebarPrimaryActionButton(
                    title: "新聊天",
                    icon: .NEW_CHAT
                ) {
                    store.openOrReuseBlankStandaloneSession()
                }
                .padding(.horizontal, 8)
                .padding(.bottom, 4)
            }

            if activityFilterOnly && isChatSidebarMode {
                HStack(alignment: .top, spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("活动视图")
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                        Text("查看未读、进行中或待回复的聊天")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                    }
                    Spacer(minLength: 4)
                    Button {
                        activityFilterOnly = false
                    } label: {
                        MiloIconView(.CLOSE, size: MiloTypography.xs)
                            .foregroundStyle(palette.textMuted)
                            .frame(width: 24, height: 24)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                }
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                .padding(.horizontal, 10)
                .padding(.bottom, 8)
            }

            // Mode body
            ScrollViewReader { scrollProxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 2) {
                        if state.activeDockId == SeedData.coreBotId {
                            botSidebarContent(scrollProxy: scrollProxy)
                        } else if state.activeDockId == SeedData.corePanelId
                            || state.dockItems.contains(where: { $0.id == state.activeDockId && ($0.kind == .PINNED_FEATURE || $0.kind == .PINNED_PANEL_SECTION) }) {
                            panelSidebarContent
                        } else {
                            chatSidebarContent
                        }
                    }
                    .padding(.horizontal, 8)
                    .padding(.vertical, 6)
                }
                .miloSmoothScroll()
                .miloSidebarScrollViewport()
            }
        }
        .frame(width: sidebarWidth)
        .miloSidebarContextHost()
        .background(palette.bgSidebar.ignoresSafeArea(.container, edges: .top))
        .overlay(alignment: .trailing) {
            Rectangle()
                .fill(palette.border)
                .frame(width: 1)
                .ignoresSafeArea(.container, edges: .top)
        }
        .sheet(isPresented: $showCreateProjectAndMoveSheet) {
            ZStack(alignment: .topTrailing) {
                ProjectFormSheetView(
                    store: store,
                    initialProject: nil,
                    moveSessionId: moveSessionIdForNewProject
                ) {
                    showCreateProjectAndMoveSheet = false
                    moveSessionIdForNewProject = nil
                }
                ToastOverlayView(store: store).zIndex(99)
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .sheet(item: $editingProject) { proj in
            ZStack(alignment: .topTrailing) {
                ProjectFormSheetView(store: store, initialProject: proj) {
                    editingProject = nil
                }
                ToastOverlayView(store: store).zIndex(99)
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .sheet(item: $creatingSectionForProject) { proj in
            ZStack(alignment: .topTrailing) {
                ProjectSectionCreateSheet(project: proj, store: store) {
                    creatingSectionForProject = nil
                }
                ToastOverlayView(store: store).zIndex(99)
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .sheet(item: $creatingSectionForSession) { sess in
            ZStack(alignment: .topTrailing) {
                SessionSectionCreateSheet(session: sess, store: store) {
                    creatingSectionForSession = nil
                }
                ToastOverlayView(store: store).zIndex(99)
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .sheet(item: $forkingSession) { sess in
            ZStack(alignment: .topTrailing) {
                ForkSessionSheetView(store: store, session: sess, upToMessageId: sess.messages.last?.id) {
                    forkingSession = nil
                }
                ToastOverlayView(store: store).zIndex(99)
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .alert(
            deletingSession.map { "永久删除「\($0.title)」？" } ?? "永久删除聊天",
            isPresented: Binding(
                get: { deletingSession != nil },
                set: { if !$0 { deletingSession = nil } }
            ),
            presenting: deletingSession
        ) { sess in
            Button("永久删除", role: .destructive) {
                _ = store.deleteSession(sess.id)
                store.showToast("已永久删除「\(sess.title)」")
                deletingSession = nil
            }
            Button("取消", role: .cancel) {
                deletingSession = nil
            }
        } message: { _ in
            Text("删除后该会话及其消息记录将无法恢复。如果只是暂时收起，建议使用「归档」。")
        }
        .alert(
            deletingProject.map { "移除项目「\($0.name)」？" } ?? "移除项目",
            isPresented: Binding(
                get: { deletingProject != nil },
                set: { if !$0 { deletingProject = nil } }
            ),
            presenting: deletingProject
        ) { proj in
            Button("移除项目（保留内部聊天）", role: .destructive) {
                _ = store.deleteProject(proj.id, deleteInnerSessions: false)
                store.showToast("已移除项目「\(proj.name)」，聊天已保留")
                deletingProject = nil
            }
            Button("连同内部聊天一并删除", role: .destructive) {
                _ = store.deleteProject(proj.id, deleteInnerSessions: true)
                store.showToast("已移除项目「\(proj.name)」及内部聊天")
                deletingProject = nil
            }
            Button("取消", role: .cancel) {
                deletingProject = nil
            }
        } message: { _ in
            Text("可以仅移除项目文件夹并将内部聊天安全移至「聊天」列表，或连同项目内聊天一并删除。")
        }
        .sheet(item: $renamingBotConv) { conv in
            BotSidebarRenameSheet(
                title: "重命名对话",
                fieldLabel: "对话名称",
                initialText: store.conversationDisplayName(conv),
                placeholder: "输入对话名称"
            ) { newName in
                if store.renameBotConversation(conv.id, newTitle: newName) {
                    store.showToast("已重命名为「\(newName)」")
                }
                renamingBotConv = nil
            } onClose: {
                renamingBotConv = nil
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .sheet(item: $renamingBotContact) { bot in
            BotSidebarRenameSheet(
                title: "修改助手名称",
                fieldLabel: "助手名称",
                initialText: bot.name,
                placeholder: "输入助手名称"
            ) { newName in
                if store.renameBot(bot.id, newName: newName) {
                    store.showToast("已改名为「\(newName)」")
                }
                renamingBotContact = nil
            } onClose: {
                renamingBotContact = nil
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .sheet(item: $creatingSideChatTarget) { target in
            BotSidebarRenameSheet(
                title: "开启独立旁聊",
                fieldLabel: "旁聊标题",
                initialText: target.defaultTitle,
                placeholder: "输入旁聊主题"
            ) { cleanTitle in
                if let cid = target.conversationId {
                    store.createBotSideChat(cid, title: cleanTitle)
                    store.openBotConversation(cid)
                    store.showToast("已开启旁聊「\(cleanTitle)」")
                } else if let bid = target.botId {
                    store.createBotSideChatForBot(bid, title: cleanTitle)
                    store.showToast("已开启旁聊「\(cleanTitle)」")
                }
                creatingSideChatTarget = nil
            } onClose: {
                creatingSideChatTarget = nil
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .alert(
            deletingBotConv.map { $0.kind == .GROUP ? "解散并删除「\(store.conversationDisplayName($0))」？" : "删除「\(store.conversationDisplayName($0))」？" } ?? "删除对话",
            isPresented: Binding(
                get: { deletingBotConv != nil },
                set: { if !$0 { deletingBotConv = nil } }
            ),
            presenting: deletingBotConv
        ) { conv in
            Button("删除", role: .destructive) {
                let name = store.conversationDisplayName(conv)
                _ = store.deleteBotConversation(conv.id)
                store.showToast("已删除「\(name)」")
                deletingBotConv = nil
            }
            Button("取消", role: .cancel) {
                deletingBotConv = nil
            }
        } message: { conv in
            Text("确定删除「\(store.conversationDisplayName(conv))」吗？消息记录将被移除。")
        }
        .alert(
            deletingBotContact.map { "删除助手「\($0.name)」？" } ?? "删除助手",
            isPresented: Binding(
                get: { deletingBotContact != nil },
                set: { if !$0 { deletingBotContact = nil } }
            ),
            presenting: deletingBotContact
        ) { bot in
            Button("删除助手", role: .destructive) {
                _ = store.deleteBot(bot.id)
                store.showToast("已删除「\(bot.name)」")
                deletingBotContact = nil
            }
            Button("取消", role: .cancel) {
                deletingBotContact = nil
            }
        } message: { bot in
            Text("确定删除「\(bot.name)」及其单聊对话吗？群聊中的该成员也会被移除。")
        }
    }

    // MARK: - Chat Sidebar (Project Sections at top, then Standalone Threads)

    private var visibleProjectSections: [(name: String, projects: [ProjectItem])] {
        store.projectSectionNames().compactMap { sec in
            let matching = state.projects.filter { store.effectiveProjectSection($0) == sec }
            let sorted = matching.filter(\.isPinned) + matching.filter { !$0.isPinned }
            if sorted.isEmpty && sec != AppStore.defaultProjectSectionName {
                return nil
            }
            return (sec, sorted)
        }
    }

    private var visibleSessionSections: [(name: String, sessions: [ChatSession])] {
        store.sessionSectionNames().compactMap { sec in
            let matching = standaloneSessions.filter { store.effectiveSessionSection($0) == sec }
            if matching.isEmpty { return nil }
            return (sec, matching)
        }
    }

    @ViewBuilder
    private var chatSidebarContent: some View {
        // 1. Collapsible Project Sections ("项目 ⌄" + any custom sections from "分区 >")
        ForEach(Array(visibleProjectSections.enumerated()), id: \.element.name) { index, sectionGroup in
            let secKey = "projsec::\(sectionGroup.name)"
            let isCollapsed = collapsedSections.contains(secKey)
            SidebarCollapsibleSectionHeader(
                title: sectionGroup.name,
                isCollapsed: isCollapsed,
                showAddButton: index == 0,
                onToggleCollapse: {
                    if isCollapsed {
                        collapsedSections.remove(secKey)
                    } else {
                        collapsedSections.insert(secKey)
                    }
                },
                onAdd: onCreateProject
            )

            if !isCollapsed {
                ForEach(sectionGroup.projects) { proj in
                    projectBlock(proj)
                }
            }
        }

        // 2. Collapsible Standalone Chat Sections ("聊天 ⌄" + any custom sections from "分区 >")
        ForEach(visibleSessionSections, id: \.name) { chatGroup in
            let secKey = "chatsec::\(chatGroup.name)"
            let isCollapsed = collapsedSections.contains(secKey)
            SidebarCollapsibleSectionHeader(
                title: chatGroup.name,
                isCollapsed: isCollapsed,
                showAddButton: false,
                onToggleCollapse: {
                    if isCollapsed {
                        collapsedSections.remove(secKey)
                    } else {
                        collapsedSections.insert(secKey)
                    }
                },
                onAdd: {}
            )
            .padding(.top, 4)

            if !isCollapsed {
                ForEach(chatGroup.sessions) { sess in
                    threadRow(sess, indentedUnderProject: false)
                }
            }
        }

        let archivedList = store.archivedSessions().filter { matchesActivityFilter($0) }
        if !archivedList.isEmpty {
            Button {
                archivedOpen.toggle()
            } label: {
                HStack(spacing: 5) {
                    Text("已归档 (\(archivedList.count))")
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.textMuted)
                    MiloIconView(archivedOpen ? .CHEVRON_DOWN : .CHEVRON_RIGHT, size: 13)
                        .foregroundStyle(palette.textMuted)
                    Spacer()
                }
                .padding(.horizontal, 10)
                .padding(.top, 12)
                .padding(.bottom, 4)
            }
            .buttonStyle(.miloRow)

            if archivedOpen {
                ForEach(archivedList) { sess in
                    threadRow(sess, indentedUnderProject: false)
                }
            }
        }
    }

    @ViewBuilder
    private func projectBlock(_ proj: ProjectItem) -> some View {
        let expanded = expandedProjects[proj.id] ?? true
        let projSessions = sortPinnedFirst(state.sessions.filter {
            $0.projectId == proj.id && !$0.isArchived && $0.parentSessionId == nil && matchesActivityFilter($0)
        })
        let projAct = store.projectActivityState(proj.id)
        let showAll = showAllProjectThreads.contains(proj.id)
        let visibleSessions = showAll ? projSessions : Array(projSessions.prefix(5))

        SidebarProjectHeaderRow(
            project: proj,
            expanded: expanded,
            activity: projAct,
            onToggleExpand: { expandedProjects[proj.id] = !expanded },
            onCreateThread: {
                expandedProjects[proj.id] = true
                _ = store.openOrReuseBlankProjectSession(proj.id)
            },
            menuEntries: {
                MiloProjectMenuBuilder.entries(
                    for: proj,
                    store: store,
                    onEditProject: { editingProject = proj },
                    onCreateSection: { creatingSectionForProject = proj },
                    onRemoveProject: { deletingProject = proj }
                )
            }
        )

        if expanded {
            if projSessions.isEmpty {
                Text("暂无聊天")
                    .font(.system(size: MiloTypography.base))
                    .foregroundStyle(palette.textMuted)
                    .padding(.leading, 34)
                    .frame(height: 30, alignment: .leading)
            } else {
                VStack(alignment: .leading, spacing: 1) {
                    ForEach(visibleSessions) { sess in
                        threadRow(sess, indentedUnderProject: true)
                    }
                    if projSessions.count > 5 {
                        Button {
                            if showAll {
                                showAllProjectThreads.remove(proj.id)
                            } else {
                                showAllProjectThreads.insert(proj.id)
                            }
                        } label: {
                            Text(showAll ? "收起显示" : "展开显示")
                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                .foregroundStyle(palette.textMuted)
                                .padding(.leading, 34)
                                .frame(maxWidth: .infinity, minHeight: 30, alignment: .leading)
                        }
                        .buttonStyle(.miloRow)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func threadRow(_ sess: ChatSession, indentedUnderProject: Bool) -> some View {
        let isActive = state.activeDockId == SeedData.coreChatId && state.chatSubPage == .CHAT && state.activeSessionId == sess.id
        let act = store.sessionActivityState(sess)
        let projectSubtitle = sess.projectId.flatMap { pid in state.projects.first { $0.id == pid }?.name }
        let hoverSubtitle = projectSubtitle ?? "\(sess.providerName) · \(sess.modelName)"
        let hostOs = store.hostByIdExact(store.currentHostId())?.osKind
        let hasActiveSchedule = store.scheduledTasksForSession(sess.id).contains(where: \.isEnabled)

        SidebarThreadRow(
            session: sess,
            hoverSubtitle: hoverSubtitle,
            hostOs: hostOs,
            hasActiveSchedule: hasActiveSchedule,
            isActive: isActive,
            activity: act,
            indentedUnderProject: indentedUnderProject,
            isRenaming: renamingSessionId == sess.id,
            renameDraft: $renameDraft,
            onSelect: { store.selectSession(sess.id, allowArchived: sess.isArchived) },
            onCommitRename: {
                store.renameSession(sess.id, newTitle: renameDraft)
                renamingSessionId = nil
            },
            onCancelRename: {
                renamingSessionId = nil
            },
            menuEntries: {
                MiloSessionMenuBuilder.entries(
                    for: sess,
                    store: store,
                    onStartRename: {
                        renameDraft = sess.title
                        renamingSessionId = sess.id
                    },
                    onCreateProjectAndMove: {
                        moveSessionIdForNewProject = sess.id
                        showCreateProjectAndMoveSheet = true
                    },
                    onCreateSessionSection: {
                        creatingSectionForSession = sess
                    },
                    onOpenAdvancedForkSheet: {
                        forkingSession = sess
                    },
                    onDeleteForever: {
                        if sess.isLocked {
                            store.showToast("该会话已锁定，请先解锁后再删除")
                        } else {
                            deletingSession = sess
                        }
                    }
                )
            }
        )
    }

    // MARK: - Bot Sidebar

    @ViewBuilder
    private func botSidebarContent(scrollProxy: ScrollViewProxy) -> some View {
        if state.activeBotSubTab == .MESSAGES {
            let conversations = store.sortedBotConversations()
            if conversations.isEmpty {
                VStack(spacing: 8) {
                    Text(state.botSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "当前筛选下暂无会话" : "未找到匹配的助手或消息")
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textMuted)
                    if state.botListFilter != .ALL || !state.botSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Button("重置筛选") {
                            store.setBotListFilter(.ALL)
                            store.setBotSearchQuery("")
                            showBotSearch = false
                        }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                        .foregroundStyle(palette.accent)
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 24)
            } else if state.botListFilter == .BY_HOST {
                let groups = groupedConversationsByHost(conversations)
                ForEach(groups, id: \.hostId) { group in
                    if let host = store.hostByIdExact(group.hostId) ?? store.hostById(group.hostId) {
                        HStack(spacing: 6) {
                            HostOsIconView(os: host.osKind, size: 13)
                                .foregroundStyle(palette.textMuted)
                            Text("\(host.name) · \(host.statusLabel)")
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.textMuted)
                            Spacer()
                        }
                        .padding(.horizontal, 10)
                        .padding(.top, 8)
                        .padding(.bottom, 3)
                    }
                    ForEach(group.items) { conv in
                        botConversationRow(conv)
                    }
                }
            } else {
                ForEach(conversations) { conv in
                    botConversationRow(conv)
                }
            }
        } else {
            let hasSearchQuery = !state.botSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            let contacts = store.filteredBotContacts()
            let grouped = groupedContacts(contacts, suppressStarred: hasSearchQuery)

            HStack(spacing: 6) {
                Button {
                    onCreateBotOrGroup(false)
                } label: {
                    HStack(spacing: 5) {
                        MiloIconView(.PLUS, size: 13)
                            .foregroundStyle(palette.accent)
                        Text("新建助手")
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.textPrimary)
                    }
                    .frame(maxWidth: .infinity)
                    .frame(height: 30)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(palette.border, lineWidth: 1))
                }
                .buttonStyle(.miloPlain)

                Button {
                    onCreateBotOrGroup(true)
                } label: {
                    HStack(spacing: 5) {
                        MiloIconView(.USERS, size: 13)
                            .foregroundStyle(palette.accent)
                        Text("发起群聊")
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.textPrimary)
                    }
                    .frame(maxWidth: .infinity)
                    .frame(height: 30)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(palette.border, lineWidth: 1))
                }
                .buttonStyle(.miloPlain)
            }
            .padding(.horizontal, 6)
            .padding(.top, 4)
            .padding(.bottom, 6)

            if !hasSearchQuery && grouped.count > 1 {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 4) {
                        ForEach(grouped.map(\.0), id: \.self) { key in
                            let label = key == "★ 星标" ? "★" : key
                            Button(label) {
                                withAnimation(.easeOut(duration: 0.16)) {
                                    scrollProxy.scrollTo("contactsec_\(key)", anchor: .top)
                                }
                            }
                            .buttonStyle(.miloPlain)
                            .font(.system(size: MiloTypography.xs, weight: .semibold))
                            .foregroundStyle(palette.textSecondary)
                            .padding(.horizontal, 6)
                            .frame(height: 22)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                        }
                    }
                    .padding(.horizontal, 6)
                }
                .padding(.bottom, 4)
            }

            if contacts.isEmpty {
                VStack(spacing: 8) {
                    Text(state.botSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "暂无助手联系人" : "未找到匹配的助手")
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textMuted)
                    if !state.botSearchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        MiloPillButton(title: "清空搜索", icon: .CLOSE) {
                            store.setBotSearchQuery("")
                            showBotSearch = false
                        }
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 24)
            } else {
                ForEach(grouped, id: \.0) { letter, bots in
                    sectionTitle(letter)
                        .id("contactsec_\(letter)")
                    ForEach(bots) { bot in
                        let isViewing = state.viewingBotProfileId == bot.id && state.botViewMode == .PROFILE
                        let hostName = (store.hostByIdExact(bot.hostId) ?? store.hostById(bot.hostId))?.name ?? "本机"
                        SidebarBotContactRow(
                            bot: bot,
                            hostName: hostName,
                            isViewing: isViewing,
                            onSelect: { store.openBotProfile(bot.id, pushHistory: false) },
                            onQuickChat: { store.openBotChat(bot.id) },
                            menuEntries: { botContactMenuEntries(for: bot) }
                        )
                    }
                }
                Text("共 \(contacts.count) 位助手")
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
                    .frame(maxWidth: .infinity, alignment: .center)
                    .padding(.vertical, 12)
            }
        }
    }

    @ViewBuilder
    private func botConversationRow(_ conv: BotConversation) -> some View {
        let bot = store.botById(conv.botId)
        let members = conv.memberBotIds.compactMap { store.botById($0) }
        let isActive = state.activeBotConversationId == conv.id && state.botViewMode == .CHAT
        let previewInfo = botConversationPreview(conv: conv)
        let roleBadge: String? = if conv.kind == .GROUP {
            "\(members.count)人"
        } else if bot?.roleKind == .DISPATCHER {
            "总控"
        } else {
            nil
        }
        let remoteHost: String? = (state.showOtherDevices && conv.hostId != store.currentHostId())
            ? store.hostById(conv.hostId)?.name
            : nil

        SidebarBotConversationRow(
            conv: conv,
            bot: bot,
            members: members,
            displayName: store.conversationDisplayName(conv),
            roleBadge: roleBadge,
            remoteHostName: remoteHost,
            statusPrefix: previewInfo.prefix,
            statusPrefixColor: previewInfo.color,
            previewText: previewInfo.body,
            isActive: isActive,
            action: { store.openBotConversation(conv.id) },
            menuEntries: { botConversationMenuEntries(for: conv) }
        )
    }

    private func botConversationPreview(conv: BotConversation) -> (prefix: String?, color: Color, body: String) {
        let draft = store.currentBotDraft(conv).trimmingCharacters(in: .whitespacesAndNewlines)
        if !draft.isEmpty {
            if conv.kind != .GROUP, let sid = conv.activeSideChatId,
               let sc = conv.sideChats.first(where: { $0.id == sid }) {
                return ("[旁聊·\(sc.title) 草稿] ", palette.danger, draft)
            }
            return ("[草稿] ", palette.danger, draft)
        }
        let raw = store.botPreviewText(conv)
        let msgs = store.activeBotMessages(conv).filter { !$0.isContextResetMarker }
        let body: String = {
            if conv.kind == .GROUP,
               let last = msgs.last,
               !last.isFromUser,
               let sid = last.speakerBotId, let speaker = store.botById(sid),
               !raw.hasPrefix(speaker.name) {
                return "\(speaker.name): \(raw)"
            }
            return raw
        }()
        switch conv.runState {
        case .APPROVAL_PAUSED:
            return ("待批准 · ", palette.warning, body)
        case .TAKEOVER_REQUIRED:
            return ("需接管 · ", palette.danger, body)
        case .QUESTION_PENDING:
            return ("待确认 · ", palette.accent, body)
        case .RUNNING:
            let live = conv.liveStatusText?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let label = live.isEmpty ? "正在输入…" : live
            let emojiPrefix = (conv.liveEmoji?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : "\($0) " } ?? ""
            let fullLabel = "\(emojiPrefix)\(label)"
            if body == label || body == "正在输入…" {
                return (nil, palette.accent, fullLabel)
            }
            return ("\(fullLabel) · ", palette.accent, body)
        case .SCHEDULED_WATCH, .IDLE:
            if !conv.queuedPrompts.isEmpty {
                return ("队列 \(conv.queuedPrompts.count) · ", palette.textPrimary, body)
            }
            return (nil, palette.textSecondary, body)
        }
    }

    private func groupedConversationsByHost(_ list: [BotConversation]) -> [(hostId: String, items: [BotConversation])] {
        var order: [String] = []
        var map: [String: [BotConversation]] = [:]
        for conv in list {
            if map[conv.hostId] == nil {
                order.append(conv.hostId)
                map[conv.hostId] = []
            }
            map[conv.hostId]?.append(conv)
        }
        return order.map { (hostId: $0, items: map[$0] ?? []) }
    }

    private func groupedContacts(_ bots: [BotContact], suppressStarred: Bool = false) -> [(String, [BotContact])] {
        var sections: [(String, [BotContact])] = []
        if !suppressStarred {
            let starred = bots.filter(\.isStarred)
            if !starred.isEmpty {
                sections.append(("★ 星标", starred))
            }
        }
        var dict: [String: [BotContact]] = [:]
        for bot in bots {
            let bucket = PinyinIndexer.initialBucket(bot.name)
            dict[bucket, default: []].append(bot)
        }
        for letter in PinyinIndexer.indexLetters {
            if let list = dict[letter], !list.isEmpty {
                sections.append((letter, list))
            }
        }
        return sections
    }

    private func botConversationMenuEntries(for conv: BotConversation) -> [MiloContextMenuEntry] {
        var items: [MiloContextMenuEntry] = [
            .item(
                id: "unread",
                title: conv.unreadCount > 0 ? "标为已读" : "标为未读",
                icon: .CHAT
            ) {
                let isUnread = store.toggleBotConversationUnread(conv.id)
                store.showToast(isUnread ? "已标为未读" : "已标为已读")
            },
            .item(
                id: "pin",
                title: conv.isPinned ? "取消置顶" : "置顶对话",
                icon: conv.isPinned ? .UNPIN : .PIN
            ) {
                let pinned = store.toggleBotConversationPinned(conv.id)
                store.showToast(pinned ? "已置顶对话" : "已取消置顶")
            },
            .item(
                id: "mute",
                title: conv.isMuted ? "恢复消息提醒" : "消息免打扰",
                icon: .BELL_OFF
            ) {
                let muted = store.toggleBotConversationMuted(conv.id)
                store.showToast(muted ? "已开启消息免打扰" : "已恢复消息提醒")
            },
            .divider(id: "div_1")
        ]

        if conv.kind == .GROUP {
            items.append(
                .item(id: "rename", title: "重命名群聊", icon: .EDIT) {
                    renamingBotConv = conv
                }
            )
            items.append(
                .item(id: "profile", title: "群聊资料与成员", icon: .USERS) {
                    store.openBotGroupProfile(conv.id)
                }
            )
        } else {
            items.append(
                .item(id: "sidechat", title: "开启独立旁聊", icon: .PLUS) {
                    creatingSideChatTarget = SideChatCreateTarget(
                        conversationId: conv.id,
                        botId: nil,
                        defaultTitle: "旁聊 #\(conv.sideChats.count + 1)"
                    )
                }
            )
            items.append(
                .item(id: "rename", title: "重命名对话", icon: .EDIT) {
                    renamingBotConv = conv
                }
            )
            items.append(
                .item(id: "profile", title: "查看助手资料", icon: .USERS) {
                    store.openBotProfile(conv.botId, pushHistory: false)
                }
            )
        }

        items.append(.divider(id: "div_2"))
        items.append(
            .item(id: "delete", title: conv.kind == .GROUP ? "解散并删除群聊" : "删除对话", icon: .TRASH, isDestructive: true) {
                deletingBotConv = conv
            }
        )
        return items
    }

    private func botContactMenuEntries(for bot: BotContact) -> [MiloContextMenuEntry] {
        var items: [MiloContextMenuEntry] = [
            .item(id: "chat", title: "发消息", icon: .CHAT) {
                store.openBotChat(bot.id)
            },
            .item(id: "sidechat", title: "新建独立旁聊", icon: .PLUS) {
                let count = store.conversationsForBot(bot.id).first(where: { $0.kind != .GROUP })?.sideChats.count ?? 0
                creatingSideChatTarget = SideChatCreateTarget(
                    conversationId: nil,
                    botId: bot.id,
                    defaultTitle: "旁聊 #\(count + 1)"
                )
            },
            .item(id: "profile", title: "查看资料与记忆", icon: .USERS) {
                store.openBotProfile(bot.id, pushHistory: false)
            },
            .item(
                id: "star",
                title: bot.isStarred ? "取消星标" : "设为星标",
                icon: bot.isStarred ? .UNPIN : .PIN
            ) {
                let starred = store.toggleBotStarred(bot.id)
                store.showToast(starred ? "已设为星标助手" : "已取消星标")
            },
            .item(id: "rename", title: "修改名称", icon: .EDIT) {
                renamingBotContact = bot
            }
        ]
        if store.canDeleteBot(bot.id) {
            items.append(.divider(id: "div_del"))
            items.append(
                .item(id: "delete", title: "删除助手", icon: .TRASH, isDestructive: true) {
                    deletingBotContact = bot
                }
            )
        }
        return items
    }

    // MARK: - Panel Sidebar

    @ViewBuilder
    private var panelSidebarContent: some View {
        let currentSection = PanelSection(rawSection: state.activePanelSection)
        let isInPanel = state.activeDockId == SeedData.corePanelId
            || state.activeDockId == "dock_feat_miniprograms"
            || state.dockItems.contains(where: { $0.id == state.activeDockId && $0.kind == .PINNED_PANEL_SECTION })
        let enabledPlugins = state.plugins.filter(\.isEnabled).count

        sectionTitle("能力面板")
        ForEach(PanelSection.allCases, id: \.rawValue) { sec in
            let active = isInPanel && currentSection == sec
            let pinned = store.isPanelSectionPinned(sec)
            let badge: String? = switch sec {
            case .overview: nil
            case .quota: "\(state.quota.remainingPercent)%"
            case .workspaces: "\(state.dockItems.count)/\(SeedData.maxDockItems)"
            case .miniPrograms: "\(state.miniPrograms.count)"
            case .plugins: "\(enabledPlugins)/\(state.plugins.count)"
            }
            SidebarPanelNavRow(
                section: sec,
                badge: badge,
                isActive: active,
                isPinned: pinned,
                onSelect: {
                    store.openPanelSection(sec)
                },
                onTogglePin: {
                    if pinned {
                        if store.unpinPanelSection(sec) {
                            store.showToast("已从左侧导航栏取消固定「\(sec.sidebarTitle)」")
                        }
                    } else if store.pinPanelSectionToDock(sec) {
                        store.showToast("已固定「\(sec.sidebarTitle)」到左侧导航栏")
                    } else {
                        store.showToast("导航栏已满 \(SeedData.maxDockItems) 项，请先右键取消固定一项")
                    }
                }
            )
        }

        let pinnedFeatures = state.dockItems.filter { $0.kind == .PINNED_FEATURE }
        if !pinnedFeatures.isEmpty {
            sectionTitle("已固定工作台")
            ForEach(pinnedFeatures) { item in
                let active = state.activeDockId == item.id
                SidebarPinnedStudioRow(
                    item: item,
                    isActive: active,
                    onSelect: { store.selectDockItem(item.id) },
                    onUnpin: {
                        if store.unpinDockItem(item.id) {
                            store.showToast("已从导航栏移出「\(item.title)」")
                        }
                    }
                )
            }
        }
    }

    // MARK: - Helpers

    @ViewBuilder
    private func sectionTitle(_ title: String) -> some View {
        Text(title)
            .font(.system(size: MiloTypography.sm, weight: .semibold))
            .foregroundStyle(palette.textMuted)
            .padding(.horizontal, 10)
            .padding(.top, 10)
            .padding(.bottom, 4)
    }

    @ViewBuilder
    private func botSegmentBtn(_ title: String, badge: Int?, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Text(title)
                    .font(.system(size: MiloTypography.sm, weight: active ? .semibold : .medium))
                    .foregroundStyle(active ? palette.textPrimary : palette.textMuted)
                if let badge {
                    Text(badge > 99 ? "99+" : "\(badge)")
                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 6)
                        .frame(height: 18)
                        .background(palette.danger, in: Capsule())
                }
            }
            .frame(maxWidth: .infinity)
            .frame(height: 30)
            .background(active ? palette.segmentedActive : Color.clear, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
        .buttonStyle(.miloPlain)
    }
}

// MARK: - New Section Sheet

private struct ProjectSectionCreateSheet: View {
    @Environment(\.miloPalette) private var palette
    let project: ProjectItem
    let store: AppStore
    let onClose: () -> Void

    @State private var sectionName = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("新建项目分区")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14, action: onClose)
            }

            Text("将「\(project.name)」归入新的侧边栏分区：")
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textSecondary)

            TextField("例如：核心研发、客户端、实验探索", text: $sectionName)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                .onSubmit {
                    submit()
                }

            HStack {
                Spacer()
                Button("取消", action: onClose)
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.base))
                    .padding(.horizontal, 14)
                    .frame(height: 34)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))

                Button("创建并移入") {
                    submit()
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 15)
                .frame(height: 34)
                .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                .disabled(sectionName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding(20)
        .frame(width: 380)
        .background(palette.bgSurface)
    }

    private func submit() {
        guard let created = store.createProjectSection(sectionName, assignProjectId: project.id) else { return }
        store.showToast("已移入新分区「\(created)」")
        onClose()
    }
}

struct SessionSectionCreateSheet: View {
    @Environment(\.miloPalette) private var palette
    let session: ChatSession
    let store: AppStore
    let onClose: () -> Void

    @State private var sectionName = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("新建聊天分区")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14, action: onClose)
            }

            Text("将「\(session.title)」归入新的侧边栏聊天分区：")
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textSecondary)

            TextField("例如：待办跟进、深度调研、灵感速记", text: $sectionName)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                .onSubmit {
                    submit()
                }

            HStack {
                Spacer()
                Button("取消", action: onClose)
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.base))
                    .padding(.horizontal, 14)
                    .frame(height: 34)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))

                Button("创建并移入") {
                    submit()
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 15)
                .frame(height: 34)
                .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                .disabled(sectionName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding(20)
        .frame(width: 380)
        .background(palette.bgSurface)
        .onKeyPress(.escape) {
            onClose()
            return .handled
        }
    }

    private func submit() {
        guard let created = store.createSessionSection(sectionName, assignSessionId: session.id) else { return }
        store.showToast("已归入新分区「\(created)」")
        onClose()
    }
}

// MARK: - Isolated Row Components (Local hover state -> zero full-sidebar re-renders)

private struct SidebarCollapsibleSectionHeader: View {
    @Environment(\.miloPalette) private var palette
    let title: String
    let isCollapsed: Bool
    let showAddButton: Bool
    let onToggleCollapse: () -> Void
    let onAdd: () -> Void

    @State private var isHovered = false

    var body: some View {
        HStack(spacing: 4) {
            Button(action: onToggleCollapse) {
                HStack(spacing: 4) {
                    Text(title)
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(isHovered ? palette.textSecondary : palette.textMuted)
                    MiloIconView(isCollapsed ? .CHEVRON_RIGHT : .CHEVRON_DOWN, size: 12)
                        .foregroundStyle(palette.textMuted)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.miloPlain)

            Spacer()

            if showAddButton {
                Button(action: onAdd) {
                    MiloIconView(.PLUS, size: MiloTypography.sm)
                        .foregroundStyle(palette.textSecondary)
                        .frame(width: 24, height: 24)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)
                .help("新建项目")
            }
        }
        .padding(.horizontal, 10)
        .padding(.top, 6)
        .padding(.bottom, 2)
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if isHovered != hovering { isHovered = hovering }
        }
    }
}

private struct SidebarPrimaryActionButton: View {
    @Environment(\.miloPalette) private var palette
    let title: String
    let icon: MiloIcon
    let action: () -> Void

    @State private var isHovered = false

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                MiloIconView(icon, size: 16)
                    .foregroundStyle(palette.textSecondary)
                    .frame(width: 16, height: 16)
                Text(title)
                    .font(.system(size: MiloTypography.base, weight: .medium))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
            }
            .padding(.horizontal, 10)
            .frame(height: 36)
            .background(isHovered ? palette.bgHover : Color.clear, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
        }
        .buttonStyle(.miloRow)
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if isHovered != hovering { isHovered = hovering }
        }
    }
}

private struct SidebarProjectHeaderRow: View {
    @Environment(\.miloPalette) private var palette
    let project: ProjectItem
    let expanded: Bool
    let activity: ActivityIndicatorState
    let onToggleExpand: () -> Void
    let onCreateThread: () -> Void
    let menuEntries: () -> [MiloContextMenuEntry]

    @State private var isHovered = false

    var body: some View {
        HStack(spacing: 6) {
            Button(action: onToggleExpand) {
                HStack(spacing: 8) {
                    MiloIconView(.FOLDER, size: 15)
                        .foregroundStyle(expanded ? palette.textSecondary : palette.textMuted)
                        .frame(width: 16, height: 16)

                    Text(project.name)
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)

                    if !expanded {
                        MiloIconView(.CHEVRON_RIGHT, size: 12)
                            .foregroundStyle(palette.textMuted)
                    } else if project.isPinned && !isHovered {
                        MiloIconView(.PIN, size: 12)
                            .foregroundStyle(palette.textMuted)
                    }

                    Spacer(minLength: 4)
                }
                .frame(maxWidth: .infinity, minHeight: 33)
            }
            .buttonStyle(.miloRow)

            if activity != .NONE && !isHovered {
                ActivityDotView(activity: activity, size: 7)
            }

            if isHovered {
                HStack(spacing: 2) {
                    Button(action: onCreateThread) {
                        MiloIconView(.PLUS, size: MiloTypography.xs)
                            .foregroundStyle(palette.textSecondary)
                            .frame(width: 24, height: 24)
                    }
                    .buttonStyle(.miloPlain)
                    .help("在「\(project.name)」新建聊天")

                    MiloMoreContextButton(size: 24, entries: menuEntries)
                }
            }
        }
        .padding(.leading, 10)
        .padding(.trailing, 6)
        .frame(height: 35)
        .background(
            isHovered ? palette.bgHover : Color.clear,
            in: RoundedRectangle(cornerRadius: 9, style: .continuous)
        )
        .contentShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if isHovered != hovering { isHovered = hovering }
        }
        .onDrag {
            NSItemProvider(object: "project:\(project.id)" as NSString)
        }
        .miloContextMenu(tag: "folder:\(project.id)", palette: palette, entries: menuEntries)
    }
}

private struct SidebarThreadRow: View {
    @Environment(\.miloPalette) private var palette
    let session: ChatSession
    let hoverSubtitle: String
    let hostOs: HostOsKind?
    let hasActiveSchedule: Bool
    let isActive: Bool
    let activity: ActivityIndicatorState
    let indentedUnderProject: Bool
    let isRenaming: Bool
    @Binding var renameDraft: String
    let onSelect: () -> Void
    let onCommitRename: () -> Void
    let onCancelRename: () -> Void
    let menuEntries: () -> [MiloContextMenuEntry]

    @State private var isHovered = false
    @FocusState private var renameFocused: Bool

    var body: some View {
        HStack(spacing: 6) {
            if isRenaming {
                TextField("会话名称", text: $renameDraft)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 6, style: .continuous)
                            .stroke(palette.accent, lineWidth: 1.2)
                    )
                    .focused($renameFocused)
                    .onAppear {
                        renameFocused = true
                    }
                    .onChange(of: renameFocused) { _, focused in
                        if !focused && isRenaming {
                            onCommitRename()
                        }
                    }
                    .onSubmit(onCommitRename)
                    .onKeyPress(.escape) {
                        onCancelRename()
                        return .handled
                    }
            } else {
                Button(action: onSelect) {
                    HStack(spacing: 6) {
                        Text(session.title)
                            .font(.system(size: MiloTypography.base, weight: isActive ? .semibold : .regular))
                            .foregroundStyle(isActive ? palette.textPrimary : palette.textSecondary)
                            .lineLimit(1)
                        Spacer(minLength: 4)
                        if session.isLocked && !isHovered {
                            MiloIconView(.LOCK, size: 12)
                                .foregroundStyle(palette.textMuted)
                        }
                        if hasActiveSchedule && !isHovered {
                            MiloIconView(.CLOCK, size: 12)
                                .foregroundStyle(palette.textMuted)
                        }
                        if session.isPinned && !isHovered {
                            MiloIconView(.PIN, size: 12)
                                .foregroundStyle(palette.textMuted)
                        }
                        if activity != .NONE && !isHovered {
                            ActivityDotView(activity: activity, size: 7)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 33)
                }
                .buttonStyle(.miloRow)
            }

            if !isRenaming && isHovered {
                MiloMoreContextButton(size: 24, entries: menuEntries)
            }
        }
        .padding(.leading, indentedUnderProject ? 34 : 10)
        .padding(.trailing, 6)
        .frame(height: 35)
        .background(
            isActive ? palette.bgActive : (isHovered ? palette.bgHover : Color.clear),
            in: RoundedRectangle(cornerRadius: 9, style: .continuous)
        )
        .contentShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if isHovered != hovering { isHovered = hovering }
        }
        .miloSessionHoverCard(
            rowId: session.id,
            title: session.title,
            subtitle: hoverSubtitle,
            updatedAt: session.updatedAt.hasPrefix("今天 ")
                ? String(session.updatedAt.dropFirst(3))
                : session.updatedAt,
            hostOs: hostOs,
            isHovered: isHovered && !isRenaming
        )
        .miloContextMenu(tag: "session:\(session.id)", palette: palette, entries: menuEntries)
    }
}

private struct SidebarBotConversationRow: View {
    @Environment(\.miloPalette) private var palette
    let conv: BotConversation
    let bot: BotContact?
    let members: [BotContact]
    let displayName: String
    let roleBadge: String?
    let remoteHostName: String?
    let statusPrefix: String?
    let statusPrefixColor: Color
    let previewText: String
    let isActive: Bool
    let action: () -> Void
    let menuEntries: () -> [MiloContextMenuEntry]

    @State private var isHovered = false

    private var needsAttention: Bool {
        conv.runState == .APPROVAL_PAUSED || conv.runState == .QUESTION_PENDING || conv.runState == .TAKEOVER_REQUIRED
    }

    var body: some View {
        HStack(spacing: 10) {
            Button(action: action) {
                HStack(spacing: 10) {
                    ZStack(alignment: .topTrailing) {
                        Group {
                            if conv.kind == .GROUP {
                                GroupMosaicAvatarView(
                                    members: members,
                                    size: 38,
                                    isAnimated: isActive || isHovered || conv.runState == .RUNNING,
                                    isRunning: conv.runState == .RUNNING
                                )
                            } else if let bot {
                                let isConvActive = conv.runState == .RUNNING || needsAttention
                                let rowMood: BotAvatarMood = isConvActive
                                    ? BotAvatarMotionEngine.resolveMood(
                                        isRunning: conv.runState == .RUNNING,
                                        isWaiting: needsAttention,
                                        liveStatusText: conv.liveStatusText,
                                        activityLabel: nil,
                                        hasThinking: false,
                                        hasStreamingText: false,
                                        hasProcessSteps: false
                                    )
                                    : ((isActive || isHovered) ? .aliveIdle : .idle)
                                BotAvatarView(
                                    style: bot.avatarStyle,
                                    color: bot.avatarColor,
                                    size: 38,
                                    mood: rowMood,
                                    liveAction: isConvActive ? conv.liveAction : nil,
                                    liveEye: isConvActive ? conv.liveEye : nil,
                                    phaseSeed: bot.id
                                )
                            } else {
                                Color.clear.frame(width: 38, height: 38)
                            }
                        }

                        if conv.unreadCount > 0 {
                            if conv.isMuted {
                                Circle()
                                    .fill(palette.textMuted)
                                    .frame(width: 8, height: 8)
                                    .overlay(Circle().stroke(palette.bgSidebar, lineWidth: 1.5))
                                    .offset(x: 2, y: -2)
                            } else {
                                Text(conv.unreadCount > 99 ? "99+" : "\(conv.unreadCount)")
                                    .font(.system(size: MiloTypography.xs, weight: .bold))
                                    .foregroundStyle(.white)
                                    .padding(.horizontal, 5)
                                    .frame(minWidth: 18, minHeight: 18)
                                    .background(palette.danger, in: Capsule())
                                    .overlay(Capsule().stroke(palette.bgSidebar, lineWidth: 1.5))
                                    .offset(x: 5, y: -4)
                            }
                        }
                    }

                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 5) {
                            Text(displayName)
                                .font(.system(size: MiloTypography.base, weight: (isActive || conv.unreadCount > 0) ? .semibold : .medium))
                                .foregroundStyle(palette.textPrimary)
                                .lineLimit(1)

                            if let roleBadge {
                                Text(roleBadge)
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(palette.textMuted)
                                    .padding(.horizontal, 5)
                                    .frame(height: 18)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 4, style: .continuous))
                            }

                            if conv.isMuted {
                                MiloIconView(.BELL_OFF, size: 13)
                                    .foregroundStyle(palette.textMuted)
                            }

                            Spacer(minLength: 6)

                            if !isHovered {
                                HStack(spacing: 6) {
                                    if conv.runState == .RUNNING {
                                        ActivityDotView(activity: .RUNNING, size: 7)
                                            .frame(width: 13, height: 13)
                                    } else if needsAttention {
                                        ActivityDotView(activity: .NEEDS_INPUT, size: 7)
                                            .frame(width: 11, height: 11)
                                    }
                                    if conv.isPinned {
                                        MiloIconView(.PIN, size: 13)
                                            .foregroundStyle(palette.textMuted)
                                    }
                                    Text(remoteHostName != nil ? "\(remoteHostName!) · \(conv.lastTime)" : conv.lastTime)
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textMuted)
                                        .lineLimit(1)
                                }
                                .fixedSize(horizontal: true, vertical: false)
                            }
                        }

                        HStack(spacing: 0) {
                            if let statusPrefix {
                                Text(statusPrefix)
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    .foregroundStyle(statusPrefixColor)
                                    .lineLimit(1)
                            }
                            Text(previewText)
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textSecondary)
                                .lineLimit(1)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .buttonStyle(.miloRow)

            if isHovered {
                MiloMoreContextButton(size: 24, entries: menuEntries)
            }
        }
        .padding(.horizontal, 8)
        .frame(height: 58)
        .background(isActive ? palette.bgActive : (isHovered ? palette.bgHover : Color.clear), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .contentShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if isHovered != hovering { isHovered = hovering }
        }
        .miloContextMenu(tag: "botconv:\(conv.id)", palette: palette, entries: menuEntries)
    }
}

private struct SidebarBotContactRow: View {
    @Environment(\.miloPalette) private var palette
    let bot: BotContact
    let hostName: String
    let isViewing: Bool
    let onSelect: () -> Void
    let onQuickChat: () -> Void
    let menuEntries: () -> [MiloContextMenuEntry]

    @State private var isHovered = false

    var body: some View {
        HStack(spacing: 8) {
            Button(action: onSelect) {
                HStack(spacing: 10) {
                    BotAvatarView(
                        style: bot.avatarStyle,
                        color: bot.avatarColor,
                        size: 36,
                        mood: bot.runState == .RUNNING ? .thinking : ((isViewing || isHovered) ? .aliveIdle : .idle),
                        phaseSeed: "contact_\(bot.id)"
                    )
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: 5) {
                            Text(bot.name)
                                .font(.system(size: MiloTypography.base, weight: isViewing ? .semibold : .medium))
                                .foregroundStyle(palette.textPrimary)
                                .lineLimit(1)
                            if bot.roleKind == .DISPATCHER {
                                Text("总控")
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(palette.accent)
                                    .padding(.horizontal, 5)
                                    .frame(height: 18)
                                    .background(palette.accentSoft, in: RoundedRectangle(cornerRadius: 4, style: .continuous))
                            }
                        }
                        Text("\(bot.roleTag) · \(hostName)")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 4)
                    if bot.runState == .RUNNING && !isHovered {
                        ActivityDotView(activity: .RUNNING, size: 7)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .buttonStyle(.miloRow)

            if isHovered {
                HStack(spacing: 2) {
                    Button(action: onQuickChat) {
                        MiloIconView(.CHAT, size: 14)
                            .foregroundStyle(palette.textSecondary)
                            .frame(width: 24, height: 24)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                    .help("发消息给「\(bot.name)」")

                    MiloMoreContextButton(size: 24, entries: menuEntries)
                }
            }
        }
        .padding(.horizontal, 8)
        .frame(height: 50)
        .background(isViewing ? palette.bgActive : (isHovered ? palette.bgHover : Color.clear), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .contentShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if isHovered != hovering { isHovered = hovering }
        }
        .miloContextMenu(tag: "botcontact:\(bot.id)", palette: palette, entries: menuEntries)
    }
}

private struct BotSidebarRenameSheet: View {
    @Environment(\.miloPalette) private var palette
    let title: String
    let fieldLabel: String
    let initialText: String
    let placeholder: String
    let onCommit: (String) -> Void
    let onClose: () -> Void

    @State private var draft = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(title)
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14, action: onClose)
            }

            Text(fieldLabel)
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textSecondary)

            TextField(placeholder, text: $draft)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                .onSubmit {
                    submit()
                }

            HStack {
                Spacer()
                Button("取消", action: onClose)
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.base))
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 14)
                    .frame(height: 34)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))

                Button("保存") {
                    submit()
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 16)
                .frame(height: 34)
                .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding(20)
        .frame(width: 380)
        .foregroundStyle(palette.textPrimary)
        .background(palette.bgSurface)
        .preferredColorScheme(palette.isDark ? .dark : .light)
        .onAppear {
            draft = initialText
        }
    }

    private func submit() {
        let trimmed = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        onCommit(trimmed)
    }
}

private struct SidebarPanelNavRow: View {
    @Environment(\.miloPalette) private var palette
    let section: PanelSection
    let badge: String?
    let isActive: Bool
    let isPinned: Bool
    let onSelect: () -> Void
    let onTogglePin: () -> Void

    @State private var isHovered = false

    var body: some View {
        HStack(spacing: 4) {
            Button(action: onSelect) {
                HStack(spacing: 9) {
                    MiloIconView(section.icon, size: 16, lineWidth: isActive ? 2.0 : 1.75)
                        .foregroundStyle(isActive ? palette.accent : (isHovered ? palette.textPrimary : palette.textSecondary))
                    Text(section.sidebarTitle)
                        .font(.system(size: MiloTypography.base, weight: isActive ? .semibold : .medium))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                }
                .frame(maxWidth: .infinity, minHeight: 36, alignment: .leading)
            }
            .buttonStyle(.miloRow)

            if isHovered {
                Button(action: onTogglePin) {
                    MiloIconView(isPinned ? .UNPIN : .PIN, size: 13)
                        .foregroundStyle(isPinned ? palette.accent : palette.textMuted)
                        .frame(width: 24, height: 24)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)
                .help(isPinned ? "从左侧导航栏取消固定" : "固定到左侧导航栏")
            } else if isPinned {
                Circle()
                    .fill(palette.accent)
                    .frame(width: 5, height: 5)
                    .padding(.trailing, 2)
            }

            if let badge {
                Text(badge)
                    .font(.system(size: MiloTypography.xs).monospacedDigit())
                    .foregroundStyle(isActive ? palette.textPrimary : palette.textMuted)
            }
        }
        .padding(.horizontal, 10)
        .frame(height: 36)
        .background(
            isActive ? palette.bgActive : (isHovered ? palette.bgHover : Color.clear),
            in: RoundedRectangle(cornerRadius: 9, style: .continuous)
        )
        .contentShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if isHovered != hovering { isHovered = hovering }
        }
        .onDrag {
            NSItemProvider(object: "panel:\(section.rawValue)" as NSString)
        } preview: {
            HStack(spacing: 7) {
                MiloIconView(section.icon, size: 15, lineWidth: 1.9)
                    .foregroundStyle(Color(hex: section.accentHex))
                Text(section.sidebarTitle)
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
            }
            .padding(.horizontal, 12)
            .frame(height: 34)
            .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .stroke(palette.borderStrong, lineWidth: 1)
            )
            .environment(\.miloPalette, palette)
        }
        .miloContextMenu(tag: "panelsection:\(section.rawValue)", palette: palette) {
            [
                .item(
                    id: "pin_panel_\(section.rawValue)",
                    title: isPinned ? "从左侧导航栏取消固定" : "固定到左侧导航栏",
                    icon: isPinned ? .UNPIN : .PIN,
                    action: onTogglePin
                )
            ]
        }
    }
}

private struct SidebarPinnedStudioRow: View {
    @Environment(\.miloPalette) private var palette
    let item: DockBarItem
    let isActive: Bool
    let onSelect: () -> Void
    let onUnpin: () -> Void

    @State private var isHovered = false

    var body: some View {
        HStack(spacing: 6) {
            Button(action: onSelect) {
                HStack(spacing: 9) {
                    AppIconView(name: item.icon, size: 15, color: Color(hex: item.accentColor))
                    Text(item.title)
                        .font(.system(size: MiloTypography.base, weight: isActive ? .semibold : .medium))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .buttonStyle(.miloRow)

            if isHovered {
                Button(action: onUnpin) {
                    MiloIconView(.UNPIN, size: 13)
                        .foregroundStyle(palette.textMuted)
                        .frame(width: 24, height: 24)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)
                .help("取消固定")
            }
        }
        .padding(.horizontal, 10)
        .frame(height: 36)
        .background(
            isActive ? palette.bgActive : (isHovered ? palette.bgHover : Color.clear),
            in: RoundedRectangle(cornerRadius: 9, style: .continuous)
        )
        .contentShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if isHovered != hovering { isHovered = hovering }
        }
        .miloContextMenu(tag: "pinnedstudio:\(item.id)", palette: palette) {
            [
                .item(id: "unpin_\(item.id)", title: "取消固定", icon: .UNPIN, action: onUnpin)
            ]
        }
    }
}
