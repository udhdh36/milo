import AppKit
import SwiftUI
import UniformTypeIdentifiers

private struct StarterCardItem: Identifiable {
    let id: String
    let icon: AppIconName
    let title: String
    let prompt: String
}

private var standaloneStarterCards: [StarterCardItem] {
    [
        StarterCardItem(
            id: "c1",
            icon: .CODE,
            title: L("审查当前改动", "Review current changes"),
            prompt: L("请帮我审查当前工作区改动，检查潜在并发问题并给出精简重构方案。", "Please review the current workspace changes, check for concurrency issues, and propose a clean refactor.")
        ),
        StarterCardItem(
            id: "c2",
            icon: .PLAN,
            title: L("先制定计划", "Draft a plan first"),
            prompt: L("/plan 为桌面端 Diff 审查面板设计状态模型并拆解实施步骤", "/plan Design the state model for the desktop diff review pane and break down implementation steps")
        ),
        StarterCardItem(
            id: "c3",
            icon: .USERS,
            title: L("多 Agent 排查", "Multi-agent audit"),
            prompt: L("/agents 拆分子代理并行检查大字号排版、单测覆盖率与状态一致性", "/agents Spawn subagents in parallel to check typography, test coverage, and state consistency")
        )
    ]
}

public struct ChatWorkspaceView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.controlActiveState) private var controlActiveState
    @Bindable public var store: AppStore
    public let pinnedSessionId: String?
    public let isDetachedWindow: Bool
    public let onOpenScheduleCreate: (String?) -> Void

    @State private var forkRequest: (session: ChatSession, msgId: String?)? = nil
    @State private var creatingSectionForSession: ChatSession? = nil
    @State private var detachedCreateProjectMoveSessionId: String? = nil
    @State private var lightboxRequest: AttachmentLightboxRequest? = nil
    @State private var editingMsgId: String? = nil
    @State private var editDraft = ""

    @State private var renameAlertOpen = false
    @State private var renameAlertDraft = ""
    @State private var deleteAlertSession: ChatSession? = nil

    @State private var searchOpen = false
    @State private var searchQuery = ""
    @State private var activeMatchIndex = 0
    @State private var isFileDropTargeted = false

    @State private var userSendScrollTrigger: Int = 0
    @State private var stagedSendUserMsgId: String? = nil
    @State private var starterPromptInjectSeq: Int = 0
    @State private var starterPromptInjectText: String = ""
    @FocusState private var searchFocused: Bool

    public init(
        store: AppStore,
        pinnedSessionId: String? = nil,
        isDetachedWindow: Bool = false,
        onOpenScheduleCreate: @escaping (String?) -> Void
    ) {
        self.store = store
        self.pinnedSessionId = pinnedSessionId
        self.isDetachedWindow = isDetachedWindow
        self.onOpenScheduleCreate = onOpenScheduleCreate
    }

    private var state: AppState { store.state }

    private func searchMatchedIds(in session: ChatSession) -> [String] {
        let q = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard searchOpen, !q.isEmpty else { return [] }
        return session.messages.compactMap { msg in
            let hit = msg.text.lowercased().contains(q)
                || (msg.codeSnippet?.lowercased().contains(q) ?? false)
                || msg.attachments.contains { $0.name.lowercased().contains(q) }
            return hit ? msg.id : nil
        }
    }

    public var body: some View {
        let session = pinnedSessionId.flatMap { pid in state.sessions.first { $0.id == pid } } ?? store.activeSession()
        let project = session?.projectId.flatMap { pid in state.projects.first { $0.id == pid } }

        VStack(spacing: 0) {
            if let session {
                let modelConfig = store.currentSessionModelConfig(sessionIdOverride: session.id)
                let isolationMode = store.getSessionIsolationMode(session.id)
                let subagents = store.subagentsForParent(session.id)
                let parentSession = store.parentSessionFor(session)
                let diffCount = project.map { Set($0.diffFiles.map(\.path)).count } ?? ((session.diffAdded + session.diffRemoved) > 0 ? 1 : 0)
                let isReadOnly = session.isLocked || session.isArchived

                chatTopBar(
                    session: session,
                    project: project,
                    parentSession: parentSession,
                    subagents: subagents,
                    diffCount: diffCount
                )

                if session.isArchived {
                    HStack(spacing: 10) {
                        MiloIconView(.ARCHIVE, size: 14)
                            .foregroundStyle(palette.warning)
                        Text(L("已归档 · 只读", "Archived · Read-only"))
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textSecondary)
                        Spacer()
                        MiloPillButton(title: L("恢复对话", "Restore Chat"), icon: .REFRESH, isActive: true) {
                            _ = store.toggleSessionArchived(session.id)
                            store.showToast(L("已恢复对话「\(session.title)」", "Restored chat \"\(session.title)\""))
                        }
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 8)
                    .background(palette.warningSoft)
                    .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
                } else if session.isLocked {
                    HStack(spacing: 10) {
                        MiloIconView(.LOCK, size: 14)
                            .foregroundStyle(palette.accent)
                        Text(L("已锁定 · 只读", "Locked · Read-only"))
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textSecondary)
                        Spacer()
                        MiloPillButton(title: L("解除锁定", "Unlock"), icon: .LOCK) {
                            _ = store.toggleSessionLocked(session.id)
                            store.showToast(L("已解除锁定", "Unlocked chat"))
                        }
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 8)
                    .background(palette.bgElevated)
                    .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
                }

                if searchOpen {
                    chatSearchBar(session: session)
                        .transition(.move(edge: .top).combined(with: .opacity))
                }

                let currentSessionId = session.id
                ChatMessageStreamView(
                    palette: palette,
                    sessionId: currentSessionId,
                    messages: session.messages,
                    forkedFromLabel: session.forkedFromLabel,
                    isRunning: session.isRunning,
                    activeMessageId: session.activeMessageId,
                    defaultProvider: session.providerName,
                    defaultModel: session.modelName,
                    modelConfig: modelConfig,
                    project: project,
                    isReadOnly: isReadOnly,
                    searchOpen: searchOpen,
                    searchQuery: searchQuery,
                    activeMatchIndex: activeMatchIndex,
                    codeWordWrap: state.codeWordWrap,
                    fontScale: state.chatFontScale,
                    effectiveLanguage: store.effectiveLanguage,
                    emptyGreetingRefreshSeq: store.emptyGreetingRefreshSeq,
                    editingMsgId: editingMsgId,
                    editDraft: $editDraft,
                    scrollToBottomTrigger: store.chatEntryScrollSeq,
                    chatSendStageUserRowId: stagedSendUserMsgId,
                    chatSendStageTrigger: userSendScrollTrigger,
                    onPickStarterPrompt: { prompt in
                        starterPromptInjectText = prompt
                        starterPromptInjectSeq &+= 1
                    },
                    onStartEdit: { msg in
                        let liveSess = store.state.sessions.first(where: { $0.id == currentSessionId })
                        guard !(liveSess?.isLocked ?? isReadOnly), !(liveSess?.isArchived ?? false) else { return }
                        editingMsgId = msg.id
                        editDraft = msg.text
                    },
                    onCancelEdit: { editingMsgId = nil },
                    onCommitEdit: { msgId in
                        store.editAndResendUserMessage(currentSessionId, userMessageId: msgId, newText: editDraft)
                        editingMsgId = nil
                    },
                    onCopy: { text, toast in
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(text, forType: .string)
                        store.showToast(toast)
                    },
                    onOpenAttachment: { att in
                        let liveMsgs = store.state.sessions.first(where: { $0.id == currentSessionId })?.messages ?? session.messages
                        let siblings = liveMsgs.first(where: { $0.attachments.contains(where: { $0.id == att.id }) })?.attachments ?? [att]
                        let idx = siblings.firstIndex(where: { $0.id == att.id }) ?? 0
                        lightboxRequest = AttachmentLightboxRequest(attachments: siblings, initialIndex: idx)
                    },
                    onFork: { msgId in
                        let liveSess = store.state.sessions.first(where: { $0.id == currentSessionId }) ?? session
                        forkRequest = (liveSess, msgId)
                    },
                    onRegenerate: { msgId in
                        let liveSess = store.state.sessions.first(where: { $0.id == currentSessionId })
                        guard !(liveSess?.isLocked ?? isReadOnly), !(liveSess?.isArchived ?? false) else { return }
                        store.regenerateAssistantMessage(currentSessionId, assistantMessageId: msgId)
                    },
                    onDelete: { msgId in
                        let liveSess = store.state.sessions.first(where: { $0.id == currentSessionId })
                        guard !(liveSess?.isLocked ?? isReadOnly), !(liveSess?.isArchived ?? false) else { return }
                        store.deleteChatMessage(currentSessionId, messageId: msgId)
                    }
                )
                .equatable()

                ChatComposerDockView(
                    store: store,
                    session: session,
                    project: project,
                    modelConfig: modelConfig,
                    isolationMode: isolationMode,
                    isReadOnly: isReadOnly,
                    isDetachedWindow: isDetachedWindow,
                    isFileDropTargeted: isFileDropTargeted,
                    starterPromptInjectSeq: starterPromptInjectSeq,
                    starterPromptInjectText: starterPromptInjectText,
                    onOpenScheduleCreate: onOpenScheduleCreate,
                    onOpenLightbox: { req in lightboxRequest = req },
                    onOpenForkSheet: { sess, msgId in forkRequest = (sess, msgId) },
                    onUserSentMessage: {
                        if let latestUserId = store.state.sessions.first(where: { $0.id == currentSessionId })?
                            .messages.last(where: { $0.isUser })?.id {
                            stagedSendUserMsgId = latestUserId
                            userSendScrollTrigger &+= 1
                        }
                    }
                )
            } else {
                VStack(spacing: 14) {
                    Spacer()
                    MiloBrandEmblemView(size: 48, framed: true)
                    Text(L("暂无对话", "No Conversation"))
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Button(L("新对话", "New Chat")) { store.openOrReuseBlankStandaloneSession() }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .padding(.horizontal, 18)
                        .frame(height: 40)
                        .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    Spacer()
                }
            }
        }
        .background(palette.bgChat)
        .onAppear {
            if let q = store.consumePendingInChatSearchQuery() {
                searchQuery = q
                searchOpen = true
            }
        }
        .onChange(of: session?.id) { _, newId in
            editingMsgId = nil
            stagedSendUserMsgId = nil
            if let sid = newId, let q = store.consumePendingInChatSearchQuery(forSessionId: sid) {
                searchQuery = q
                searchOpen = true
            }
        }
        .onChange(of: store.chatEntryScrollSeq) { _, _ in
            stagedSendUserMsgId = nil
        }
        .onChange(of: store.pendingInChatSearchQuery) { _, _ in
            if let sid = session?.id, let q = store.consumePendingInChatSearchQuery(forSessionId: sid) {
                searchQuery = q
                searchOpen = true
            }
        }
        .onChange(of: store.chatSearchFocusRequestSeq) { _, _ in
            if session != nil && controlActiveState == .key {
                searchOpen = true
                searchFocused = true
            }
        }
        .onDrop(of: [.fileURL], isTargeted: $isFileDropTargeted) { providers in
            guard let session, !(session.isLocked || session.isArchived) else { return false }
            return handleDroppedFiles(providers, session: session)
        }
        .sheet(isPresented: Binding(get: { forkRequest != nil }, set: { if !$0 { forkRequest = nil } })) {
            if let req = forkRequest {
                ZStack {
                    ForkSessionSheetView(store: store, session: req.session, upToMessageId: req.msgId) {
                        forkRequest = nil
                    }
                    ToastOverlayView(store: store)
                }
                .environment(\.miloPalette, palette)
                .environment(\.miloLanguage, store.effectiveLanguage)
                .miloSheetChrome()
            }
        }
        .sheet(item: $lightboxRequest) { req in
            AttachmentLightboxSheet(attachments: req.attachments, initialIndex: req.initialIndex) {
                lightboxRequest = nil
            }
            .environment(\.miloPalette, palette)
            .environment(\.miloLanguage, store.effectiveLanguage)
            .miloSheetChrome()
        }
        .sheet(item: $creatingSectionForSession) { sess in
            ZStack {
                SessionSectionCreateSheet(session: sess, store: store) {
                    creatingSectionForSession = nil
                }
                ToastOverlayView(store: store)
            }
            .environment(\.miloPalette, palette)
            .environment(\.miloLanguage, store.effectiveLanguage)
            .miloSheetChrome()
        }
        .sheet(isPresented: Binding(get: { detachedCreateProjectMoveSessionId != nil }, set: { if !$0 { detachedCreateProjectMoveSessionId = nil } })) {
            ZStack {
                ProjectFormSheetView(
                    store: store,
                    initialProject: nil,
                    moveSessionId: detachedCreateProjectMoveSessionId
                ) {
                    detachedCreateProjectMoveSessionId = nil
                }
                ToastOverlayView(store: store)
            }
            .environment(\.miloPalette, palette)
            .environment(\.miloLanguage, store.effectiveLanguage)
            .miloSheetChrome()
        }
        .alert(L("重命名会话", "Rename Chat"), isPresented: $renameAlertOpen) {
            TextField(L("会话名称", "Chat title"), text: $renameAlertDraft)
            Button(L("保存", "Save")) {
                if let session, store.renameSession(session.id, newTitle: renameAlertDraft) {
                    store.showToast(L("已重命名为「\(renameAlertDraft)」", "Renamed to \"\(renameAlertDraft)\""))
                }
            }
            Button(L("取消", "Cancel"), role: .cancel) {}
        }
        .alert(
            deleteAlertSession.map { L("永久删除「\($0.title)」？", "Delete \"\($0.title)\" forever?") } ?? L("永久删除聊天", "Delete Chat Forever"),
            isPresented: Binding(
                get: { deleteAlertSession != nil },
                set: { if !$0 { deleteAlertSession = nil } }
            ),
            presenting: deleteAlertSession
        ) { sess in
            Button(L("永久删除", "Delete Forever"), role: .destructive) {
                _ = store.deleteSession(sess.id)
                store.showToast(L("已永久删除「\(sess.title)」", "Permanently deleted \"\(sess.title)\""))
                deleteAlertSession = nil
            }
            Button(L("取消", "Cancel"), role: .cancel) {
                deleteAlertSession = nil
            }
        }
    }

    private func handleDroppedFiles(_ providers: [NSItemProvider], session: ChatSession) -> Bool {
        var accepted = false
        for (idx, provider) in providers.enumerated() where provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
            accepted = true
            provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                let url: URL? = if let data = item as? Data {
                    URL(dataRepresentation: data, relativeTo: nil)
                } else if let u = item as? URL {
                    u
                } else {
                    nil
                }
                guard let url else { return }
                var isDir: ObjCBool = false
                guard FileManager.default.fileExists(atPath: url.path, isDirectory: &isDir), !isDir.boolValue else { return }
                let mime = MiloAttachmentResolver.mimeType(for: url)
                let size = MiloAttachmentResolver.fileSize(for: url)
                let kind = MiloAttachmentResolver.attachmentKind(for: url, fallbackMime: mime)
                let att = ComposerAttachment(
                    id: "att_drop_\(Int(Date().timeIntervalSince1970 * 1000))_\(idx)",
                    kind: kind,
                    name: url.lastPathComponent,
                    uriString: url.absoluteString,
                    mimeType: mime,
                    sizeBytes: size
                )
                Task { @MainActor in
                    let latest = store.state.sessions.first(where: { $0.id == session.id })?.stagedAttachments ?? session.stagedAttachments
                    store.updateComposerAttachments(sessionId: session.id, viewingProjId: nil, attachments: latest + [att])
                }
            }
        }
        return accepted
    }

    // MARK: - Top Bar & In-Chat Search

    @ViewBuilder
    private func chatTopBar(
        session: ChatSession,
        project: ProjectItem?,
        parentSession: ChatSession?,
        subagents: [ChatSession],
        diffCount: Int
    ) -> some View {
        HStack(spacing: 10) {
            if !isDetachedWindow && pinnedSessionId == nil && !state.sidebarOpen {
                MiloIconButton(icon: .PANEL_LEFT, helpText: L("展开列表栏 (⌘B)", "Show Sidebar (⌘B)")) {
                    store.toggleSidebar()
                }
            }

            if let parentSession {
                if isDetachedWindow {
                    HStack(spacing: 5) {
                        MiloIconView(.BACK, size: 13)
                        Text(MiloL10n.localize(parentSession.title))
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .lineLimit(1)
                    }
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 10)
                    .frame(height: 26)
                    .background(palette.bgElevated, in: Capsule(style: .circular))
                } else {
                    MiloPillButton(title: MiloL10n.localize(parentSession.title), icon: .BACK) {
                        store.selectSession(parentSession.id)
                    }
                }
            }

            if let project {
                if isDetachedWindow {
                    HStack(spacing: 5) {
                        MiloIconView(.FOLDER, size: 13)
                            .foregroundStyle(Color(hex: project.accentColor))
                        Text(project.name)
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .lineLimit(1)
                    }
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 10)
                    .frame(height: 26)
                    .background(palette.bgElevated, in: Capsule(style: .circular))
                } else {
                    MiloPillButton(title: project.name, icon: .FOLDER) {
                        store.openProjectOverview(project.id, fromProjectsHub: false)
                    }
                }
            }

            if !session.messages.isEmpty || project != nil {
                Text(MiloL10n.localize(session.title))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                    .lineLimit(1)
            }

            if let project {
                HStack(spacing: 5) {
                    MiloIconView(.FORK, size: MiloTypography.xs)
                    Text(project.branch)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                }
                .foregroundStyle(palette.textSecondary)
                .padding(.horizontal, 10)
                .frame(height: 26)
                .background(palette.bgElevated, in: Capsule(style: .circular))
            }

            Spacer()

            if !session.messages.isEmpty || searchOpen {
                MiloIconButton(icon: .SEARCH, isActive: searchOpen, helpText: L("在对话内搜索 (⌘F)", "Find in Chat (⌘F)")) {
                    withAnimation(MiloMotion.quick) {
                        searchOpen.toggle()
                    }
                    if searchOpen {
                        searchFocused = true
                    } else {
                        searchQuery = ""
                        activeMatchIndex = 0
                    }
                }

                MiloIconButton(
                    icon: session.isPinned ? .UNPIN : .PIN,
                    isActive: session.isPinned,
                    helpText: session.isPinned ? L("取消置顶", "Unpin Chat") : L("置顶会话", "Pin Chat")
                ) {
                    store.toggleSessionPinned(session.id)
                }
            }

            if !isDetachedWindow && diffCount > 0 {
                MiloPillButton(
                    title: L("变更 \(diffCount)", "Changes \(diffCount)"),
                    icon: .CODE,
                    isActive: state.rightPaneOpen && state.rightInspectorTab == .DIFF
                ) {
                    store.toggleRightPane(.DIFF)
                }
            }

            if !isDetachedWindow && !subagents.isEmpty {
                MiloPillButton(
                    title: L("子代理 \(subagents.count)", "Agents \(subagents.count)"),
                    icon: .USERS,
                    isActive: state.rightPaneOpen && state.rightInspectorTab == .AGENTS
                ) {
                    store.toggleRightPane(.AGENTS)
                }
            }

            MiloMoreContextButton(size: 32) {
                MiloSessionMenuBuilder.entries(
                    for: session,
                    store: store,
                    onStartRename: {
                        renameAlertDraft = session.title
                        renameAlertOpen = true
                    },
                    onCreateProjectAndMove: {
                        if isDetachedWindow {
                            detachedCreateProjectMoveSessionId = session.id
                        } else {
                            store.openCreateProjectSheet(moveSessionId: session.id)
                        }
                    },
                    onCreateSessionSection: {
                        creatingSectionForSession = session
                    },
                    onOpenAdvancedForkSheet: {
                        forkRequest = (session, session.messages.last?.id)
                    },
                    onDeleteForever: {
                        if session.isLocked {
                            store.showToast(L("该会话已锁定，请先解锁后再删除", "This chat is locked; unlock it before deleting"))
                        } else {
                            deleteAlertSession = session
                        }
                    }
                )
            }

            if !isDetachedWindow {
                MiloIconButton(
                    icon: .PANEL_RIGHT,
                    isActive: state.rightPaneOpen,
                    helpText: L("切换右侧检查器 (⌘/)", "Toggle Inspector (⌘/)")
                ) {
                    store.toggleRightPane(nil)
                }
            }
        }
        .padding(.leading, 18)
        .padding(.trailing, 18)
        .frame(height: 50)
        .background {
            ZStack {
                palette.bgChat.ignoresSafeArea(.container, edges: .top)
                MiloWindowDragArea()
            }
        }
        .overlay(alignment: .bottom) {
            Rectangle()
                .fill(session.messages.isEmpty ? Color.clear : palette.border)
                .frame(height: 1)
        }
    }

    @ViewBuilder
    private func chatSearchBar(session: ChatSession) -> some View {
        let matched = searchMatchedIds(in: session)
        let safeIdx = matched.isEmpty ? 0 : min(activeMatchIndex, matched.count - 1)
        HStack(spacing: 10) {
            MiloIconView(.SEARCH, size: 15)
                .foregroundStyle(palette.textMuted)
            TextField(L("在当前对话内查找关键词…", "Find in this conversation…"), text: $searchQuery)
                .textFieldStyle(.plain)
                .focused($searchFocused)
                .font(.system(size: MiloTypography.base))
                .frame(maxWidth: 360)
                .padding(.horizontal, 12)
                .padding(.vertical, 7)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                .onChange(of: searchQuery) { _, _ in
                    activeMatchIndex = 0
                }
                .onSubmit {
                    if !matched.isEmpty {
                        activeMatchIndex = (safeIdx + 1) % matched.count
                    }
                }
                .onKeyPress(.escape) {
                    if (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() == true {
                        return .ignored
                    }
                    withAnimation(MiloMotion.quick) {
                        searchOpen = false
                    }
                    searchQuery = ""
                    activeMatchIndex = 0
                    return .handled
                }

            if !searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Text(matched.isEmpty ? L("0 处匹配", "0 matches") : "\(safeIdx + 1) / \(matched.count)")
                    .font(.system(size: MiloTypography.sm).monospacedDigit())
                    .foregroundStyle(palette.textSecondary)

                MiloIconButton(icon: .CHEVRON_UP, size: 13, isDisabled: matched.isEmpty, helpText: L("上一条匹配", "Previous match")) {
                    guard !matched.isEmpty else { return }
                    activeMatchIndex = (safeIdx - 1 + matched.count) % matched.count
                }
                MiloIconButton(icon: .CHEVRON_DOWN, size: 13, isDisabled: matched.isEmpty, helpText: L("下一条匹配", "Next match")) {
                    guard !matched.isEmpty else { return }
                    activeMatchIndex = (safeIdx + 1) % matched.count
                }
            }

            if !isDetachedWindow {
                MiloPillButton(title: L("全局搜索", "Global Search"), icon: .SEARCH) {
                    store.setSearchModalOpen(true)
                }
            }

            Spacer()

            MiloIconButton(icon: .CLOSE, size: 14, helpText: L("关闭搜索 (Esc)", "Close Search (Esc)")) {
                withAnimation(MiloMotion.quick) {
                    searchOpen = false
                }
                searchQuery = ""
                activeMatchIndex = 0
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 8)
        .background(palette.bgSurface)
        .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
    }

}

// MARK: - Isolated Chat Composer Dock (Keystrokes never invalidate ChatWorkspaceView or ChatMessageStreamView)

private struct ChatComposerDockView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable var store: AppStore
    let session: ChatSession
    let project: ProjectItem?
    let modelConfig: SessionModelConfig
    let isolationMode: WorkspaceIsolationMode
    let isReadOnly: Bool
    let isDetachedWindow: Bool
    let isFileDropTargeted: Bool
    let starterPromptInjectSeq: Int
    let starterPromptInjectText: String
    let onOpenScheduleCreate: (String?) -> Void
    let onOpenLightbox: (AttachmentLightboxRequest) -> Void
    let onOpenForkSheet: (ChatSession, String?) -> Void
    let onUserSentMessage: () -> Void

    @State private var draftText = ""
    @State private var draftSessionId: String? = nil
    @State private var draftFlushTask: Task<Void, Never>? = nil
    @State private var showModelPopover = false
    @State private var showContextPopover = false
    @State private var showPlusPopover = false
    @State private var showHostPopover = false
    @State private var showProjectPopover = false
    @State private var composerFocusTrigger: Int = 0
    @State private var selectedSlashIndex: Int = 0
    @State private var dismissedSlashDraft: String? = nil

    private var state: AppState { store.state }

    private func syncDraft(for targetSession: ChatSession) {
        if let prevId = draftSessionId, prevId != targetSession.id {
            draftFlushTask?.cancel()
            draftFlushTask = nil
            store.updateComposerDraftText(sessionId: prevId, viewingProjId: nil, text: draftText)
        }
        if draftSessionId != targetSession.id {
            draftSessionId = targetSession.id
            draftText = targetSession.draftText
        }
    }

    private func setDraft(_ newValue: String, sessionId: String) {
        draftText = newValue
        draftFlushTask?.cancel()
        draftFlushTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(180))
            guard !Task.isCancelled else { return }
            store.updateComposerDraftText(sessionId: sessionId, viewingProjId: nil, text: newValue)
        }
    }

    private func flushDraftNow(sessionId: String) {
        draftFlushTask?.cancel()
        draftFlushTask = nil
        store.updateComposerDraftText(sessionId: sessionId, viewingProjId: nil, text: draftText)
    }

    var body: some View {
        let activeHost = store.hostById(store.currentHostId())
        let isAnyRunning = store.isSessionOrChildRunning(session)
        let matchedSlash: [SlashCommandMeta] = (!isReadOnly && draftText.hasPrefix("/") && dismissedSlashDraft != draftText)
            ? store.matchSlashCommands(draftText)
            : []
        let safeSlashIdx = matchedSlash.isEmpty ? 0 : min(max(0, selectedSlashIndex), matchedSlash.count - 1)

        VStack(spacing: 8) {
            if !matchedSlash.isEmpty {
                slashCommandMenu(matchedSlash: matchedSlash, selectedIndex: safeSlashIdx, session: session)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            VStack(spacing: 0) {
                // Upper Context Tray
                HStack(spacing: 6) {
                    Button {
                        showHostPopover.toggle()
                    } label: {
                        HStack(spacing: 6) {
                            HostOsIconView(os: activeHost?.osKind ?? .MACOS, size: 13)
                            Text(activeHost?.name ?? L("此计算机", "This Mac"))
                                .font(.system(size: MiloTypography.sm, weight: .medium))
                            MiloIconView(.CHEVRON_DOWN, size: 13)
                                .foregroundStyle(palette.textMuted)
                        }
                        .foregroundStyle(palette.textSecondary)
                        .padding(.horizontal, 9)
                        .frame(height: 28)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                    .popover(isPresented: $showHostPopover, arrowEdge: .top) {
                        VStack(spacing: 2) {
                            ForEach(state.connectedDevices) { dev in
                                MiloPopoverMenuRow(
                                    title: dev.name,
                                    subtitle: dev.platform,
                                    isSelected: dev.isCurrent,
                                    leading: {
                                        HostOsIconView(os: dev.osKind, size: 14)
                                            .foregroundStyle(palette.textSecondary)
                                    }
                                ) {
                                    _ = store.selectHostDevice(dev.id)
                                    showHostPopover = false
                                }
                            }
                            if !isDetachedWindow {
                                Rectangle().fill(palette.border).frame(height: 1).padding(.vertical, 3)
                                MiloPopoverMenuRow(title: L("配对新计算机…", "Pair New Host…"), leading: {
                                    MiloIconView(.PLUS, size: 14).foregroundStyle(palette.textSecondary)
                                }) {
                                    showHostPopover = false
                                    store.setPairHostModalOpen(true)
                                }
                            }
                        }
                        .padding(6)
                        .frame(width: 240)
                        .environment(\.miloPalette, palette)
                        .environment(\.miloLanguage, store.effectiveLanguage)
                        .miloPopoverChrome()
                    }

                    Button {
                        showProjectPopover.toggle()
                    } label: {
                        HStack(spacing: 6) {
                            MiloIconView(.FOLDER, size: 14)
                                .foregroundStyle(project.map { Color(hex: $0.accentColor) } ?? palette.textMuted)
                            Text(project?.name ?? L("选择项目", "Select Project"))
                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                .foregroundStyle(project != nil ? palette.textPrimary : palette.textSecondary)
                            MiloIconView(.CHEVRON_DOWN, size: 13)
                                .foregroundStyle(palette.textMuted)
                        }
                        .padding(.horizontal, 9)
                        .frame(height: 28)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                    .disabled(isReadOnly)
                    .popover(isPresented: $showProjectPopover, arrowEdge: .top) {
                        VStack(spacing: 2) {
                            MiloPopoverMenuRow(
                                title: L("独立对话", "Standalone"),
                                isSelected: project == nil,
                                leading: {
                                    MiloIconView(.CHAT, size: 14).foregroundStyle(palette.textSecondary)
                                }
                            ) {
                                _ = store.moveSessionToProject(session.id, targetProjectId: nil)
                                showProjectPopover = false
                            }
                            Rectangle().fill(palette.border).frame(height: 1).padding(.vertical, 3)
                            ForEach(state.projects) { p in
                                MiloPopoverMenuRow(
                                    title: p.name,
                                    subtitle: p.branch,
                                    isSelected: project?.id == p.id,
                                    leading: {
                                        MiloIconView(.FOLDER, size: 14)
                                            .foregroundStyle(Color(hex: p.accentColor))
                                    }
                                ) {
                                    _ = store.moveSessionToProject(session.id, targetProjectId: p.id)
                                    showProjectPopover = false
                                }
                            }
                            if !isDetachedWindow {
                                Rectangle().fill(palette.border).frame(height: 1).padding(.vertical, 3)
                                MiloPopoverMenuRow(title: L("管理全部项目…", "Manage All Projects…"), leading: {
                                    MiloIconView(.FOLDER_INPUT, size: 14).foregroundStyle(palette.textSecondary)
                                }) {
                                    showProjectPopover = false
                                    store.openProjectsHub()
                                }
                            }
                        }
                        .padding(6)
                        .frame(width: 248)
                        .environment(\.miloPalette, palette)
                        .environment(\.miloLanguage, store.effectiveLanguage)
                        .miloPopoverChrome()
                    }

                    Spacer()

                    if session.parentSessionId == nil {
                        Button {
                            store.setSessionIsolationMode(session.id, mode: isolationMode == .WORKTREE ? .LOCAL : .WORKTREE)
                        } label: {
                            HStack(spacing: 5) {
                                MiloIconView(.FORK, size: 13)
                                Text(isolationMode == .WORKTREE ? "Worktree" : L("本地目录", "Local Dir"))
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                            }
                            .foregroundStyle(isolationMode == .WORKTREE ? palette.accent : palette.textMuted)
                            .padding(.horizontal, 8)
                            .frame(height: 26)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.miloPlain)
                        .disabled(isReadOnly)
                        .help(isolationMode == .WORKTREE
                              ? L("在独立 Worktree 中执行，点击切回本地目录", "Running in an isolated Worktree; click to switch to local directory")
                              : L("直接在本地目录执行，点击切换为 Worktree 隔离", "Running directly in local directory; click to switch to Worktree isolation"))
                    }
                }
                .padding(.horizontal, 10)
                .frame(height: 34)

                MiloDivider()

                // Lower Main Composer Card
                VStack(alignment: .leading, spacing: 10) {
                    if !session.queuedPrompts.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            HStack(spacing: 6) {
                                MiloIconView(.CLOCK, size: 13)
                                    .foregroundStyle(palette.accent)
                                Text(L("待执行队列 · \(session.queuedPrompts.count) 条", "Queued · \(session.queuedPrompts.count)"))
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)
                                Spacer()
                            }
                            ForEach(session.queuedPrompts) { qp in
                                HStack(spacing: 8) {
                                    Text(qp.text.isEmpty ? L("（附件消息）", "(Attachment)") : qp.text)
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    Spacer(minLength: 6)
                                    Button(L("引导", "Steer")) {
                                        _ = store.promoteSessionQueuedPromptToSteer(sessionId: session.id, promptId: qp.id)
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(palette.accent)
                                    Button {
                                        _ = store.removeSessionQueuedPrompt(sessionId: session.id, promptId: qp.id)
                                    } label: {
                                        MiloIconView(.CLOSE, size: 13)
                                            .foregroundStyle(palette.textMuted)
                                    }
                                    .buttonStyle(.miloPlain)
                                    .help(L("从队列移除", "Remove from queue"))
                                }
                                .disabled(session.isLocked || session.isArchived)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                            }
                        }
                    }

                    if !session.stagedAttachments.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(session.stagedAttachments) { att in
                                    MiloStagedAttachmentPillView(
                                        attachment: att,
                                        canRemove: !isReadOnly,
                                        onPreview: {
                                            let idx = session.stagedAttachments.firstIndex(where: { $0.id == att.id }) ?? 0
                                            onOpenLightbox(AttachmentLightboxRequest(attachments: session.stagedAttachments, initialIndex: idx))
                                        },
                                        onRetry: {
                                            store.retryStagedAttachmentUpload(
                                                attachmentId: att.id,
                                                sessionId: session.id,
                                                viewingProjId: nil,
                                                botScopeKey: nil
                                            )
                                        },
                                        onRemove: {
                                            let next = session.stagedAttachments.filter { $0.id != att.id }
                                            store.updateComposerAttachments(sessionId: session.id, viewingProjId: nil, attachments: next)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    ComposerPromptInputField(
                        placeholder: isReadOnly
                            ? (session.isArchived ? L("已归档 · 只读", "Archived · Read-only") : L("已锁定 · 只读", "Locked · Read-only"))
                            : (isAnyRunning
                                ? (state.midTurnSendMode == .STEER
                                    ? L("输入指令以引导…", "Steer run…")
                                    : L("输入下一条消息…", "Queue next…"))
                                : (modelConfig.planMode
                                    ? L("描述计划…", "Describe plan…")
                                    : L("输入消息，或 / 命令…", "Message Milo, or /…"))),
                        text: Binding(
                            get: { draftText },
                            set: { newVal in
                                guard !isReadOnly else { return }
                                setDraft(newVal, sessionId: session.id)
                            }
                        ),
                        scopeKey: session.id,
                        fontSize: MiloTypography.chat(state.chatFontScale),
                        isReadOnly: isReadOnly,
                        focusTrigger: composerFocusTrigger,
                        hasSlashMenu: !matchedSlash.isEmpty,
                        onSlashUp: {
                            guard !matchedSlash.isEmpty else { return }
                            selectedSlashIndex = (safeSlashIdx - 1 + matchedSlash.count) % matchedSlash.count
                        },
                        onSlashDown: {
                            guard !matchedSlash.isEmpty else { return }
                            selectedSlashIndex = (safeSlashIdx + 1) % matchedSlash.count
                        },
                        onSlashTab: {
                            guard !matchedSlash.isEmpty else { return }
                            setDraft(matchedSlash[safeSlashIdx].command + " ", sessionId: session.id)
                        },
                        onSlashEscape: {
                            dismissedSlashDraft = draftText
                        },
                        onPasteAttachments: { pasted in
                            guard !isReadOnly, !pasted.isEmpty else { return }
                            let latest = store.state.sessions.first(where: { $0.id == session.id })?.stagedAttachments ?? session.stagedAttachments
                            store.updateComposerAttachments(sessionId: session.id, viewingProjId: nil, attachments: latest + pasted)
                            store.showToast(L("已从剪贴板添加 \(pasted.count) 个附件", "Added \(pasted.count) attachment\(pasted.count == 1 ? "" : "s") from clipboard"))
                        }
                    ) {
                        guard !isReadOnly else { return }
                        handleSend(session: session, matchedSlash: matchedSlash, selectedSlashIndex: safeSlashIdx)
                    }

                    HStack(spacing: 6) {
                        Button {
                            showPlusPopover.toggle()
                        } label: {
                            MiloIconView(.PLUS, size: 15)
                                .foregroundStyle(palette.textSecondary)
                                .frame(width: 30, height: 30)
                                .background(palette.bgElevated, in: Circle())
                        }
                        .buttonStyle(.miloPlain)
                        .disabled(isReadOnly)
                        .help(L("添加附件或切换协作模式", "Add attachments or toggle modes"))
                        .popover(isPresented: $showPlusPopover, arrowEdge: .top) {
                            VStack(spacing: 2) {
                                MiloPopoverMenuRow(title: L("添加文件或图片…", "Add Files or Images…"), leading: {
                                    MiloIconView(.IMAGE, size: 15).foregroundStyle(palette.textSecondary)
                                }) {
                                    showPlusPopover = false
                                    let targetSid = session.id
                                    Task { @MainActor in
                                        try? await Task.sleep(for: .milliseconds(80))
                                        let picked = pickAttachmentsViaOpenPanel()
                                        if !picked.isEmpty {
                                            let latest = store.state.sessions.first(where: { $0.id == targetSid })?.stagedAttachments ?? []
                                            store.updateComposerAttachments(
                                                sessionId: targetSid,
                                                viewingProjId: nil,
                                                attachments: latest + picked
                                            )
                                        }
                                    }
                                }
                                Rectangle().fill(palette.border).frame(height: 1).padding(.vertical, 3)
                                MiloPopoverMenuRow(
                                    title: L("计划模式", "Plan Mode"),
                                    subtitle: "/plan",
                                    isSelected: modelConfig.planMode,
                                    leading: {
                                        MiloIconView(.PLAN, size: 15).foregroundStyle(palette.textSecondary)
                                    }
                                ) {
                                    store.toggleSessionPlanMode(targetSessionId: session.id)
                                    showPlusPopover = false
                                }
                                MiloPopoverMenuRow(
                                    title: L("多 Agent 协同", "Multi-Agent"),
                                    subtitle: "/agents",
                                    isSelected: modelConfig.multiAgentMode,
                                    leading: {
                                        MiloIconView(.USERS, size: 15).foregroundStyle(palette.textSecondary)
                                    }
                                ) {
                                    store.toggleSessionMultiAgentMode(targetSessionId: session.id)
                                    showPlusPopover = false
                                }
                            }
                            .padding(6)
                            .frame(width: 224)
                            .environment(\.miloPalette, palette)
                            .environment(\.miloLanguage, store.effectiveLanguage)
                            .miloPopoverChrome()
                        }

                        if modelConfig.planMode {
                            composerTogglePill(L("计划", "Plan"), icon: .PLAN, active: true) {
                                guard !isReadOnly else { return }
                                store.toggleSessionPlanMode(targetSessionId: session.id)
                            }
                        }

                        if modelConfig.multiAgentMode {
                            composerTogglePill(L("多代理", "Agents"), icon: .USERS, active: true) {
                                guard !isReadOnly else { return }
                                store.toggleSessionMultiAgentMode(targetSessionId: session.id)
                            }
                        }

                        Spacer(minLength: 8)

                        MiloModelTriggerPill(config: modelConfig, showPermission: true) {
                            showModelPopover.toggle()
                        }
                        .disabled(isReadOnly)
                        .popover(isPresented: $showModelPopover, arrowEdge: .top) {
                            ModelSelectorPopoverView(config: modelConfig, store: store) { prov, mod, eff, perm, fast in
                                store.setActiveSessionModelConfig(
                                    providerName: prov,
                                    modelName: mod,
                                    effort: eff,
                                    permission: perm,
                                    targetSessionId: session.id,
                                    fastMode: fast
                                )
                            } onClose: {
                                showModelPopover = false
                            }
                            .environment(\.miloPalette, palette)
                            .environment(\.miloLanguage, store.effectiveLanguage)
                        }

                        let breakdown = store.computeActiveContextBreakdown(
                            draftText: draftText,
                            stagedAttachmentCount: session.stagedAttachments.count,
                            targetSessionId: session.id
                        )
                        Button {
                            showContextPopover.toggle()
                        } label: {
                            ContextRingGaugeView(fraction: breakdown.usageFraction, size: 17)
                                .frame(width: 30, height: 30)
                        }
                        .buttonStyle(.miloPlain)
                        .help(L("上下文占用 \(breakdown.usagePercent)%", "Context usage \(breakdown.usagePercent)%"))
                        .popover(isPresented: $showContextPopover, arrowEdge: .top) {
                            ContextWindowPopoverView(
                                store: store,
                                draftText: draftText,
                                attachmentCount: session.stagedAttachments.count,
                                sessionId: session.id
                            ) {
                                guard !isReadOnly else {
                                    store.showToast(L("当前会话只读，无法压缩", "Read-only chat cannot be compacted"))
                                    return
                                }
                                let saved = store.compactActiveSessionContext(sessionId: session.id)
                                store.showToast(saved > 0 ? L("已压缩，节省约 \(store.formatTokenCount(saved)) tokens", "Compacted, saved ~\(store.formatTokenCount(saved)) tokens") : L("当前上下文已经足够精简", "Context is already compact"))
                            } onClose: {
                                showContextPopover = false
                            }
                            .environment(\.miloPalette, palette)
                            .environment(\.miloLanguage, store.effectiveLanguage)
                        }

                        MiloIconButton(icon: .MIC, size: 15, isDisabled: isReadOnly, helpText: L("语音输入（系统听写）", "Voice Input (Dictation)")) {
                            composerFocusTrigger += 1
                            startSystemDictation(store: store)
                        }

                        let canSend = !isReadOnly && (!draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !session.stagedAttachments.isEmpty)
                        if isAnyRunning {
                            if canSend {
                                let altBehavior = state.midTurnSendMode == .QUEUE ? "steer" : "queue"
                                let altLabel = state.midTurnSendMode == .QUEUE ? L("引导", "Steer") : L("排队", "Queue")
                                composerTogglePill(altLabel, icon: state.midTurnSendMode == .QUEUE ? .ZAP : .CLOCK, active: false) {
                                    handleSend(session: session, behaviorOverride: altBehavior)
                                }
                                .help(state.midTurnSendMode == .QUEUE ? L("改用实时引导立即介入", "Steer active run immediately") : L("改用加入待执行队列", "Add to execution queue instead"))

                                Button {
                                    handleSend(session: session)
                                } label: {
                                    MiloIconView(.SEND_UP, size: 15)
                                        .foregroundStyle(palette.onAccent)
                                        .frame(width: 32, height: 32)
                                        .background(palette.accent, in: Circle())
                                }
                                .buttonStyle(.miloPlain)
                                .help(state.midTurnSendMode == .STEER ? L("实时引导当前任务", "Steer current run") : L("加入待执行队列", "Add to queue"))
                            }

                            Button {
                                store.stopSessionGeneration(session.id)
                            } label: {
                                MiloIconView(.STOP, size: 13)
                                    .foregroundStyle(palette.onDanger)
                                    .frame(width: 32, height: 32)
                                    .background(palette.danger, in: Circle())
                            }
                            .buttonStyle(.miloPlain)
                            .help(L("停止生成", "Stop Generation"))
                        } else {
                            Button {
                                handleSend(session: session)
                            } label: {
                                MiloIconView(.SEND_UP, size: 15)
                                    .foregroundStyle(canSend ? palette.onAccent : palette.textMuted)
                                    .frame(width: 32, height: 32)
                                    .background(canSend ? palette.accent : palette.bgElevated, in: Circle())
                            }
                            .buttonStyle(.miloPlain)
                            .disabled(!canSend)
                        }
                    }
                    .animation(MiloMotion.quick, value: modelConfig.planMode)
                    .animation(MiloMotion.quick, value: modelConfig.multiAgentMode)
                    .animation(MiloMotion.quick, value: isAnyRunning)
                }
                .padding(.horizontal, 14)
                .padding(.top, 12)
                .padding(.bottom, 10)
                .background(palette.composerBg)
            }
            .background(palette.isDark ? Color.white.opacity(0.035) : palette.bgPrimary)
            .clipShape(RoundedRectangle(cornerRadius: MiloRadius.xl, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: MiloRadius.xl, style: .circular)
                    .stroke(isFileDropTargeted ? palette.accent : palette.borderStrong, lineWidth: isFileDropTargeted ? 1.8 : 1)
            )
            .miloShadow(.floating, isDark: palette.isDark)
            .compositingGroup()
        }
        .animation(MiloMotion.quick, value: !matchedSlash.isEmpty)
        .frame(maxWidth: 820)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 28)
        .padding(.top, 6)
        .padding(.bottom, 18)
        .onAppear {
            syncDraft(for: session)
        }
        .onChange(of: session.id) { _, _ in
            syncDraft(for: session)
            selectedSlashIndex = 0
            dismissedSlashDraft = nil
        }
        .onChange(of: draftText) { _, newValue in
            selectedSlashIndex = 0
            if dismissedSlashDraft != newValue {
                dismissedSlashDraft = nil
            }
        }
        .onChange(of: starterPromptInjectSeq) { _, _ in
            guard !starterPromptInjectText.isEmpty else { return }
            draftFlushTask?.cancel()
            draftFlushTask = nil
            draftText = starterPromptInjectText
            store.updateComposerDraftText(sessionId: session.id, viewingProjId: nil, text: starterPromptInjectText)
            composerFocusTrigger += 1
        }
        .onChange(of: store.pendingComposerInject?.seq) { _, _ in
            guard !isDetachedWindow else { return }
            if let inj = store.pendingComposerInject, inj.target == .CHAT {
                let merged = draftText.isEmpty ? inj.text : "\(draftText)\n\n\(inj.text)"
                draftFlushTask?.cancel()
                draftFlushTask = nil
                draftText = merged
                store.updateComposerDraftText(sessionId: session.id, viewingProjId: nil, text: merged)
                store.clearComposerInject(inj.seq)
                composerFocusTrigger += 1
            }
        }
        .onDisappear {
            if let sid = draftSessionId {
                flushDraftNow(sessionId: sid)
            }
        }
    }

    @ViewBuilder
    private func slashCommandMenu(matchedSlash: [SlashCommandMeta], selectedIndex: Int, session: ChatSession) -> some View {
        VStack(spacing: 2) {
            ForEach(Array(matchedSlash.enumerated()), id: \.element.id) { idx, cmd in
                MiloPopoverMenuRow(
                    title: cmd.command,
                    subtitle: MiloL10n.localize(cmd.title),
                    isSelected: idx == selectedIndex,
                    leading: {
                        AppIconView(name: cmd.icon, size: 15, color: idx == selectedIndex ? palette.accent : palette.textSecondary)
                    }
                ) {
                    handlePickSlash(cmd, session: session)
                }
            }
        }
        .padding(6)
        .frame(maxWidth: 340, alignment: .leading)
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular))
        .overlay(RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
        .miloShadow(.floating, isDark: palette.isDark)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private func composerTogglePill(_ title: String, icon: MiloIcon?, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 5) {
                if let icon {
                    MiloIconView(icon, size: 13)
                }
                Text(title)
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .lineLimit(1)
            }
            .foregroundStyle(active ? palette.accent : palette.textSecondary)
            .padding(.horizontal, 10)
            .frame(height: 28)
            .background(active ? palette.accentSoft : palette.bgElevated, in: Capsule(style: .circular))
        }
        .buttonStyle(.miloPlain)
    }

    private func handleSend(
        session: ChatSession,
        behaviorOverride: String? = nil,
        matchedSlash: [SlashCommandMeta] = [],
        selectedSlashIndex: Int = 0
    ) {
        let currentDraft = draftText
        let trimmed = currentDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || !session.stagedAttachments.isEmpty else { return }
        if store.hasFailedAttachments(session.stagedAttachments) {
            store.showToast(L("有附件上传失败，请点击重试或移除后再发送", "Some attachments failed to upload; retry or remove them before sending"))
            return
        }
        if store.hasUploadingAttachments(session.stagedAttachments) {
            store.showToast(L("附件正在上传中，请等待上传完成后再发送", "Attachments are still uploading; please wait before sending"))
            return
        }
        if trimmed.hasPrefix("/") {
            if let res = store.executeSlashCommand(trimmed, targetSessionId: session.id, viewingProjectOverride: nil, attachments: session.stagedAttachments) {
                draftFlushTask?.cancel()
                draftFlushTask = nil
                draftText = ""
                if res.openModelSheet { showModelPopover = true }
                if res.openScheduleDialog { onOpenScheduleCreate(session.id) }
                if let fb = res.feedback { store.showToast(fb) }
                return
            }
            if !trimmed.contains(" "), dismissedSlashDraft != currentDraft {
                let candidates = matchedSlash.isEmpty ? store.matchSlashCommands(trimmed) : matchedSlash
                if !candidates.isEmpty {
                    let safeIdx = min(max(0, selectedSlashIndex), candidates.count - 1)
                    handlePickSlash(candidates[safeIdx], session: session)
                    return
                }
            }
        }
        let shouldStageSendToTop = !session.isRunning
        let sent = store.sendChatMessage(
            currentDraft,
            attachments: session.stagedAttachments,
            targetSessionId: session.id,
            behavior: behaviorOverride ?? "auto"
        )
        if sent {
            draftFlushTask?.cancel()
            draftFlushTask = nil
            draftText = ""
            if shouldStageSendToTop {
                onUserSentMessage()
            }
        }
    }

    private func handlePickSlash(_ cmd: SlashCommandMeta, session: ChatSession) {
        draftFlushTask?.cancel()
        draftFlushTask = nil
        draftText = ""
        switch cmd.id {
        case .MODEL:
            store.updateComposerDraftText(sessionId: session.id, viewingProjId: nil, text: "")
            showModelPopover = true
        case .SCHEDULE:
            store.updateComposerDraftText(sessionId: session.id, viewingProjId: nil, text: "")
            onOpenScheduleCreate(session.id)
        case .FORK:
            store.updateComposerDraftText(sessionId: session.id, viewingProjId: nil, text: "")
            onOpenForkSheet(session, session.messages.last?.id)
        case .COMPACT, .CLEAR, .NEW, .PLAN, .AGENTS, .FAST:
            if let res = store.executeSlashCommand(cmd.command, targetSessionId: session.id, viewingProjectOverride: nil, attachments: session.stagedAttachments),
               let fb = res.feedback {
                store.showToast(fb)
            }
        }
    }
}

// MARK: - Isolated Message Stream (Decouples scroll position & isNearBottom from composer/header)

private func contextualStarterCards(for project: ProjectItem?) -> [StarterCardItem] {
    guard let project else { return standaloneStarterCards }
    return [
        StarterCardItem(
            id: "p1",
            icon: .CODE,
            title: L("审查改动", "Review changes"),
            prompt: L("请梳理项目 \(project.name)（分支 \(project.branch)）的近期 Diff 与关键边界。", "Please summarize recent diffs and key boundaries in \(project.name) (branch \(project.branch)).")
        ),
        StarterCardItem(
            id: "p2",
            icon: .PLAN,
            title: L("制定计划", "Plan next steps"),
            prompt: L("/plan 针对 \(project.name) 制定下一阶段研发计划与测试验证清单", "/plan Draft the next engineering milestone and verification checklist for \(project.name)")
        ),
        StarterCardItem(
            id: "p3",
            icon: .USERS,
            title: L("多代理排查", "Multi-agent review"),
            prompt: L("/agents 针对 \(project.name) 开启只读调研与交叉审查子代理", "/agents Launch read-only research and cross-review subagents for \(project.name)")
        )
    ]
}

private func fastLineCount(_ text: String) -> Int {
    guard !text.isEmpty else { return 1 }
    var lines = 1
    for byte in text.utf8 where byte == 0x0A {
        lines &+= 1
    }
    return lines
}

private func hasAnyMarkdownTable(_ text: String) -> Bool {
    let utf8 = text.utf8
    guard !utf8.isEmpty else { return false }
    var pipeLines = 0
    var pipesInLine = 0
    for byte in utf8 {
        if byte == 0x0A { // '\n'
            pipesInLine = 0
        } else if byte == UInt8(ascii: "|") {
            pipesInLine &+= 1
            if pipesInLine == 2 {
                pipeLines &+= 1
                if pipeLines >= 2 { return true }
            }
        }
    }
    return false
}

private func combineChatMessage(_ msg: ChatMessage, into hasher: inout Hasher) {
    hasher.combine(msg.id)
    hasher.combine(msg.isUser)
    hasher.combine(msg.text)
    hasher.combine(msg.timestamp)
    hasher.combine(msg.codeSnippet)
    hasher.combine(msg.codeLanguage)
    hasher.combine(msg.modelTag)
    hasher.combine(msg.providerName)
    hasher.combine(msg.modelName)
    hasher.combine(msg.effortLabel)
    hasher.combine(msg.thinkingText)
    hasher.combine(msg.attachments.count)
    for att in msg.attachments {
        hasher.combine(att.id)
        hasher.combine(att.kind.rawValue)
        hasher.combine(att.name)
        hasher.combine(att.uriString)
        hasher.combine(att.remotePath)
        hasher.combine(att.mimeType)
        hasher.combine(att.sizeBytes)
    }
    hasher.combine(msg.processSteps.count)
    for step in msg.processSteps {
        hasher.combine(step.uid)
        hasher.combine(step.title)
        hasher.combine(step.command)
        hasher.combine(step.durationLabel)
        hasher.combine(step.outputLog)
        hasher.combine(step.isWarning)
        hasher.combine(step.status)
        hasher.combine(step.toolKind)
        hasher.combine(step.toolName)
        hasher.combine(step.target)
        hasher.combine(step.argsSummary)
        hasher.combine(step.startedAtMs)
        hasher.combine(step.durationMs)
        hasher.combine(step.afterTextOffset)
    }
    if let app = msg.approvalCard {
        hasher.combine(app.id)
        hasher.combine(app.decision.rawValue)
    }
    if let diff = msg.runDiffCard {
        hasher.combine(diff.summary)
        hasher.combine(diff.files.count)
    }
}

@MainActor
private final class ChatRowItemMemoCache {
    struct ContextKey: Equatable {
        let defaultProvider: String
        let defaultModel: String
        let isReadOnly: Bool
        let canRegenerate: Bool
        let isLastAsst: Bool
        let isMsgStreaming: Bool
        let isMatch: Bool
        let isFocusedMatch: Bool
        let query: String
        let codeWordWrap: Bool
        let fontScale: ChatFontScale
        let isDark: Bool
        let accentHex: String
        let userBubbleHex: String
        let isEditing: Bool
        let effectiveEditDraft: String
        let isProcExpanded: Bool
        let msgExpandedToolGroups: Set<String>
        let msgCollapsedLiveToolGroups: Set<String>
        let isFullThinking: Bool
        let isAllSteps: Bool
        let languageRaw: String
    }

    struct Entry {
        let msg: ChatMessage
        let ctx: ContextKey
        let items: [MiloVirtualRowItem]
    }

    var cachedSessionId: String = ""
    var entries: [String: Entry] = [:]

    func resetIfSessionChanged(_ sessionId: String) {
        if cachedSessionId != sessionId {
            cachedSessionId = sessionId
            entries.removeAll(keepingCapacity: true)
        }
    }

    func pruneIfNeeded(liveIds: Set<String>) {
        if entries.count > liveIds.count + 32 {
            entries = entries.filter { liveIds.contains($0.key) }
        }
    }
}

private struct ChatMessageStreamView: View, Equatable {
    let palette: MiloPalette
    let sessionId: String
    let messages: [ChatMessage]
    let forkedFromLabel: String?
    let isRunning: Bool
    let activeMessageId: String?
    let defaultProvider: String
    let defaultModel: String
    let modelConfig: SessionModelConfig
    let project: ProjectItem?
    let isReadOnly: Bool
    let searchOpen: Bool
    let searchQuery: String
    let activeMatchIndex: Int
    let codeWordWrap: Bool
    let fontScale: ChatFontScale
    let effectiveLanguage: ResolvedLanguage
    let emptyGreetingRefreshSeq: Int
    let editingMsgId: String?
    @Binding var editDraft: String
    let scrollToBottomTrigger: Int
    let chatSendStageUserRowId: String?
    let chatSendStageTrigger: Int

    let onPickStarterPrompt: (String) -> Void
    let onStartEdit: (ChatMessage) -> Void
    let onCancelEdit: () -> Void
    let onCommitEdit: (String) -> Void
    let onCopy: (String, String) -> Void
    let onOpenAttachment: (ComposerAttachment) -> Void
    let onFork: (String) -> Void
    let onRegenerate: (String) -> Void
    let onDelete: (String) -> Void

    @State private var expandedProcessIds: Set<String> = []
    @State private var manuallyCollapsedProcessIds: Set<String> = []
    @State private var expandedToolGroupKeys: Set<String> = []
    @State private var collapsedLiveToolGroupKeys: Set<String> = []
    @State private var fullThinkingIds: Set<String> = []
    @State private var allStepsIds: Set<String> = []
    @State private var searchJumpSeq = 0
    @State private var searchJump: MiloVirtualScrollJump? = nil
    @State private var emptyGreeting: EmptyChatGreeting = MiloEmptyGreetingCatalog.pickForNow()
    @State private var rowMemoCache = ChatRowItemMemoCache()
    @State private var liveUnchunkedAssistantId: String? = nil

    nonisolated static func == (lhs: ChatMessageStreamView, rhs: ChatMessageStreamView) -> Bool {
        if lhs.editingMsgId != nil || rhs.editingMsgId != nil { return false }
        return lhs.palette == rhs.palette
            && lhs.sessionId == rhs.sessionId
            && lhs.messages == rhs.messages
            && lhs.forkedFromLabel == rhs.forkedFromLabel
            && lhs.isRunning == rhs.isRunning
            && lhs.activeMessageId == rhs.activeMessageId
            && lhs.defaultProvider == rhs.defaultProvider
            && lhs.defaultModel == rhs.defaultModel
            && lhs.modelConfig == rhs.modelConfig
            && lhs.project == rhs.project
            && lhs.isReadOnly == rhs.isReadOnly
            && lhs.searchOpen == rhs.searchOpen
            && lhs.searchQuery == rhs.searchQuery
            && lhs.activeMatchIndex == rhs.activeMatchIndex
            && lhs.codeWordWrap == rhs.codeWordWrap
            && lhs.fontScale == rhs.fontScale
            && lhs.effectiveLanguage == rhs.effectiveLanguage
            && lhs.emptyGreetingRefreshSeq == rhs.emptyGreetingRefreshSeq
            && lhs.scrollToBottomTrigger == rhs.scrollToBottomTrigger
            && lhs.chatSendStageUserRowId == rhs.chatSendStageUserRowId
            && lhs.chatSendStageTrigger == rhs.chatSendStageTrigger
    }

    private var matchedIds: [String] {
        let q = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard searchOpen, !q.isEmpty else { return [] }
        return messages.compactMap { msg in
            let hit = msg.text.lowercased().contains(q)
                || (msg.codeSnippet?.lowercased().contains(q) ?? false)
                || msg.attachments.contains { $0.name.lowercased().contains(q) }
            return hit ? msg.id : nil
        }
    }

    private func triggerSearchJump(targetId: String?) {
        guard let targetId else { return }
        searchJumpSeq += 1
        searchJump = MiloVirtualScrollJump(seq: searchJumpSeq, rowId: targetId, anchor: .center, animated: true)
    }

    private func estimateHeight(for msg: ChatMessage) -> CGFloat {
        let lineCount = fastLineCount(msg.text)
        let extraLines = msg.codeSnippet.map { fastLineCount($0) } ?? 0
        let proseLines = max(lineCount, (msg.text.utf8.count / 68) + 1)
        let hasVisibleSteps = !MiloProcessTraceHelper.visibleSteps(msg.processSteps).isEmpty
        let traceHeight: CGFloat = (!msg.isUser && (hasVisibleSteps || !(msg.thinkingText?.isEmpty ?? true))) ? 42 : 0
        let attHeight: CGFloat = msg.attachments.isEmpty ? 0 : 140
        let base: CGFloat = msg.isUser ? 68 : 88
        return min(1800, max(64, base + traceHeight + attHeight + CGFloat(proseLines + extraLines) * 23))
    }

    private func estimateChunkHeight(_ chunkText: String, isFirst: Bool, isLast: Bool, msg: ChatMessage) -> CGFloat {
        let lineCount = fastLineCount(chunkText)
        let proseLines = max(lineCount, (chunkText.utf8.count / 68) + 1)
        let extraLines = isLast ? (msg.codeSnippet.map { fastLineCount($0) } ?? 0) : 0
        let hasVisibleSteps = !MiloProcessTraceHelper.visibleSteps(msg.processSteps).isEmpty
        let headH: CGFloat = isFirst ? (52 + ((hasVisibleSteps || !(msg.thinkingText?.isEmpty ?? true)) ? 42 : 0) + (msg.attachments.isEmpty ? 0 : 140)) : 8
        let tailH: CGFloat = isLast ? 36 : 4
        return min(1200, max(44, headH + tailH + CGFloat(proseLines + extraLines) * 22))
    }

    private func buildRowItems(
        lastAssistantId: String?,
        streamingAssistantId: String?,
        matchIdSet: Set<String>,
        activeMatchId: String?,
        query: String
    ) -> [MiloVirtualRowItem] {
        rowMemoCache.resetIfSessionChanged(sessionId)
        let langRaw = MiloL10n.current.rawValue
        let hasAnyExpandedToolGroups = !expandedToolGroupKeys.isEmpty
        let hasAnyCollapsedLiveToolGroups = !collapsedLiveToolGroupKeys.isEmpty

        var result: [MiloVirtualRowItem] = []
        result.reserveCapacity(messages.count + 16)

        for (msgIdx, msg) in messages.enumerated() {
            let msgId = msg.id
            let isMatch = !query.isEmpty && matchIdSet.contains(msgId)
            let isFocusedMatch = activeMatchId == msgId
            let isMsgStreaming = msgId == streamingAssistantId
            let isLastAsst = msgId == lastAssistantId && !isMsgStreaming
            let canRegenerate = !isReadOnly && AppStore.hasValidPrecedingUserPrompt(in: messages, forAssistantAt: msgIdx)
            let isEditing = editingMsgId == msgId
            let visibleTopSteps = msg.processSteps.isEmpty ? [] : MiloProcessTraceHelper.visibleSteps(msg.processSteps).filter {
                $0.afterTextOffset == nil || ($0.afterTextOffset ?? 0) <= 0
            }
            let isProcExpanded = MiloProcessTraceHelper.resolveEffectiveProcessExpanded(
                isStreaming: isMsgStreaming,
                displayedText: msg.text,
                thinkingRaw: msg.thinkingText ?? "",
                steps: visibleTopSteps,
                manuallyExpanded: expandedProcessIds.contains(msgId),
                manuallyCollapsedLive: manuallyCollapsedProcessIds.contains(msgId)
            )
            let msgExpandedToolGroups: Set<String> = hasAnyExpandedToolGroups
                ? Set(expandedToolGroupKeys.filter { $0.hasPrefix("\(msgId)#") })
                : []
            let msgCollapsedLiveToolGroups: Set<String> = hasAnyCollapsedLiveToolGroups
                ? Set(collapsedLiveToolGroupKeys.filter { $0.hasPrefix("\(msgId)#") })
                : []
            let isFullThinking = fullThinkingIds.contains(msgId)
            let isAllSteps = allStepsIds.contains(msgId)
            let effectiveEditDraft = isEditing ? editDraft : ""

            let ctxKey = ChatRowItemMemoCache.ContextKey(
                defaultProvider: defaultProvider,
                defaultModel: defaultModel,
                isReadOnly: isReadOnly,
                canRegenerate: canRegenerate,
                isLastAsst: isLastAsst,
                isMsgStreaming: isMsgStreaming,
                isMatch: isMatch,
                isFocusedMatch: isFocusedMatch,
                query: query,
                codeWordWrap: codeWordWrap,
                fontScale: fontScale,
                isDark: palette.isDark,
                accentHex: palette.accentHex,
                userBubbleHex: palette.userBubbleHex,
                isEditing: isEditing,
                effectiveEditDraft: effectiveEditDraft,
                isProcExpanded: isProcExpanded,
                msgExpandedToolGroups: msgExpandedToolGroups,
                msgCollapsedLiveToolGroups: msgCollapsedLiveToolGroups,
                isFullThinking: isFullThinking,
                isAllSteps: isAllSteps,
                languageRaw: langRaw
            )

            // O(1) CoW fast-path: skip full message hashing, timeline segmentation, chunk splitting,
            // height estimation, link/media inspection, and AnyView allocation for unchanged rows.
            if !isEditing,
               let cached = rowMemoCache.entries[msgId],
               cached.ctx == ctxKey,
               cached.msg == msg {
                result.append(contentsOf: cached.items)
                continue
            }

            var hasher = Hasher()
            combineChatMessage(msg, into: &hasher)
            hasher.combine(defaultProvider)
            hasher.combine(defaultModel)
            hasher.combine(isReadOnly)
            hasher.combine(canRegenerate)
            hasher.combine(isLastAsst)
            hasher.combine(isMsgStreaming)
            hasher.combine(isMatch)
            hasher.combine(isFocusedMatch)
            hasher.combine(query)
            hasher.combine(codeWordWrap)
            hasher.combine(fontScale.rawValue)
            hasher.combine(palette.isDark)
            hasher.combine(palette.accentHex)
            hasher.combine(palette.userBubbleHex)
            hasher.combine(isEditing)
            hasher.combine(effectiveEditDraft)
            hasher.combine(isProcExpanded)
            hasher.combine(msgExpandedToolGroups)
            hasher.combine(msgCollapsedLiveToolGroups)
            hasher.combine(isFullThinking)
            hasher.combine(isAllSteps)
            hasher.combine(langRaw)
            let baseRevKey = hasher.finalize()

            let hasInlineTools = msg.processSteps.isEmpty
                ? false
                : MiloProcessTraceHelper.buildTimelineSegments(
                    msgId: msgId,
                    text: msg.text,
                    steps: msg.processSteps
                ).hasInlineTools
            let canChunkAssistant = !msg.isUser && !isMsgStreaming && msgId != liveUnchunkedAssistantId
                && !isEditing && !isMatch
                && msg.approvalCard == nil && msg.runDiffCard == nil && !hasInlineTools
            let chunks = canChunkAssistant
                ? MiloMarkdownInspector.splitLongMarkdownForVirtualization(msg.text)
                : [msg.text]

            var builtItems: [MiloVirtualRowItem] = []
            builtItems.reserveCapacity(chunks.count)

            if chunks.count <= 1 {
                let rowBinding = $editDraft
                let row = ChatMessageRowView(
                    msg: msg,
                    defaultProvider: defaultProvider,
                    defaultModel: defaultModel,
                    isReadOnly: isReadOnly,
                    canRegenerate: canRegenerate,
                    isLastAssistant: isLastAsst,
                    isStreaming: isMsgStreaming,
                    highlighted: isMatch,
                    isFocusedMatch: isFocusedMatch,
                    searchHighlightQuery: query.isEmpty ? nil : query,
                    codeWordWrap: codeWordWrap,
                    fontScale: fontScale,
                    isDark: palette.isDark,
                    accentHex: palette.accentHex,
                    userBubbleHex: palette.userBubbleHex,
                    isEditing: isEditing,
                    isProcessExpanded: isProcExpanded,
                    expandedToolGroupKeys: msgExpandedToolGroups,
                    collapsedLiveToolGroupKeys: msgCollapsedLiveToolGroups,
                    showFullThinking: isFullThinking,
                    showAllSteps: isAllSteps,
                    showBottomActions: true,
                    editDraft: rowBinding,
                    onToggleProcess: {
                        if isProcExpanded {
                            expandedProcessIds.remove(msgId)
                            if isMsgStreaming {
                                manuallyCollapsedProcessIds.insert(msgId)
                            }
                        } else {
                            expandedProcessIds.insert(msgId)
                            manuallyCollapsedProcessIds.remove(msgId)
                        }
                    },
                    onToggleToolGroup: { groupKey, _ in
                        if expandedToolGroupKeys.contains(groupKey) {
                            expandedToolGroupKeys.remove(groupKey)
                        } else {
                            expandedToolGroupKeys.insert(groupKey)
                        }
                        collapsedLiveToolGroupKeys.remove(groupKey)
                    },
                    onToggleFullThinking: {
                        if fullThinkingIds.contains(msgId) {
                            fullThinkingIds.remove(msgId)
                        } else {
                            fullThinkingIds.insert(msgId)
                        }
                    },
                    onShowAllSteps: {
                        allStepsIds.insert(msgId)
                    },
                    onStartEdit: { onStartEdit(msg) },
                    onCancelEdit: onCancelEdit,
                    onCommitEdit: { onCommitEdit(msgId) },
                    onCopy: onCopy,
                    onOpenAttachment: onOpenAttachment,
                    onFork: { onFork(msgId) },
                    onRegenerate: { onRegenerate(msgId) },
                    onDelete: { onDelete(msgId) }
                )
                .equatable()

                builtItems.append(
                    MiloVirtualRowItem(
                        id: msgId,
                        revisionKey: baseRevKey,
                        estimatedHeight: estimateHeight(for: msg),
                        // Rows with async-loaded media stay live: a snapshot taken before the thumbnail
                        // loads would keep showing the placeholder while scrolling.
                        canRasterizeWhileScrolling: !isMsgStreaming && !isEditing
                            && msg.attachments.isEmpty
                            && !MiloMarkdownInspector.containsInlineMedia(msg.text),
                        prefersImageRenderer: !isMsgStreaming
                            && !isEditing
                            && msg.attachments.isEmpty
                            && msg.approvalCard == nil
                            && !(isProcExpanded && !msg.processSteps.isEmpty)
                            && codeWordWrap
                            && !hasAnyMarkdownTable(msg.text)
                            && !MiloMarkdownInspector.containsInlineMedia(msg.text)
                            && !MiloMarkdownInspector.containsLinks(msg.text)
                    ) {
                        AnyView(row)
                    }
                )
            } else {
                // Multi-chunk virtual rows for long assistant messages (~450-650pt each):
                // First chunk keeps id == msgId (so search jump & anchors stay exact) and shows header/trace/attachments.
                // Subsequent chunks render pure Markdown slices; final chunk renders extraCodeSnippet + action bar.
                let lastChunkIdx = chunks.count - 1
                let rowBinding = $editDraft
                for (chunkIdx, chunkText) in chunks.enumerated() {
                    let isFirst = (chunkIdx == 0)
                    let isLast = (chunkIdx == lastChunkIdx)
                    let rowId = isFirst ? msgId : "\(msgId)#c\(chunkIdx)"

                    var chunkHasher = Hasher()
                    chunkHasher.combine(baseRevKey)
                    chunkHasher.combine(chunkIdx)
                    chunkHasher.combine(chunks.count)
                    let chunkRevKey = chunkHasher.finalize()

                    if isFirst {
                        var headMsg = msg
                        headMsg.text = chunkText
                        headMsg.codeSnippet = nil
                        let headRow = ChatMessageRowView(
                            msg: headMsg,
                            defaultProvider: defaultProvider,
                            defaultModel: defaultModel,
                            isReadOnly: isReadOnly,
                            canRegenerate: false,
                            isLastAssistant: false,
                            isStreaming: false,
                            highlighted: false,
                            isFocusedMatch: false,
                            searchHighlightQuery: nil,
                            codeWordWrap: codeWordWrap,
                            fontScale: fontScale,
                            isDark: palette.isDark,
                            accentHex: palette.accentHex,
                            userBubbleHex: palette.userBubbleHex,
                            isEditing: false,
                            isProcessExpanded: isProcExpanded,
                            expandedToolGroupKeys: [],
                            collapsedLiveToolGroupKeys: [],
                            showFullThinking: isFullThinking,
                            showAllSteps: isAllSteps,
                            showBottomActions: false,
                            editDraft: rowBinding,
                            onToggleProcess: {
                                if expandedProcessIds.contains(msgId) {
                                    expandedProcessIds.remove(msgId)
                                } else {
                                    expandedProcessIds.insert(msgId)
                                }
                            },
                            onToggleToolGroup: { _, _ in },
                            onToggleFullThinking: {
                                if fullThinkingIds.contains(msgId) {
                                    fullThinkingIds.remove(msgId)
                                } else {
                                    fullThinkingIds.insert(msgId)
                                }
                            },
                            onShowAllSteps: {
                                allStepsIds.insert(msgId)
                            },
                            onStartEdit: { onStartEdit(msg) },
                            onCancelEdit: onCancelEdit,
                            onCommitEdit: { onCommitEdit(msgId) },
                            onCopy: onCopy,
                            onOpenAttachment: onOpenAttachment,
                            onFork: { onFork(msgId) },
                            onRegenerate: { onRegenerate(msgId) },
                            onDelete: { onDelete(msgId) }
                        )
                        .equatable()

                        builtItems.append(
                            MiloVirtualRowItem(
                                id: rowId,
                                revisionKey: chunkRevKey,
                                estimatedHeight: estimateChunkHeight(chunkText, isFirst: true, isLast: false, msg: msg),
                                canRasterizeWhileScrolling: msg.attachments.isEmpty
                                    && !MiloMarkdownInspector.containsInlineMedia(chunkText),
                                prefersImageRenderer: msg.attachments.isEmpty
                                    && msg.approvalCard == nil
                                    && !(isProcExpanded && !msg.processSteps.isEmpty)
                                    && codeWordWrap
                                    && !hasAnyMarkdownTable(chunkText)
                                    && !MiloMarkdownInspector.containsInlineMedia(chunkText)
                                    && !MiloMarkdownInspector.containsLinks(chunkText),
                                spacingAfter: 10
                            ) {
                                AnyView(headRow)
                            }
                        )
                    } else {
                        let contRow = ChatMessageContinuationChunkView(
                            chunkText: chunkText,
                            fullMessageText: AppStore.fullCopyText(for: msg),
                            extraCodeSnippet: isLast ? msg.codeSnippet : nil,
                            extraCodeLanguage: isLast ? msg.codeLanguage : nil,
                            isLastChunk: isLast,
                            isLastAssistant: isLastAsst,
                            isReadOnly: isReadOnly,
                            canRegenerate: canRegenerate,
                            codeWordWrap: codeWordWrap,
                            fontScale: fontScale,
                            isDark: palette.isDark,
                            accentHex: palette.accentHex,
                            onCopy: onCopy,
                            onFork: { onFork(msgId) },
                            onRegenerate: { onRegenerate(msgId) },
                            onDelete: { onDelete(msgId) }
                        )
                        .equatable()

                        builtItems.append(
                            MiloVirtualRowItem(
                                id: rowId,
                                revisionKey: chunkRevKey,
                                estimatedHeight: estimateChunkHeight(chunkText, isFirst: false, isLast: isLast, msg: msg),
                                canRasterizeWhileScrolling: !MiloMarkdownInspector.containsInlineMedia(chunkText),
                                prefersImageRenderer: codeWordWrap
                                    && !hasAnyMarkdownTable(chunkText)
                                    && !MiloMarkdownInspector.containsInlineMedia(chunkText)
                                    && !MiloMarkdownInspector.containsLinks(chunkText),
                                spacingAfter: isLast ? nil : 10
                            ) {
                                AnyView(contRow)
                            }
                        )
                    }
                }
            }

            if !isEditing {
                rowMemoCache.entries[msgId] = ChatRowItemMemoCache.Entry(msg: msg, ctx: ctxKey, items: builtItems)
            }
            result.append(contentsOf: builtItems)
        }
        if rowMemoCache.entries.count > messages.count + 32 {
            rowMemoCache.pruneIfNeeded(liveIds: Set(messages.map(\.id)))
        }
        return result
    }

    var body: some View {
        let lastAssistantId = messages.last(where: { !$0.isUser })?.id
        let streamingAssistantId = MiloProcessTraceHelper.resolveStreamingAssistantId(
            isRunning: isRunning,
            activeMessageId: activeMessageId,
            messages: messages
        )
        let matches = matchedIds
        let matchIdSet = Set(matches)
        let activeMatchId = matches.isEmpty ? nil : matches[min(activeMatchIndex, matches.count - 1)]
        let q = searchOpen ? searchQuery.trimmingCharacters(in: .whitespacesAndNewlines) : ""
        let rowItems = buildRowItems(
            lastAssistantId: lastAssistantId,
            streamingAssistantId: streamingAssistantId,
            matchIdSet: matchIdSet,
            activeMatchId: activeMatchId,
            query: q
        )

        let headerKey: Int? = forkedFromLabel.map { "\($0)|\(MiloL10n.current.rawValue)".hashValue }
        let showTrailingRunner = isRunning && streamingAssistantId == nil
        let footerKey: Int? = showTrailingRunner ? {
            var h = Hasher()
            h.combine(modelConfig.providerName)
            h.combine(modelConfig.modelName)
            h.combine(palette.isDark)
            h.combine(palette.accentHex)
            h.combine(MiloL10n.current.rawValue)
            return h.finalize()
        }() : nil

        let resolvedEmptyGreeting: EmptyChatGreeting = (emptyGreeting.isEnglishUI == effectiveLanguage.isEnglish)
            ? emptyGreeting
            : MiloEmptyGreetingCatalog.pickForNow(isEnglish: effectiveLanguage.isEnglish)

        let emptyKey: Int = {
            var h = Hasher()
            h.combine(project?.id)
            h.combine(project?.name)
            h.combine(project?.workspacePath)
            h.combine(project?.branch)
            h.combine(palette.isDark)
            h.combine(palette.accentHex)
            h.combine(MiloL10n.current.rawValue)
            h.combine(resolvedEmptyGreeting.slot)
            h.combine(resolvedEmptyGreeting.text)
            h.combine(resolvedEmptyGreeting.isEnglishUI)
            return h.finalize()
        }()

        let streamToken: Int = {
            var h = Hasher()
            let targetMsg = streamingAssistantId.flatMap { sid in messages.last(where: { $0.id == sid }) } ?? messages.last
            h.combine(targetMsg?.id)
            h.combine(targetMsg?.text.utf8.count ?? 0)
            h.combine(targetMsg?.thinkingText?.utf8.count ?? 0)
            h.combine(targetMsg?.processSteps.count ?? 0)
            if let lastStep = targetMsg?.processSteps.last {
                h.combine(lastStep.uid)
                h.combine(lastStep.status)
                h.combine(lastStep.durationLabel)
                h.combine(lastStep.durationMs)
                h.combine(lastStep.target)
                h.combine(lastStep.argsSummary)
            }
            return h.finalize()
        }()

        let headerBuilder: (@MainActor () -> AnyView)? = forkedFromLabel.map { label in
            { @MainActor in
                AnyView(
                    Text(MiloL10n.localize(label))
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .padding(.horizontal, 12)
                        .frame(height: 26)
                        .background(palette.bgElevated, in: Capsule(style: .circular))
                        .frame(maxWidth: .infinity, alignment: .center)
                )
            }
        }
        let footerBuilder: (@MainActor () -> AnyView)? = showTrailingRunner ? { @MainActor in
            AnyView(
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        ProviderLogoView(provider: modelConfig.providerName, size: 16)
                        Text(modelConfig.modelName)
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                    }
                    MiloLiveStreamingStatusView(
                        label: L("正在推理并执行任务…", "Reasoning and executing task…"),
                        fontSize: MiloTypography.base
                    )
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            )
        } : nil
        let emptyBuilder: (@MainActor () -> AnyView) = { @MainActor in
            AnyView(emptyStarterHero(greeting: resolvedEmptyGreeting))
        }

        let turnAnchors = MiloAnchoredStreamScrollMath.resolveTurnAnchorCandidates(
            items: messages.map { MiloAnchoredStreamScrollMath.TimelineDescriptor(id: $0.id, isUser: $0.isUser) },
            mode: .chat
        )

        MiloVirtualizedScrollView(
            scopeKey: sessionId,
            items: rowItems,
            maxContentWidth: 820,
            horizontalPadding: 28,
            topPadding: 26,
            bottomPadding: 30,
            rowSpacing: 22,
            keepMountedRowId: editingMsgId,
            headerRevisionKey: headerKey,
            footerRevisionKey: footerKey,
            emptyRevisionKey: emptyKey,
            newMessageScrollToken: messages.count,
            streamPinToken: streamToken,
            isStreamingPinEnabled: isRunning && !searchOpen,
            streamAnchorUserRowId: turnAnchors.userId,
            streamAnchorReplyRowId: turnAnchors.replyId,
            chatSendStageUserRowId: searchOpen ? nil : chatSendStageUserRowId,
            chatSendStageTrigger: chatSendStageTrigger,
            scrollToBottomTrigger: scrollToBottomTrigger,
            showsScrollToBottomButton: true,
            jumpRequest: searchJump,
            headerView: headerBuilder,
            footerView: footerBuilder,
            emptyView: emptyBuilder
        )
        .clipped()
        .onAppear {
            if messages.isEmpty {
                rollEmptyGreeting()
            }
        }
        .onChange(of: sessionId) { _, _ in
            expandedProcessIds.removeAll()
            manuallyCollapsedProcessIds.removeAll()
            liveUnchunkedAssistantId = nil
            searchJump = nil
            if messages.isEmpty {
                rollEmptyGreeting()
            }
        }
        .onChange(of: isRunning) { _, runningNow in
            if runningNow {
                let targetId = activeMessageId ?? messages.last(where: { !$0.isUser })?.id
                if let targetId {
                    liveUnchunkedAssistantId = targetId
                }
            }
        }
        .onChange(of: activeMessageId) { _, nextActiveId in
            if isRunning, let nextActiveId {
                liveUnchunkedAssistantId = nextActiveId
            }
        }
        .onChange(of: messages.isEmpty) { _, isEmptyNow in
            if isEmptyNow {
                rollEmptyGreeting()
            }
        }
        .onChange(of: emptyGreetingRefreshSeq) { _, _ in
            if messages.isEmpty {
                rollEmptyGreeting()
            }
        }
        .onChange(of: effectiveLanguage) { _, newLang in
            emptyGreeting = MiloEmptyGreetingCatalog.pickForNow(
                isEnglish: newLang.isEnglish,
                excluding: emptyGreeting.text
            )
        }
        .onChange(of: activeMatchIndex) { _, _ in
            triggerSearchJump(targetId: activeMatchId)
        }
        .onChange(of: searchQuery) { _, _ in
            triggerSearchJump(targetId: activeMatchId)
        }
        .onChange(of: searchOpen) { _, open in
            if open {
                triggerSearchJump(targetId: activeMatchId)
            }
        }
    }

    private func rollEmptyGreeting() {
        emptyGreeting = MiloEmptyGreetingCatalog.pickForNow(
            isEnglish: effectiveLanguage.isEnglish,
            excluding: emptyGreeting.text
        )
    }

    @ViewBuilder
    private func emptyStarterHero(greeting: EmptyChatGreeting) -> some View {
        let cards = contextualStarterCards(for: project)
        let cardFill = palette.isDark ? palette.bgSurface : palette.bgPrimary
        VStack(spacing: 24) {
            VStack(spacing: 12) {
                MiloBrandEmblemView(size: 50, framed: true)
                    .padding(.bottom, 2)
                ChatPoeticGreetingTextView(greeting: greeting)
                    .id(greeting.text)
                if let project {
                    let label = [project.name, project.branch].filter { !$0.isEmpty }.joined(separator: " · ")
                    Text(label)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .help(project.workspacePath)
                        .accessibilityHint(Text(project.workspacePath))
                }
            }

            ViewThatFits(in: .horizontal) {
                HStack(alignment: .top, spacing: 12) {
                    ForEach(cards) { card in
                        starterCardButton(card: card, fill: cardFill)
                            .frame(minWidth: 168, maxWidth: .infinity)
                    }
                }
                VStack(spacing: 10) {
                    ForEach(cards) { card in
                        Button { onPickStarterPrompt(card.prompt) } label: {
                            HStack(spacing: 10) {
                                AppIconView(name: card.icon, size: 15, color: palette.textSecondary)
                                Text(card.title)
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                                    .multilineTextAlignment(.leading)
                            }
                            .padding(.horizontal, 14)
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .background(cardFill, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: 740)
        .padding(.vertical, 20)
    }

    private func starterCardButton(card: StarterCardItem, fill: Color) -> some View {
        Button {
            onPickStarterPrompt(card.prompt)
        } label: {
            VStack(alignment: .leading, spacing: 10) {
                AppIconView(name: card.icon, size: 17, color: palette.accent)
                Text(card.title)
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(palette.textPrimary)
                    .multilineTextAlignment(.leading)
                    .lineSpacing(3)
                    .lineLimit(3)
            }
            .padding(16)
            .frame(maxWidth: .infinity, minHeight: 92, alignment: .topLeading)
            .background(fill, in: RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular))
            .overlay(RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular).stroke(palette.border, lineWidth: 1))
            .miloShadow(.card, isDark: palette.isDark)
        }
        .buttonStyle(.miloPlain)
    }
}

private struct ChatPoeticGreetingTextView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let greeting: EmptyChatGreeting
    @State private var appeared = false

    var body: some View {
        Text(greeting.text)
            .font(.system(size: greeting.isLatinText ? 24 : MiloTypography.hero, weight: .medium))
            .tracking(greeting.isLatinText ? -0.2 : 1.1)
            .foregroundStyle(palette.textPrimary)
            .multilineTextAlignment(.center)
            .lineSpacing(5)
            .frame(maxWidth: 620)
            .opacity(reduceMotion || appeared ? 1.0 : 0.0)
            .offset(y: reduceMotion || appeared ? 0 : 6)
            .onAppear {
                guard !reduceMotion else {
                    appeared = true
                    return
                }
                appeared = false
                withAnimation(MiloMotion.greeting) {
                    appeared = true
                }
            }
    }
}

// MARK: - Isolated Message Row (Hover-isolated Equatable display -> zero Markdown re-evaluation)

private struct ChatMessageHoverShell<Content: View, Actions: View>: View {
    let alignment: HorizontalAlignment
    let maxWidthAlignment: Alignment
    let paddingAmount: CGFloat
    let highlightBackground: Color
    @ViewBuilder let content: (_ selectionArmed: Bool) -> Content
    @ViewBuilder let actions: (_ isHovered: Bool) -> Actions

    @State private var isHovered = false
    @State private var selectionArmed = false

    init(
        alignment: HorizontalAlignment,
        maxWidthAlignment: Alignment,
        paddingAmount: CGFloat = 0,
        highlightBackground: Color = .clear,
        @ViewBuilder content: @escaping (_ selectionArmed: Bool) -> Content,
        @ViewBuilder actions: @escaping (_ isHovered: Bool) -> Actions
    ) {
        self.alignment = alignment
        self.maxWidthAlignment = maxWidthAlignment
        self.paddingAmount = paddingAmount
        self.highlightBackground = highlightBackground
        self.content = content
        self.actions = actions
    }

    var body: some View {
        VStack(alignment: alignment, spacing: alignment == .trailing ? 5 : 8) {
            content(selectionArmed)
            actions(isHovered)
        }
        .padding(paddingAmount)
        .background(highlightBackground, in: RoundedRectangle(cornerRadius: 16, style: .circular))
        .frame(maxWidth: .infinity, alignment: maxWidthAlignment)
        .contentShape(Rectangle())
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if hovering && !selectionArmed { selectionArmed = true }
            if isHovered != hovering { isHovered = hovering }
        }
    }
}

private struct ChatMessageRowView: View, Equatable {
    @Environment(\.miloPalette) private var palette
    let msg: ChatMessage
    let defaultProvider: String
    let defaultModel: String
    let isReadOnly: Bool
    let canRegenerate: Bool
    let isLastAssistant: Bool
    let isStreaming: Bool
    let highlighted: Bool
    let isFocusedMatch: Bool
    let searchHighlightQuery: String?
    let codeWordWrap: Bool
    let fontScale: ChatFontScale
    let isDark: Bool
    let accentHex: String
    let userBubbleHex: String
    let isEditing: Bool
    let isProcessExpanded: Bool
    let expandedToolGroupKeys: Set<String>
    let collapsedLiveToolGroupKeys: Set<String>
    let showFullThinking: Bool
    let showAllSteps: Bool
    let showBottomActions: Bool
    @Binding var editDraft: String
    let onToggleProcess: () -> Void
    let onToggleToolGroup: (String, Bool) -> Void
    let onToggleFullThinking: () -> Void
    let onShowAllSteps: () -> Void
    let onStartEdit: () -> Void
    let onCancelEdit: () -> Void
    let onCommitEdit: () -> Void
    let onCopy: (String, String) -> Void
    let onOpenAttachment: (ComposerAttachment) -> Void
    let onFork: () -> Void
    let onRegenerate: () -> Void
    let onDelete: () -> Void

    nonisolated static func == (lhs: ChatMessageRowView, rhs: ChatMessageRowView) -> Bool {
        if lhs.isEditing || rhs.isEditing { return false }
        return lhs.msg == rhs.msg
            && lhs.defaultProvider == rhs.defaultProvider
            && lhs.defaultModel == rhs.defaultModel
            && lhs.isReadOnly == rhs.isReadOnly
            && lhs.canRegenerate == rhs.canRegenerate
            && lhs.isLastAssistant == rhs.isLastAssistant
            && lhs.isStreaming == rhs.isStreaming
            && lhs.highlighted == rhs.highlighted
            && lhs.isFocusedMatch == rhs.isFocusedMatch
            && lhs.searchHighlightQuery == rhs.searchHighlightQuery
            && lhs.codeWordWrap == rhs.codeWordWrap
            && lhs.fontScale == rhs.fontScale
            && lhs.isDark == rhs.isDark
            && lhs.accentHex == rhs.accentHex
            && lhs.userBubbleHex == rhs.userBubbleHex
            && lhs.isProcessExpanded == rhs.isProcessExpanded
            && lhs.expandedToolGroupKeys == rhs.expandedToolGroupKeys
            && lhs.collapsedLiveToolGroupKeys == rhs.collapsedLiveToolGroupKeys
            && lhs.showFullThinking == rhs.showFullThinking
            && lhs.showAllSteps == rhs.showAllSteps
            && lhs.showBottomActions == rhs.showBottomActions
    }

    var body: some View {
        if msg.isUser && isEditing {
            ChatInlineMessageEditorView(
                msg: msg,
                fontScale: fontScale,
                editDraft: $editDraft,
                onOpenAttachment: onOpenAttachment,
                onCancelEdit: onCancelEdit,
                onCommitEdit: onCommitEdit
            )
        } else {
            if msg.isUser {
                ChatMessageHoverShell(
                    alignment: .trailing,
                    maxWidthAlignment: .trailing
                ) { selectionArmed in
                    ChatMessageDisplayView(
                        msg: msg,
                        defaultProvider: defaultProvider,
                        defaultModel: defaultModel,
                        isStreaming: isStreaming,
                        highlighted: highlighted,
                        isFocusedMatch: isFocusedMatch,
                        searchHighlightQuery: searchHighlightQuery,
                        codeWordWrap: codeWordWrap,
                        fontScale: fontScale,
                        isDark: isDark,
                        accentHex: accentHex,
                        userBubbleHex: userBubbleHex,
                        isProcessExpanded: isProcessExpanded,
                        expandedToolGroupKeys: expandedToolGroupKeys,
                        collapsedLiveToolGroupKeys: collapsedLiveToolGroupKeys,
                        showFullThinking: showFullThinking,
                        showAllSteps: showAllSteps,
                        selectionEnabled: selectionArmed,
                        onToggleProcess: onToggleProcess,
                        onToggleToolGroup: onToggleToolGroup,
                        onToggleFullThinking: onToggleFullThinking,
                        onShowAllSteps: onShowAllSteps,
                        onCopy: onCopy,
                        onOpenAttachment: onOpenAttachment
                    )
                    .equatable()
                } actions: { isHovered in
                    if isHovered {
                        HStack(spacing: 2) {
                            if !isReadOnly {
                                GhostMsgIconButton(icon: .EDIT, helpText: L("编辑并重发", "Edit & Resend"), action: onStartEdit)
                            }
                            GhostMsgIconButton(icon: .COPY, helpText: L("复制消息", "Copy Message")) {
                                onCopy(msg.text, L("已复制消息", "Message copied"))
                            }
                            GhostMsgIconButton(icon: .FORK, helpText: L("从此处分叉", "Fork From Here"), action: onFork)
                            if !isReadOnly {
                                GhostMsgIconButton(icon: .TRASH, helpText: L("删除此消息", "Delete Message"), action: onDelete)
                            }
                        }
                    } else {
                        Color.clear.frame(height: 28)
                    }
                }
            } else {
                ChatMessageHoverShell(
                    alignment: .leading,
                    maxWidthAlignment: .leading,
                    paddingAmount: highlighted ? 14 : 2,
                    highlightBackground: isFocusedMatch ? palette.warningSoft : (highlighted ? palette.accentSoft : Color.clear)
                ) { selectionArmed in
                    ChatMessageDisplayView(
                        msg: msg,
                        defaultProvider: defaultProvider,
                        defaultModel: defaultModel,
                        isStreaming: isStreaming,
                        highlighted: highlighted,
                        isFocusedMatch: isFocusedMatch,
                        searchHighlightQuery: searchHighlightQuery,
                        codeWordWrap: codeWordWrap,
                        fontScale: fontScale,
                        isDark: isDark,
                        accentHex: accentHex,
                        userBubbleHex: userBubbleHex,
                        isProcessExpanded: isProcessExpanded,
                        expandedToolGroupKeys: expandedToolGroupKeys,
                        collapsedLiveToolGroupKeys: collapsedLiveToolGroupKeys,
                        showFullThinking: showFullThinking,
                        showAllSteps: showAllSteps,
                        selectionEnabled: selectionArmed,
                        onToggleProcess: onToggleProcess,
                        onToggleToolGroup: onToggleToolGroup,
                        onToggleFullThinking: onToggleFullThinking,
                        onShowAllSteps: onShowAllSteps,
                        onCopy: onCopy,
                        onOpenAttachment: onOpenAttachment
                    )
                    .equatable()
                } actions: { isHovered in
                    if showBottomActions {
                        if isHovered || isLastAssistant || isStreaming {
                            HStack(spacing: 2) {
                                GhostMsgIconButton(icon: .COPY, helpText: L("复制回复", "Copy Reply")) {
                                    onCopy(AppStore.fullCopyText(for: msg), L("已复制回复", "Reply copied"))
                                }
                                if !isReadOnly && canRegenerate {
                                    GhostMsgIconButton(icon: .REFRESH, helpText: L("重新生成", "Regenerate"), action: onRegenerate)
                                }
                                GhostMsgIconButton(icon: .FORK, helpText: L("从此处分叉", "Fork From Here"), action: onFork)
                                if !isReadOnly {
                                    GhostMsgIconButton(icon: .TRASH, helpText: L("删除此消息", "Delete Message"), action: onDelete)
                                }
                            }
                            .opacity(isHovered ? 1 : 0.52)
                            .modifier(MiloPostStreamRevealModifier(isStreaming: isStreaming))
                        } else {
                            Color.clear.frame(height: 28)
                        }
                    }
                }
            }
        }
    }
}

private struct ChatMessageContinuationChunkView: View, Equatable {
    @Environment(\.miloPalette) private var palette
    let chunkText: String
    let fullMessageText: String
    let extraCodeSnippet: String?
    let extraCodeLanguage: String?
    let isLastChunk: Bool
    let isLastAssistant: Bool
    let isReadOnly: Bool
    let canRegenerate: Bool
    let codeWordWrap: Bool
    let fontScale: ChatFontScale
    let isDark: Bool
    let accentHex: String
    let onCopy: (String, String) -> Void
    let onFork: () -> Void
    let onRegenerate: () -> Void
    let onDelete: () -> Void

    nonisolated static func == (lhs: ChatMessageContinuationChunkView, rhs: ChatMessageContinuationChunkView) -> Bool {
        lhs.chunkText == rhs.chunkText
            && lhs.extraCodeSnippet == rhs.extraCodeSnippet
            && lhs.extraCodeLanguage == rhs.extraCodeLanguage
            && lhs.isLastChunk == rhs.isLastChunk
            && lhs.isLastAssistant == rhs.isLastAssistant
            && lhs.isReadOnly == rhs.isReadOnly
            && lhs.canRegenerate == rhs.canRegenerate
            && lhs.codeWordWrap == rhs.codeWordWrap
            && lhs.fontScale == rhs.fontScale
            && lhs.isDark == rhs.isDark
            && lhs.accentHex == rhs.accentHex
    }

    var body: some View {
        ChatMessageHoverShell(
            alignment: .leading,
            maxWidthAlignment: .leading,
            paddingAmount: 2,
            highlightBackground: Color.clear
        ) { selectionArmed in
            MarkdownContentView(
                text: chunkText,
                extraCodeSnippet: extraCodeSnippet,
                extraCodeLanguage: extraCodeLanguage,
                codeWordWrap: codeWordWrap,
                fontScale: fontScale,
                accentHex: palette.accentHex,
                isDark: palette.isDark,
                selectionEnabled: selectionArmed
            ) { copiedCode in
                onCopy(copiedCode, L("已复制代码", "Code copied"))
            }
            .equatable()
        } actions: { isHovered in
            if isLastChunk {
                HStack(spacing: 2) {
                    GhostMsgIconButton(icon: .COPY, helpText: L("复制回复", "Copy Reply")) {
                        onCopy(fullMessageText, L("已复制回复", "Reply copied"))
                    }
                    if !isReadOnly && canRegenerate {
                        GhostMsgIconButton(icon: .REFRESH, helpText: L("重新生成", "Regenerate"), action: onRegenerate)
                    }
                    GhostMsgIconButton(icon: .FORK, helpText: L("从此处分叉", "Fork From Here"), action: onFork)
                    if !isReadOnly {
                        GhostMsgIconButton(icon: .TRASH, helpText: L("删除此消息", "Delete Message"), action: onDelete)
                    }
                }
                .opacity(isHovered ? 1 : (isLastAssistant ? 0.52 : 0.42))
            }
        }
    }
}

private struct ChatMessageDisplayView: View, Equatable {
    @Environment(\.miloPalette) private var palette
    let msg: ChatMessage
    let defaultProvider: String
    let defaultModel: String
    let isStreaming: Bool
    let highlighted: Bool
    let isFocusedMatch: Bool
    let searchHighlightQuery: String?
    let codeWordWrap: Bool
    let fontScale: ChatFontScale
    let isDark: Bool
    let accentHex: String
    let userBubbleHex: String
    let isProcessExpanded: Bool
    let expandedToolGroupKeys: Set<String>
    let collapsedLiveToolGroupKeys: Set<String>
    let showFullThinking: Bool
    let showAllSteps: Bool
    let selectionEnabled: Bool
    let onToggleProcess: () -> Void
    let onToggleToolGroup: (String, Bool) -> Void
    let onToggleFullThinking: () -> Void
    let onShowAllSteps: () -> Void
    let onCopy: (String, String) -> Void
    let onOpenAttachment: (ComposerAttachment) -> Void

    nonisolated static func == (lhs: ChatMessageDisplayView, rhs: ChatMessageDisplayView) -> Bool {
        lhs.msg == rhs.msg
            && lhs.defaultProvider == rhs.defaultProvider
            && lhs.defaultModel == rhs.defaultModel
            && lhs.isStreaming == rhs.isStreaming
            && lhs.highlighted == rhs.highlighted
            && lhs.isFocusedMatch == rhs.isFocusedMatch
            && lhs.searchHighlightQuery == rhs.searchHighlightQuery
            && lhs.codeWordWrap == rhs.codeWordWrap
            && lhs.fontScale == rhs.fontScale
            && lhs.isDark == rhs.isDark
            && lhs.accentHex == rhs.accentHex
            && lhs.userBubbleHex == rhs.userBubbleHex
            && lhs.isProcessExpanded == rhs.isProcessExpanded
            && lhs.expandedToolGroupKeys == rhs.expandedToolGroupKeys
            && lhs.collapsedLiveToolGroupKeys == rhs.collapsedLiveToolGroupKeys
            && lhs.showFullThinking == rhs.showFullThinking
            && lhs.showAllSteps == rhs.showAllSteps
            && lhs.selectionEnabled == rhs.selectionEnabled
    }

    var body: some View {
        if msg.isUser {
            let hideEmptyUserBubble = !msg.attachments.isEmpty && msg.text.allSatisfy(\.isWhitespace)
            VStack(alignment: .trailing, spacing: 6) {
                if !msg.attachments.isEmpty {
                    ChatAttachmentsGalleryStrip(
                        attachments: msg.attachments,
                        alignTrailing: true,
                        onOpenAttachment: onOpenAttachment
                    )
                }

                if !hideEmptyUserBubble {
                    let needsOutline = MiloColorMath.bubbleNeedsContrastOutline(
                        bubbleHex: palette.userBubbleHex,
                        canvasHex: palette.bgChatHex
                    )
                    MarkdownContentView(
                        text: msg.text,
                        highlightQuery: searchHighlightQuery,
                        codeWordWrap: codeWordWrap,
                        fontScale: fontScale,
                        textColorOverride: palette.userBubbleText,
                        accentOverride: palette.userBubbleText,
                        accentHex: palette.userBubbleHex,
                        isDark: palette.isDark,
                        selectionEnabled: selectionEnabled
                    )
                    .equatable()
                    .padding(.horizontal, 16)
                    .padding(.vertical, 11)
                    .background(palette.userBubble, in: RoundedRectangle(cornerRadius: 18, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: 18, style: .circular)
                            .stroke(
                                isFocusedMatch ? palette.warning : (highlighted ? palette.accent : ((needsOutline || palette.isDark) ? palette.border : Color.clear)),
                                lineWidth: (highlighted || isFocusedMatch) ? 1.8 : 1
                            )
                    )
                    .frame(maxWidth: 620, alignment: .trailing)
                }
            }
        } else {
            let prov = msg.providerName ?? defaultProvider
            let mName = msg.modelName ?? defaultModel
            let rawEffort = msg.effortLabel?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let displayEffort: String? = rawEffort.isEmpty
                ? nil
                : (ReasoningEffort(rawValue: rawEffort.uppercased()).map { SeedData.effortLabel(for: $0, provider: prov) } ?? rawEffort)
            let trimmedText = msg.text.trimmingCharacters(in: .whitespacesAndNewlines)
            let hasCodeSnippet = !(msg.codeSnippet?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
            let trimmedThinking = msg.thinkingText?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let hasThinking = !trimmedThinking.isEmpty
            let timelinePlan = MiloProcessTraceHelper.buildTimelineSegments(
                msgId: msg.id,
                text: msg.text,
                steps: msg.processSteps
            )
            let topTraceSteps = timelinePlan.legacyTopSteps
            let showProcessTrace = timelinePlan.hasInlineTools
                ? (hasThinking || !topTraceSteps.isEmpty)
                : ((isStreaming && trimmedText.isEmpty) || hasThinking || !topTraceSteps.isEmpty)
            let midTextStepsRunning = timelinePlan.hasInlineTools && timelinePlan.segments.contains { seg in
                if case .toolGroup(_, let groupSteps) = seg {
                    return groupSteps.contains { MiloProcessTraceHelper.effectiveStepStatus($0, parentIsStreaming: true) == "running" }
                }
                return false
            }
            let topHasRunningStep = topTraceSteps.contains {
                MiloProcessTraceHelper.effectiveStepStatus($0, parentIsStreaming: true) == "running"
            }
            let topTraceStreaming = isStreaming && !midTextStepsRunning && (trimmedText.isEmpty || topHasRunningStep)
            let bottomHint = MiloProcessTraceHelper.resolveBottomStreamingHint(
                isStreaming: isStreaming,
                displayedText: msg.text,
                thinkingRaw: trimmedThinking,
                steps: msg.processSteps,
                hasInlineTools: timelinePlan.hasInlineTools
            )

            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 7) {
                    ProviderLogoView(provider: prov, size: 15)
                    Text(mName)
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    if let effort = displayEffort, !effort.isEmpty {
                        Text(L("思考 · \(effort)", "Thinking · \(effort)"))
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .padding(.horizontal, 7)
                            .frame(height: 20)
                            .background(palette.bgElevated, in: Capsule(style: .circular))
                    }
                }

                if showProcessTrace {
                    ChatProcessTraceCardView(
                        msgId: msg.id,
                        isStreaming: topTraceStreaming,
                        msgText: msg.text,
                        trimmedThinking: trimmedThinking,
                        steps: topTraceSteps,
                        isProcessExpanded: isProcessExpanded,
                        showFullThinking: showFullThinking,
                        showAllSteps: showAllSteps,
                        selectionEnabled: selectionEnabled,
                        onToggleProcess: onToggleProcess,
                        onToggleFullThinking: onToggleFullThinking,
                        onShowAllSteps: onShowAllSteps
                    )
                }

                if !msg.attachments.isEmpty {
                    ChatAttachmentsGalleryStrip(
                        attachments: msg.attachments,
                        alignTrailing: false,
                        onOpenAttachment: onOpenAttachment
                    )
                }

                if timelinePlan.hasInlineTools {
                    let lastTextSegId: String? = timelinePlan.segments.reversed().compactMap { seg in
                        if case .textChunk(let id, _) = seg { return id }
                        return nil
                    }.first

                    ForEach(timelinePlan.segments) { seg in
                        switch seg {
                        case .textChunk(let chunkId, let chunkText):
                            let attachSnippet = (chunkId == lastTextSegId)
                            MarkdownContentView(
                                text: chunkText,
                                extraCodeSnippet: attachSnippet ? msg.codeSnippet : nil,
                                extraCodeLanguage: attachSnippet ? msg.codeLanguage : nil,
                                highlightQuery: searchHighlightQuery,
                                codeWordWrap: codeWordWrap,
                                fontScale: fontScale,
                                accentHex: palette.accentHex,
                                isDark: palette.isDark,
                                selectionEnabled: selectionEnabled,
                                isStreaming: isStreaming && attachSnippet,
                                streamId: attachSnippet ? "chat:\(msg.id):\(chunkId)" : nil
                            ) { copiedCode in
                                onCopy(copiedCode, L("已复制代码", "Code copied"))
                            }
                            .equatable()

                        case .toolGroup(let groupKey, let groupSteps):
                            let isLiveGroup = isStreaming && groupSteps.contains {
                                MiloProcessTraceHelper.effectiveStepStatus($0, parentIsStreaming: true) == "running"
                            }
                            let isGroupExpanded = expandedToolGroupKeys.contains(groupKey)
                            MiloInlineToolGroupCardView(
                                groupKey: groupKey,
                                steps: groupSteps,
                                parentIsStreaming: isStreaming,
                                isExpanded: isGroupExpanded,
                                selectionEnabled: selectionEnabled
                            ) {
                                onToggleToolGroup(groupKey, isLiveGroup)
                            }
                        }
                    }

                    if lastTextSegId == nil && hasCodeSnippet {
                        MarkdownContentView(
                            text: "",
                            extraCodeSnippet: msg.codeSnippet,
                            extraCodeLanguage: msg.codeLanguage,
                            highlightQuery: searchHighlightQuery,
                            codeWordWrap: codeWordWrap,
                            fontScale: fontScale,
                            accentHex: palette.accentHex,
                            isDark: palette.isDark,
                            selectionEnabled: selectionEnabled
                        ) { copiedCode in
                            onCopy(copiedCode, L("已复制代码", "Code copied"))
                        }
                        .equatable()
                    }

                    if let hint = bottomHint {
                        MiloLiveStreamingStatusView(
                            label: hint,
                            fontSize: MiloTypography.sm
                        )
                        .padding(.top, 2)
                    }
                } else if trimmedText.isEmpty && !hasCodeSnippet && isStreaming {
                    if let hint = bottomHint {
                        MiloLiveStreamingStatusView(
                            label: hint,
                            fontSize: MiloTypography.base
                        )
                        .padding(.vertical, 2)
                    }
                } else if !trimmedText.isEmpty || hasCodeSnippet || msg.attachments.isEmpty {
                    MarkdownContentView(
                        text: msg.text,
                        extraCodeSnippet: msg.codeSnippet,
                        extraCodeLanguage: msg.codeLanguage,
                        highlightQuery: searchHighlightQuery,
                        codeWordWrap: codeWordWrap,
                        fontScale: fontScale,
                        accentHex: palette.accentHex,
                        isDark: palette.isDark,
                        selectionEnabled: selectionEnabled,
                        isStreaming: isStreaming,
                        streamId: "chat:\(msg.id)"
                    ) { copiedCode in
                        onCopy(copiedCode, L("已复制代码", "Code copied"))
                    }
                    .equatable()

                    if let hint = bottomHint {
                        MiloLiveStreamingStatusView(
                            label: hint,
                            fontSize: MiloTypography.sm
                        )
                        .padding(.top, 2)
                    }
                }

                if let app = msg.approvalCard {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 6) {
                            Text(L("权限审批", "Permission Approval"))
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.warning)
                            Text(MiloL10n.localize(app.riskLabel))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                            Spacer()
                            Text(app.decision == .APPROVED ? L("已批准", "Approved") : (app.decision == .REJECTED ? L("已拒绝", "Rejected") : L("待确认", "Pending")))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(app.decision == .APPROVED ? palette.success : (app.decision == .REJECTED ? palette.danger : palette.warning))
                        }
                        Text(MiloL10n.localize(app.title))
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                        if !app.commandPreview.isEmpty {
                            Text(app.commandPreview)
                                .font(.system(size: MiloTypography.mono, design: .monospaced))
                                .foregroundStyle(palette.textSecondary)
                                .lineLimit(4)
                                .textSelection(.enabled)
                        }
                        if app.decision == .PENDING {
                            ChatApprovalButtons(cardId: app.id)
                                .id(app.id)
                        }
                    }
                    .padding(12)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular).stroke(palette.border, lineWidth: 1))
                }

                if let diff = msg.runDiffCard {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 6) {
                            Text(L("代码变更摘要", "Code Changes Summary"))
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.accent)
                            Spacer()
                            Text(L("\(diff.files.count) 个文件", diff.files.count == 1 ? "1 file" : "\(diff.files.count) files"))
                                .font(.system(size: MiloTypography.xs).monospacedDigit())
                                .foregroundStyle(palette.textMuted)
                        }
                        if !diff.summary.isEmpty {
                            Text(diff.summary)
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textPrimary)
                        }
                        ForEach(diff.files.prefix(6)) { file in
                            HStack(spacing: 6) {
                                Text(file.path)
                                    .font(.system(size: MiloTypography.xs, design: .monospaced))
                                    .foregroundStyle(palette.textSecondary)
                                    .lineLimit(1)
                                Spacer()
                                Text("+\(file.additions)")
                                    .font(.system(size: MiloTypography.xs, design: .monospaced).monospacedDigit())
                                    .foregroundStyle(palette.success)
                                Text("-\(file.deletions)")
                                    .font(.system(size: MiloTypography.xs, design: .monospaced).monospacedDigit())
                                    .foregroundStyle(palette.danger)
                            }
                        }
                    }
                    .padding(12)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular).stroke(palette.border, lineWidth: 1))
                }
            }
        }
    }
}

private struct ChatInlineMessageEditorView: View {
    @Environment(\.miloPalette) private var palette
    let msg: ChatMessage
    let fontScale: ChatFontScale
    @Binding var editDraft: String
    let onOpenAttachment: (ComposerAttachment) -> Void
    let onCancelEdit: () -> Void
    let onCommitEdit: () -> Void

    @FocusState private var isFocused: Bool

    private var canCommit: Bool {
        let trimmed = editDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        let original = msg.text.trimmingCharacters(in: .whitespacesAndNewlines)
        return !trimmed.isEmpty && trimmed != original
    }

    var body: some View {
        VStack(alignment: .trailing, spacing: 8) {
            if !msg.attachments.isEmpty {
                ChatAttachmentsGalleryStrip(
                    attachments: msg.attachments,
                    alignTrailing: true,
                    onOpenAttachment: onOpenAttachment
                )
            }
            VStack(alignment: .trailing, spacing: 8) {
                TextField(L("编辑消息…", "Edit message…"), text: $editDraft, axis: .vertical)
                    .textFieldStyle(.plain)
                    .focused($isFocused)
                    .font(.system(size: MiloTypography.chat(fontScale)))
                    .padding(12)
                    .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 12, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
                    .onKeyPress(.escape) {
                        if (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() == true {
                            return .ignored
                        }
                        onCancelEdit()
                        return .handled
                    }
                HStack(spacing: 8) {
                    Button(L("取消", "Cancel"), action: onCancelEdit)
                        .buttonStyle(.miloPlain)
                        .padding(.horizontal, 12)
                        .frame(height: 30)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                    Button(L("保存并重发", "Save & Resend")) {
                        guard canCommit else { return }
                        onCommitEdit()
                    }
                    .buttonStyle(.miloPlain)
                    .disabled(!canCommit)
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 14)
                    .frame(height: 30)
                    .background(palette.textPrimary.opacity(canCommit ? 1 : 0.35), in: RoundedRectangle(cornerRadius: 8, style: .circular))
                }
            }
            .frame(maxWidth: 620, alignment: .trailing)
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
        .onAppear {
            isFocused = true
        }
    }
}

private struct ChatProcessTraceCardView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let msgId: String
    let isStreaming: Bool
    let msgText: String
    let trimmedThinking: String
    let steps: [BotProcessStep]
    let isProcessExpanded: Bool
    let showFullThinking: Bool
    let showAllSteps: Bool
    let selectionEnabled: Bool
    let onToggleProcess: () -> Void
    let onToggleFullThinking: () -> Void
    let onShowAllSteps: () -> Void

    private var isLiveSteps: Bool {
        isStreaming && steps.contains {
            MiloProcessTraceHelper.effectiveStepStatus($0, parentIsStreaming: true) == "running"
        }
    }

    private func liveMetaText(baseMeta: String, nowMs: Int64) -> String {
        guard isLiveSteps else { return baseMeta }
        let earliest = steps.compactMap { $0.startedAtMs > 0 ? $0.startedAtMs : nil }.min() ?? 0
        guard earliest > 0 else { return baseMeta }
        let sec = max(0, (nowMs - earliest) / 1000)
        let secStr = sec >= 15 ? L("仍在执行 · \(sec)s", "Still running · \(sec)s") : "\(sec)s"
        return baseMeta.isEmpty ? secStr : "\(baseMeta) · \(secStr)"
    }

    var body: some View {
        let hasThinking = !trimmedThinking.isEmpty
        let hasSteps = !steps.isEmpty
        let hasContent = hasThinking || hasSteps
        let effectiveExpanded = isProcessExpanded && hasContent
        let isThinkingLong = trimmedThinking.count > 360 || trimmedThinking.split(separator: "\n", omittingEmptySubsequences: false).count > 8
        let traceHeader = MiloProcessTraceHelper.processHeaderPresentation(
            isStreaming: isStreaming,
            msgText: msgText,
            thinkingRaw: trimmedThinking,
            steps: steps,
            isExpanded: effectiveExpanded
        )

        TimelineView(.periodic(from: .now, by: isLiveSteps ? 1.0 : 3600.0)) { context in
            let nowMs = Int64(context.date.timeIntervalSince1970 * 1000)
            let displayMeta = liveMetaText(baseMeta: traceHeader.rightMeta, nowMs: nowMs)

            VStack(alignment: .leading, spacing: 0) {
                Button {
                    if hasContent {
                        onToggleProcess()
                    }
                } label: {
                    HStack(spacing: 8) {
                        if traceHeader.isFatalError {
                            ActivityDotView(activity: .FAILED, size: 7)
                                .frame(width: 12, height: 12)
                        } else if isStreaming {
                            ActivityDotView(activity: .RUNNING, size: 7)
                                .frame(width: 12, height: 12)
                        } else {
                            MiloIconView(.CHECK, size: 11)
                                .foregroundStyle(palette.textMuted)
                                .frame(width: 12, height: 12)
                        }
                        MiloShimmerTitle(
                            text: traceHeader.title,
                            isShimmering: isStreaming,
                            isFatalError: traceHeader.isFatalError,
                            isExpanded: effectiveExpanded,
                            fontSize: MiloTypography.sm,
                            fontWeight: .medium
                        )
                        Spacer(minLength: 8)
                        if hasContent && !displayMeta.isEmpty && (!effectiveExpanded || isLiveSteps) {
                            Text(displayMeta)
                                .font(.system(size: MiloTypography.xs, weight: .regular))
                                .monospacedDigit()
                                .foregroundStyle(traceHeader.isFatalError ? palette.danger : palette.textMuted)
                                .fixedSize(horizontal: true, vertical: false)
                        }
                        if hasContent {
                            MiloIconView(.CHEVRON_DOWN, size: 11)
                                .foregroundStyle(palette.textMuted.opacity(0.75))
                                .rotationEffect(.degrees(effectiveExpanded ? 180 : 0))
                                .animation(reduceMotion ? nil : MiloMotion.accordionSpring, value: effectiveExpanded)
                        }
                    }
                    .padding(.vertical, 4)
                    .padding(.trailing, 4)
                    .frame(maxWidth: .infinity, minHeight: 34, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)
                .disabled(!hasContent)

                let traceRev = MiloProcessTraceHelper.accordionContentRevision(
                    steps: steps,
                    thinkingCharCount: trimmedThinking.utf8.count,
                    showFullThinking: showFullThinking,
                    showAllSteps: showAllSteps,
                    isLive: isLiveSteps
                )
                MiloAccordionReveal(isExpanded: effectiveExpanded, contentRevision: traceRev) {
                    let hideEarly = isLiveSteps && steps.count > 3 && MiloProcessTraceHelper.canFoldSteps(steps.dropLast(3))
                    let hiddenEarlyLiveCount = hideEarly ? steps.count - 3 : 0
                    let foldMiddle = !isLiveSteps && !showAllSteps && steps.count > 8 &&
                        MiloProcessTraceHelper.canFoldSteps(steps.dropFirst(2).dropLast(5))
                    let collapsedMidCount = foldMiddle ? steps.count - 7 : 0
                    let visibleSteps: [BotProcessStep] = {
                        if hiddenEarlyLiveCount > 0 {
                            return Array(steps.suffix(3))
                        }
                        if collapsedMidCount > 0 {
                            return Array(steps.prefix(2)) + Array(steps.suffix(5))
                        }
                        return steps
                    }()

                    VStack(alignment: .leading, spacing: 10) {
                        if hasThinking {
                            VStack(alignment: .leading, spacing: 6) {
                                if hasSteps {
                                    Text(L("思考过程", "Thinking Process"))
                                        .font(.system(size: MiloTypography.xs, weight: .medium))
                                        .foregroundStyle(palette.textMuted)
                                        .padding(.leading, 18)
                                }
                                VStack(alignment: .leading, spacing: 6) {
                                    let thinkStreamKey = "chat-think:\(msgId)"
                                    let useThinkInk = isStreaming || MiloStreamingInkRegistry.shared.hasActiveWaves(for: thinkStreamKey)
                                    let thinkingLineLimit: Int? = showFullThinking ? nil : 8
                                    if useThinkInk {
                                        let thinkAttr: AttributedString = {
                                            var a = AttributedString(trimmedThinking)
                                            a.font = .system(size: MiloTypography.sm)
                                            a.foregroundColor = palette.textSecondary
                                            return a
                                        }()
                                        MiloStreamingInkTextView(
                                            attributed: thinkAttr,
                                            plainText: trimmedThinking,
                                            baseColor: palette.textSecondary,
                                            lineSpacing: 3,
                                            lineLimit: thinkingLineLimit,
                                            selectionEnabled: !isStreaming && selectionEnabled,
                                            streamKey: thinkStreamKey
                                        )
                                    } else if selectionEnabled {
                                        Text(trimmedThinking)
                                            .font(.system(size: MiloTypography.sm))
                                            .foregroundStyle(palette.textSecondary)
                                            .lineSpacing(3)
                                            .lineLimit(thinkingLineLimit)
                                            .textSelection(.enabled)
                                    } else {
                                        Text(trimmedThinking)
                                            .font(.system(size: MiloTypography.sm))
                                            .foregroundStyle(palette.textSecondary)
                                            .lineSpacing(3)
                                            .lineLimit(thinkingLineLimit)
                                    }
                                    if isThinkingLong {
                                        Button(showFullThinking ? L("收起思考", "Collapse") : L("展开全部", "Show All")) {
                                            onToggleFullThinking()
                                        }
                                        .buttonStyle(.miloPlain)
                                        .font(.system(size: MiloTypography.xs, weight: .medium))
                                        .foregroundStyle(palette.textMuted)
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.leading, 17.5)
                                .overlay(alignment: .leading) {
                                    RoundedRectangle(cornerRadius: 1, style: .circular)
                                        .fill(palette.borderStrong.opacity(palette.isDark ? 0.55 : 0.65))
                                        .frame(width: 1.5)
                                        .padding(.leading, 5)
                                        .padding(.vertical, 2)
                                }
                            }
                        }

                        if hasSteps {
                            VStack(alignment: .leading, spacing: 8) {
                                if hiddenEarlyLiveCount > 0 {
                                    Text(L("已完成前 \(hiddenEarlyLiveCount) 步", "Completed earlier \(hiddenEarlyLiveCount) steps"))
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textMuted)
                                        .padding(.leading, 20)
                                }
                                if !showAllSteps && MiloProcessTraceHelper.previewsReads(steps, streaming: isStreaming) {
                                    MiloReadPreview(steps: steps, expand: onShowAllSteps)
                                } else {
                                    ForEach(Array(visibleSteps.enumerated()), id: \.offset) { idx, st in
                                        if collapsedMidCount > 0 && idx == 2 {
                                            Button {
                                                onShowAllSteps()
                                            } label: {
                                                Text(L("展开中间 \(collapsedMidCount) 步", "… \(collapsedMidCount) hidden steps (click to expand) …"))
                                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                                    .foregroundStyle(palette.textSecondary)
                                                    .padding(.leading, 20)
                                                    .padding(.vertical, 2)
                                            }
                                            .buttonStyle(.miloPlain)
                                        }
                                        MiloToolTimelineStepRow(
                                            step: st,
                                            isLast: idx == visibleSteps.count - 1,
                                            isLiveGroup: isLiveSteps,
                                            parentIsStreaming: isStreaming,
                                            isFatalError: traceHeader.isFatalError,
                                            nowMs: nowMs,
                                            selectionEnabled: selectionEnabled
                                        )
                                    }
                                }
                            }
                        }

                        if hasSteps || hasThinking {
                            MiloExecutionLogPopoverButton(steps: steps, thinkingText: trimmedThinking)
                                .padding(.leading, hasSteps ? 22 : 18)
                        }
                    }
                    .padding(.top, 4)
                    .padding(.bottom, 6)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

private struct GhostMsgIconButton: View {
    @Environment(\.miloPalette) private var palette
    let icon: MiloIcon
    let helpText: String
    let action: () -> Void

    @State private var hovering = false

    var body: some View {
        Button(action: action) {
            MiloIconView(icon, size: 14)
                .foregroundStyle(hovering ? palette.textPrimary : palette.textMuted)
                .frame(width: 28, height: 28)
                .background(hovering ? palette.bgHover : Color.clear, in: RoundedRectangle(cornerRadius: 7, style: .circular))
                .contentShape(RoundedRectangle(cornerRadius: 7, style: .circular))
        }
        .buttonStyle(.miloPlain)
        .onHover { newHover in
            if newHover && MiloScrollActivityTracker.shared.isScrolling { return }
            if hovering != newHover { hovering = newHover }
        }
        .help(helpText)
    }
}

private struct ChatAttachmentsGalleryStrip: View {
    let attachments: [ComposerAttachment]
    let alignTrailing: Bool
    let onOpenAttachment: (ComposerAttachment) -> Void

    @ViewBuilder
    private var attachmentsRow: some View {
        HStack(spacing: 8) {
            ForEach(attachments) { att in
                CachedAttachmentImageView(
                    attachment: att,
                    maxWidth: 220,
                    maxHeight: 148,
                    cornerRadius: 11
                ) {
                    onOpenAttachment(att)
                }
            }
        }
    }

    var body: some View {
        ViewThatFits(in: .horizontal) {
            attachmentsRow
                .frame(maxWidth: 620, alignment: alignTrailing ? .trailing : .leading)

            ScrollView(.horizontal, showsIndicators: false) {
                attachmentsRow
            }
            .frame(maxWidth: 620, alignment: alignTrailing ? .trailing : .leading)
        }
        .frame(maxWidth: 620, alignment: alignTrailing ? .trailing : .leading)
    }
}

private struct ComposerPromptInputField: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.controlActiveState) private var controlActiveState
    let placeholder: String
    @Binding var text: String
    let scopeKey: String
    let fontSize: CGFloat
    let isReadOnly: Bool
    let focusTrigger: Int
    var hasSlashMenu: Bool = false
    var onSlashUp: (() -> Void)? = nil
    var onSlashDown: (() -> Void)? = nil
    var onSlashTab: (() -> Void)? = nil
    var onSlashEscape: (() -> Void)? = nil
    var onPasteAttachments: (([ComposerAttachment]) -> Void)? = nil
    let onSubmit: () -> Void

    @FocusState private var focused: Bool
    @State private var pasteCoordinator = MiloPasteKeyCoordinator()

    private func refreshPasteCoordinator() {
        let shouldMonitor = focused && !isReadOnly && controlActiveState == .key
        pasteCoordinator.update(active: shouldMonitor, onPaste: onPasteAttachments)
    }

    var body: some View {
        TextField(placeholder, text: $text, axis: .vertical)
            .textFieldStyle(.plain)
            .foregroundStyle(palette.textPrimary)
            .focused($focused)
            .disabled(isReadOnly)
            .font(.system(size: fontSize))
            .lineLimit(1...7)
            .onSubmit(onSubmit)
            .onKeyPress(.upArrow) {
                guard hasSlashMenu,
                      (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() != true,
                      let onSlashUp else { return .ignored }
                onSlashUp()
                return .handled
            }
            .onKeyPress(.downArrow) {
                guard hasSlashMenu,
                      (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() != true,
                      let onSlashDown else { return .ignored }
                onSlashDown()
                return .handled
            }
            .onKeyPress(.tab) {
                guard hasSlashMenu,
                      (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() != true,
                      let onSlashTab else { return .ignored }
                onSlashTab()
                return .handled
            }
            .onKeyPress(.escape) {
                guard hasSlashMenu,
                      (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() != true,
                      let onSlashEscape else { return .ignored }
                onSlashEscape()
                return .handled
            }
            .onAppear {
                refreshPasteCoordinator()
            }
            .onChange(of: focusTrigger) { _, _ in
                focused = true
            }
            .onChange(of: focused) { _, _ in
                refreshPasteCoordinator()
            }
            .onChange(of: isReadOnly) { _, _ in
                refreshPasteCoordinator()
            }
            .onChange(of: scopeKey) { _, _ in
                refreshPasteCoordinator()
            }
            .onChange(of: controlActiveState) { _, _ in
                refreshPasteCoordinator()
            }
            .onDisappear {
                pasteCoordinator.stop()
            }
    }
}


/// 允许 / 拒绝 buttons for a pending chat approval card. Posts to AppStore via NotificationCenter so the
/// equatable message row does not need a store reference.
private struct ChatApprovalButtons: View {
    @Environment(\.miloPalette) private var palette
    let cardId: String
    @State private var submitted = false

    var body: some View {
        HStack(spacing: 8) {
            Button {
                send(approve: true)
            } label: {
                HStack(spacing: 5) {
                    MiloIconView(.CHECK, size: 13)
                    Text(L("允许执行", "Allow"))
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                }
                .foregroundStyle(palette.onAccent)
                .padding(.horizontal, 14)
                .frame(height: 30)
                .background(palette.accent, in: Capsule(style: .circular))
            }
            .buttonStyle(.miloPlain)

            Button {
                send(approve: false)
            } label: {
                Text(L("拒绝", "Reject"))
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 14)
                    .frame(height: 30)
                    .background(palette.bgElevated, in: Capsule(style: .circular))
                    .overlay(Capsule(style: .circular).stroke(palette.borderStrong, lineWidth: 1))
            }
            .buttonStyle(.miloPlain)

            if submitted {
                Text(L("已提交…", "Submitted…"))
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
            }
            Spacer()
        }
        .disabled(submitted)
        .opacity(submitted ? 0.65 : 1)
        .padding(.top, 4)
    }

    private func send(approve: Bool) {
        submitted = true
        NotificationCenter.default.post(
            name: .miloResolveChatApproval,
            object: nil,
            userInfo: ["cardId": cardId, "approve": approve]
        )
    }
}
