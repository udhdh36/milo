import AppKit
import SwiftUI
import UniformTypeIdentifiers

private struct StarterCardItem: Identifiable {
    let id: String
    let icon: AppIconName
    let title: String
    let prompt: String
}

private let standaloneStarterCards: [StarterCardItem] = [
    StarterCardItem(id: "c1", icon: .CODE, title: "重构与审查当前分支代码改动", prompt: "请帮我审查当前工作区改动，检查潜在并发问题并给出精简重构方案。"),
    StarterCardItem(id: "c2", icon: .PLAN, title: "先制定分步实现计划再动手修改", prompt: "/plan 为桌面端 Diff 审查面板设计状态模型并拆解实施步骤"),
    StarterCardItem(id: "c3", icon: .USERS, title: "启动多 Agent 并行排查与验证", prompt: "/agents 拆分子代理并行检查大字号排版、单测覆盖率与状态一致性")
]

public struct ChatWorkspaceView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.controlActiveState) private var controlActiveState
    @Bindable public var store: AppStore
    public let pinnedSessionId: String?
    public let isDetachedWindow: Bool
    public let onOpenScheduleCreate: (String?) -> Void

    @State private var draftText = ""
    @State private var draftSessionId: String? = nil
    @State private var draftFlushTask: Task<Void, Never>? = nil

    @State private var showModelPopover = false
    @State private var showContextPopover = false
    @State private var showPlusPopover = false
    @State private var showHostPopover = false
    @State private var showProjectPopover = false
    @State private var forkRequest: (session: ChatSession, msgId: String?)? = nil
    @State private var creatingSectionForSession: ChatSession? = nil
    @State private var detachedCreateProjectMoveSessionId: String? = nil
    @State private var lightboxAttachment: ComposerAttachment? = nil
    @State private var editingMsgId: String? = nil
    @State private var editDraft = ""

    @State private var renameAlertOpen = false
    @State private var renameAlertDraft = ""
    @State private var deleteAlertSession: ChatSession? = nil

    @State private var searchOpen = false
    @State private var searchQuery = ""
    @State private var activeMatchIndex = 0
    @State private var isFileDropTargeted = false

    @State private var composerFocusTrigger: Int = 0
    @State private var userSendScrollTrigger: Int = 0
    @State private var selectedSlashIndex: Int = 0
    @State private var dismissedSlashDraft: String? = nil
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

    private func syncDraft(for session: ChatSession?) {
        if let prevId = draftSessionId, prevId != session?.id {
            draftFlushTask?.cancel()
            draftFlushTask = nil
            store.updateComposerDraftText(sessionId: prevId, viewingProjId: nil, text: draftText)
        }
        if draftSessionId != session?.id {
            draftSessionId = session?.id
            draftText = session?.draftText ?? ""
            editingMsgId = nil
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
                let finishedSubs = store.countFinishedSubagents(subagents)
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
                        Text("此会话已归档，当前处于只读查看模式")
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textSecondary)
                        Spacer()
                        MiloPillButton(title: "恢复对话", icon: .REFRESH, isActive: true) {
                            _ = store.toggleSessionArchived(session.id)
                            store.showToast("已恢复对话「\(session.title)」")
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
                        Text("此会话已锁定保护，禁止发送或修改记录")
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textSecondary)
                        Spacer()
                        MiloPillButton(title: "解除锁定", icon: .LOCK) {
                            _ = store.toggleSessionLocked(session.id)
                            store.showToast("已解除锁定")
                        }
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 8)
                    .background(palette.bgElevated)
                    .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
                }

                if searchOpen {
                    chatSearchBar(session: session)
                }

                ChatMessageStreamView(
                    sessionId: session.id,
                    messages: session.messages,
                    forkedFromLabel: session.forkedFromLabel,
                    isRunning: session.isRunning,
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
                    editingMsgId: editingMsgId,
                    editDraft: $editDraft,
                    scrollToBottomTrigger: userSendScrollTrigger,
                    onPickStarterPrompt: { prompt in
                        draftFlushTask?.cancel()
                        draftFlushTask = nil
                        draftText = prompt
                        store.updateComposerDraftText(sessionId: session.id, viewingProjId: nil, text: prompt)
                        composerFocusTrigger += 1
                    },
                    onStartEdit: { msg in
                        guard !isReadOnly else { return }
                        editingMsgId = msg.id
                        editDraft = msg.text
                    },
                    onCancelEdit: { editingMsgId = nil },
                    onCommitEdit: { msgId in
                        store.editAndResendUserMessage(session.id, userMessageId: msgId, newText: editDraft)
                        editingMsgId = nil
                    },
                    onCopy: { text, toast in
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(text, forType: .string)
                        store.showToast(toast)
                    },
                    onOpenAttachment: { att in
                        lightboxAttachment = att
                    },
                    onFork: { msgId in
                        forkRequest = (session, msgId)
                    },
                    onRegenerate: { msgId in
                        guard !isReadOnly else { return }
                        store.regenerateAssistantMessage(session.id, assistantMessageId: msgId)
                    },
                    onDelete: { msgId in
                        guard !isReadOnly else { return }
                        store.deleteChatMessage(session.id, messageId: msgId)
                    }
                )

                chatComposerDock(
                    session: session,
                    project: project,
                    modelConfig: modelConfig,
                    isolationMode: isolationMode,
                    subagents: subagents,
                    finishedSubs: finishedSubs,
                    diffCount: diffCount,
                    isReadOnly: isReadOnly
                )
            } else {
                VStack(spacing: 14) {
                    Spacer()
                    MiloBrandEmblemView(size: 48, framed: true)
                    Text("当前没有活跃对话")
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Button("新建对话线程") { store.openOrReuseBlankStandaloneSession() }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.bgSurface)
                        .padding(.horizontal, 18)
                        .frame(height: 40)
                        .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    Spacer()
                }
            }
        }
        .background(palette.bgChat)
        .onAppear {
            syncDraft(for: session)
        }
        .onChange(of: session?.id) { _, _ in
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
        .onChange(of: store.chatSearchFocusRequestSeq) { _, _ in
            if session != nil && controlActiveState == .key {
                searchOpen = true
                searchFocused = true
            }
        }
        .onDisappear {
            if let sid = draftSessionId {
                flushDraftNow(sessionId: sid)
            }
        }
        .onDrop(of: [.fileURL], isTargeted: $isFileDropTargeted) { providers in
            guard let session, !(session.isLocked || session.isArchived) else { return false }
            return handleDroppedFiles(providers, session: session)
        }
        .sheet(item: $lightboxAttachment) { att in
            AttachmentLightboxSheet(attachment: att) {
                lightboxAttachment = nil
            }
            .environment(\.miloPalette, palette)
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
            .miloSheetChrome()
        }
        .alert("重命名会话", isPresented: $renameAlertOpen) {
            TextField("会话名称", text: $renameAlertDraft)
            Button("保存") {
                if let session, store.renameSession(session.id, newTitle: renameAlertDraft) {
                    store.showToast("已重命名为「\(renameAlertDraft)」")
                }
            }
            Button("取消", role: .cancel) {}
        }
        .alert(
            deleteAlertSession.map { "永久删除「\($0.title)」？" } ?? "永久删除聊天",
            isPresented: Binding(
                get: { deleteAlertSession != nil },
                set: { if !$0 { deleteAlertSession = nil } }
            ),
            presenting: deleteAlertSession
        ) { sess in
            Button("永久删除", role: .destructive) {
                _ = store.deleteSession(sess.id)
                store.showToast("已永久删除「\(sess.title)」")
                deleteAlertSession = nil
            }
            Button("取消", role: .cancel) {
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
                MiloIconButton(icon: .PANEL_LEFT, helpText: "展开列表栏 (⌘B)") {
                    store.toggleSidebar()
                }
            }

            if let parentSession {
                if isDetachedWindow {
                    HStack(spacing: 5) {
                        MiloIconView(.BACK, size: 13)
                        Text(parentSession.title)
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .lineLimit(1)
                    }
                    .foregroundStyle(palette.textSecondary)
                    .padding(.horizontal, 10)
                    .frame(height: 26)
                    .background(palette.bgElevated, in: Capsule())
                } else {
                    MiloPillButton(title: parentSession.title, icon: .BACK) {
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
                    .background(palette.bgElevated, in: Capsule())
                } else {
                    MiloPillButton(title: project.name, icon: .FOLDER) {
                        store.openProjectOverview(project.id, fromProjectsHub: false)
                    }
                }
            }

            if !session.messages.isEmpty || project != nil {
                Text(session.title)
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
                .background(palette.bgElevated, in: Capsule())
            }

            Spacer()

            if !session.messages.isEmpty || searchOpen {
                MiloIconButton(icon: .SEARCH, isActive: searchOpen, helpText: "在对话内搜索 (⌘F)") {
                    searchOpen.toggle()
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
                    helpText: session.isPinned ? "取消置顶" : "置顶会话"
                ) {
                    store.toggleSessionPinned(session.id)
                }
            }

            if !isDetachedWindow && diffCount > 0 {
                MiloPillButton(
                    title: "变更 \(diffCount)",
                    icon: .CODE,
                    isActive: state.rightPaneOpen && state.rightInspectorTab == .DIFF
                ) {
                    store.toggleRightPane(.DIFF)
                }
            }

            if !isDetachedWindow && !subagents.isEmpty {
                MiloPillButton(
                    title: "子代理 \(subagents.count)",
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
                            store.showToast("该会话已锁定，请先解锁后再删除")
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
                    helpText: "切换右侧检查器 (⌘/)"
                ) {
                    store.toggleRightPane(nil)
                }
            }
        }
        .padding(.leading, isDetachedWindow ? 72 : 18)
        .padding(.trailing, 18)
        .frame(height: 52)
        .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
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
            TextField("在当前对话内查找关键词…", text: $searchQuery)
                .textFieldStyle(.plain)
                .focused($searchFocused)
                .font(.system(size: MiloTypography.base))
                .frame(maxWidth: 360)
                .padding(.horizontal, 12)
                .padding(.vertical, 7)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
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
                    searchOpen = false
                    searchQuery = ""
                    activeMatchIndex = 0
                    return .handled
                }

            if !searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Text(matched.isEmpty ? "0 处匹配" : "\(safeIdx + 1) / \(matched.count)")
                    .font(.system(size: MiloTypography.sm).monospacedDigit())
                    .foregroundStyle(palette.textSecondary)

                MiloIconButton(icon: .CHEVRON_UP, size: 13, isDisabled: matched.isEmpty, helpText: "上一条匹配") {
                    guard !matched.isEmpty else { return }
                    activeMatchIndex = (safeIdx - 1 + matched.count) % matched.count
                }
                MiloIconButton(icon: .CHEVRON_DOWN, size: 13, isDisabled: matched.isEmpty, helpText: "下一条匹配") {
                    guard !matched.isEmpty else { return }
                    activeMatchIndex = (safeIdx + 1) % matched.count
                }
            }

            if !isDetachedWindow {
                MiloPillButton(title: "全局搜索", icon: .SEARCH) {
                    store.setSearchModalOpen(true)
                }
            }

            Spacer()

            MiloIconButton(icon: .CLOSE, size: 14, helpText: "关闭搜索 (Esc)") {
                searchOpen = false
                searchQuery = ""
                activeMatchIndex = 0
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 8)
        .background(palette.bgSurface)
        .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
    }

    // MARK: - Composer & Actions

    @ViewBuilder
    private func chatComposerDock(
        session: ChatSession,
        project: ProjectItem?,
        modelConfig: SessionModelConfig,
        isolationMode: WorkspaceIsolationMode,
        subagents: [ChatSession],
        finishedSubs: Int,
        diffCount: Int,
        isReadOnly: Bool
    ) -> some View {
        let activeHost = store.hostById(store.currentHostId())
        let isAnyRunning = store.isSessionOrChildRunning(session)
        let matchedSlash: [SlashCommandMeta] = (!isReadOnly && draftText.hasPrefix("/") && dismissedSlashDraft != draftText)
            ? store.matchSlashCommands(draftText)
            : []
        let safeSlashIdx = matchedSlash.isEmpty ? 0 : min(max(0, selectedSlashIndex), matchedSlash.count - 1)

        VStack(spacing: 8) {
            if !isDetachedWindow && (!subagents.isEmpty || diffCount > 0) {
                composerTrackPills(
                    session: session,
                    project: project,
                    subagents: subagents,
                    finishedSubs: finishedSubs,
                    diffCount: diffCount
                )
            }

            if !matchedSlash.isEmpty {
                slashCommandMenu(matchedSlash: matchedSlash, selectedIndex: safeSlashIdx, session: session)
            }

            VStack(spacing: 0) {
                // Upper Context Tray
                HStack(spacing: 6) {
                    Button {
                        showHostPopover.toggle()
                    } label: {
                        HStack(spacing: 6) {
                            HostOsIconView(os: activeHost?.osKind ?? .MACOS, size: 13)
                            Text(activeHost?.name ?? "此计算机")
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
                    .popover(isPresented: $showHostPopover, arrowEdge: .bottom) {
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
                                MiloPopoverMenuRow(title: "配对新计算机…", leading: {
                                    MiloIconView(.PLUS, size: 14).foregroundStyle(palette.textSecondary)
                                }) {
                                    showHostPopover = false
                                    store.setPairHostModalOpen(true)
                                }
                            }
                        }
                        .padding(6)
                        .frame(width: 240)
                        .miloPopoverChrome()
                    }

                    Button {
                        showProjectPopover.toggle()
                    } label: {
                        HStack(spacing: 6) {
                            MiloIconView(.FOLDER, size: 14)
                                .foregroundStyle(project.map { Color(hex: $0.accentColor) } ?? palette.textMuted)
                            Text(project?.name ?? "选择项目")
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
                    .popover(isPresented: $showProjectPopover, arrowEdge: .bottom) {
                        VStack(spacing: 2) {
                            MiloPopoverMenuRow(
                                title: "独立对话（不绑定项目）",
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
                                MiloPopoverMenuRow(title: "管理全部项目…", leading: {
                                    MiloIconView(.FOLDER_INPUT, size: 14).foregroundStyle(palette.textSecondary)
                                }) {
                                    showProjectPopover = false
                                    store.openProjectsHub()
                                }
                            }
                        }
                        .padding(6)
                        .frame(width: 248)
                        .miloPopoverChrome()
                    }

                    Spacer()

                    if session.parentSessionId == nil {
                        Button {
                            store.setSessionIsolationMode(session.id, mode: isolationMode == .WORKTREE ? .LOCAL : .WORKTREE)
                        } label: {
                            HStack(spacing: 5) {
                                MiloIconView(.FORK, size: 13)
                                Text(isolationMode == .WORKTREE ? "Worktree" : "本地目录")
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                            }
                            .foregroundStyle(isolationMode == .WORKTREE ? palette.accent : palette.textMuted)
                            .padding(.horizontal, 8)
                            .frame(height: 26)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.miloPlain)
                        .disabled(isReadOnly)
                        .help(isolationMode == .WORKTREE ? "在独立 Worktree 中执行，点击切回本地目录" : "直接在本地目录执行，点击切换为 Worktree 隔离")
                    }
                }
                .padding(.horizontal, 10)
                .frame(height: 35)

                // Lower Main Composer Card
                VStack(alignment: .leading, spacing: 10) {
                    if !session.queuedPrompts.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            HStack(spacing: 6) {
                                MiloIconView(.CLOCK, size: 13)
                                    .foregroundStyle(palette.accent)
                                Text("待执行队列 · \(session.queuedPrompts.count) 条")
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)
                                Spacer()
                            }
                            ForEach(session.queuedPrompts) { qp in
                                HStack(spacing: 8) {
                                    Text(qp.text.isEmpty ? "（附件消息）" : qp.text)
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textPrimary)
                                        .lineLimit(1)
                                    Spacer(minLength: 6)
                                    Button("引导") {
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
                                    .help("从队列移除")
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 5)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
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
                                        onPreview: { lightboxAttachment = att },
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
                            ? (session.isArchived ? "当前会话已归档，恢复后可继续输入…" : "当前会话已锁定保护…")
                            : (isAnyRunning
                                ? (state.midTurnSendMode == .STEER
                                    ? "正在执行中，输入补充指令按 Enter 实时引导…"
                                    : "正在执行中，输入后续任务按 Enter 加入队列…")
                                : (modelConfig.planMode
                                    ? "描述需要制定的实施计划，按 Enter 提交…"
                                    : "向 Milo 提问、下达研发任务，或输入 / 查看命令…")),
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
                            store.showToast("已从剪贴板添加 \(pasted.count) 个附件")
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
                        .help("添加附件或切换协作模式")
                        .popover(isPresented: $showPlusPopover, arrowEdge: .bottom) {
                            VStack(spacing: 2) {
                                MiloPopoverMenuRow(title: "添加文件或图片…", leading: {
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
                                    title: "计划模式",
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
                                    title: "多 Agent 协同",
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
                            .miloPopoverChrome()
                        }

                        if modelConfig.planMode {
                            composerTogglePill("计划", icon: .PLAN, active: true) {
                                guard !isReadOnly else { return }
                                store.toggleSessionPlanMode(targetSessionId: session.id)
                            }
                        }

                        if modelConfig.multiAgentMode {
                            composerTogglePill("多代理", icon: .USERS, active: true) {
                                guard !isReadOnly else { return }
                                store.toggleSessionMultiAgentMode(targetSessionId: session.id)
                            }
                        }

                        Spacer(minLength: 8)

                        MiloModelTriggerPill(config: modelConfig, showPermission: true) {
                            showModelPopover.toggle()
                        }
                        .disabled(isReadOnly)
                        .popover(isPresented: $showModelPopover, arrowEdge: .bottom) {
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
                        .help("上下文占用 \(breakdown.usagePercent)%")
                        .popover(isPresented: $showContextPopover, arrowEdge: .bottom) {
                            ContextWindowPopoverView(
                                store: store,
                                draftText: draftText,
                                attachmentCount: session.stagedAttachments.count,
                                sessionId: session.id
                            ) {
                                guard !isReadOnly else {
                                    store.showToast("当前会话只读，无法压缩")
                                    return
                                }
                                let saved = store.compactActiveSessionContext(sessionId: session.id)
                                store.showToast(saved > 0 ? "已压缩，节省约 \(store.formatTokenCount(saved)) tokens" : "当前上下文已经足够精简")
                            } onClose: {
                                showContextPopover = false
                            }
                        }

                        MiloIconButton(icon: .MIC, size: 15, isDisabled: isReadOnly, helpText: "语音输入（系统听写）") {
                            composerFocusTrigger += 1
                            startSystemDictation(store: store)
                        }

                        let canSend = !isReadOnly && (!draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !session.stagedAttachments.isEmpty)
                        if isAnyRunning {
                            if canSend {
                                let altBehavior = state.midTurnSendMode == .QUEUE ? "steer" : "queue"
                                let altLabel = state.midTurnSendMode == .QUEUE ? "引导" : "排队"
                                composerTogglePill(altLabel, icon: state.midTurnSendMode == .QUEUE ? .ZAP : .CLOCK, active: false) {
                                    handleSend(session: session, behaviorOverride: altBehavior)
                                }
                                .help(state.midTurnSendMode == .QUEUE ? "改用实时引导立即介入" : "改用加入待执行队列")

                                Button {
                                    handleSend(session: session)
                                } label: {
                                    MiloIconView(.SEND_UP, size: 15)
                                        .foregroundStyle(palette.onAccent)
                                        .frame(width: 32, height: 32)
                                        .background(palette.accent, in: Circle())
                                }
                                .buttonStyle(.miloPlain)
                                .help(state.midTurnSendMode == .STEER ? "实时引导当前任务" : "加入待执行队列")
                            }

                            Button {
                                store.stopSessionGeneration(session.id)
                            } label: {
                                MiloIconView(.STOP, size: 13)
                                    .foregroundStyle(.white)
                                    .frame(width: 32, height: 32)
                                    .background(palette.danger, in: Circle())
                            }
                            .buttonStyle(.miloPlain)
                            .help("停止生成")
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
                }
                .padding(.horizontal, 14)
                .padding(.top, 12)
                .padding(.bottom, 10)
                .background(palette.composerBg, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                        .stroke(isFileDropTargeted ? palette.accent : palette.borderStrong, lineWidth: isFileDropTargeted ? 1.8 : 1)
                )
            }
            .background(
                RoundedRectangle(cornerRadius: 19, style: .continuous)
                    .fill(palette.isDark ? Color.white.opacity(0.035) : Color(hex: "#F5F6F9"))
                    .shadow(color: Color.black.opacity(palette.isDark ? 0.26 : 0.05), radius: 10, y: 4)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 19, style: .continuous)
                    .stroke(palette.border, lineWidth: 1)
            )
            .compositingGroup()
        }
        .frame(maxWidth: 820)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 28)
        .padding(.top, 6)
        .padding(.bottom, 18)
        .onChange(of: store.pendingComposerInject?.seq) { _, _ in
            guard !isDetachedWindow else { return }
            if let inj = store.pendingComposerInject, inj.target == .CHAT {
                let merged = draftText.isEmpty ? inj.text : "\(draftText)\n\n\(inj.text)"
                draftText = merged
                store.updateComposerDraftText(sessionId: session.id, viewingProjId: nil, text: merged)
                store.clearComposerInject(inj.seq)
                composerFocusTrigger += 1
            }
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
                .miloSheetChrome()
            }
        }
    }

    @ViewBuilder
    private func composerTrackPills(
        session: ChatSession,
        project: ProjectItem?,
        subagents: [ChatSession],
        finishedSubs: Int,
        diffCount: Int
    ) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                if diffCount > 0 {
                    let adds = project?.diffFiles.reduce(0) { $0 + $1.additions } ?? session.diffAdded
                    let dels = project?.diffFiles.reduce(0) { $0 + $1.deletions } ?? session.diffRemoved
                    Button {
                        store.toggleRightPane(.DIFF)
                    } label: {
                        HStack(spacing: 6) {
                            MiloIconView(.CODE, size: 15)
                                .foregroundStyle(palette.accent)
                            Text("+\(adds)")
                                .foregroundStyle(palette.accent)
                            Text("-\(dels)")
                                .foregroundStyle(palette.danger)
                        }
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .padding(.horizontal, 12)
                        .frame(height: 30)
                        .background(palette.bgSurface, in: Capsule())
                        .overlay(Capsule().stroke(palette.borderStrong, lineWidth: 1))
                    }
                    .buttonStyle(.miloPlain)
                }

                ForEach(subagents) { sa in
                    Button {
                        store.selectSession(sa.id)
                    } label: {
                        HStack(spacing: 7) {
                            ActivityDotView(activity: sa.subagentStatus.toActivityState())
                            Text(sa.subagentRoleBadge ?? sa.title)
                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                .foregroundStyle(sa.subagentStatus == .RUNNING ? palette.accent : palette.textPrimary)
                        }
                        .padding(.horizontal, 12)
                        .frame(height: 30)
                        .background(sa.subagentStatus == .RUNNING ? palette.accentSoft : palette.bgSurface, in: Capsule())
                        .overlay(Capsule().stroke(sa.subagentStatus == .RUNNING ? palette.accent : palette.borderStrong, lineWidth: 1))
                    }
                    .buttonStyle(.miloPlain)
                    .contextMenu {
                        Button("分离为主会话") {
                            _ = store.detachSubagent(sa.id)
                            store.showToast("已分离为独立会话")
                        }
                        Button("归档隐藏") { store.archiveSubagent(sa.id) }
                    }
                }

                if finishedSubs > 0 {
                    MiloPillButton(title: "收纳已完成 (\(finishedSubs))") {
                        let cnt = store.archiveFinishedSubagents(parentSessionId: session.id)
                        if cnt > 0 { store.showToast("已收纳 \(cnt) 个已完成子代理") }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func slashCommandMenu(matchedSlash: [SlashCommandMeta], selectedIndex: Int, session: ChatSession) -> some View {
        VStack(spacing: 2) {
            ForEach(Array(matchedSlash.enumerated()), id: \.element.id) { idx, cmd in
                MiloPopoverMenuRow(
                    title: cmd.command,
                    subtitle: cmd.title,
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
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))
        .shadow(color: Color.black.opacity(palette.isDark ? 0.25 : 0.08), radius: 10, y: 4)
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
            .background(active ? palette.accentSoft : palette.bgElevated, in: Capsule())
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
            store.showToast("有附件上传失败，请点击重试或移除后再发送")
            return
        }
        if store.hasUploadingAttachments(session.stagedAttachments) {
            store.showToast("附件正在上传中，请等待上传完成后再发送")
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
        draftFlushTask?.cancel()
        draftFlushTask = nil
        draftText = ""
        userSendScrollTrigger += 1
        store.sendChatMessage(
            currentDraft,
            attachments: session.stagedAttachments,
            targetSessionId: session.id,
            behavior: behaviorOverride ?? "auto"
        )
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
            forkRequest = (session, session.messages.last?.id)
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
        StarterCardItem(id: "p1", icon: .CODE, title: "梳理「\(project.name)」架构与分支改动", prompt: "请梳理项目 \(project.name)（分支 \(project.branch)）的近期 Diff 与关键边界。"),
        StarterCardItem(id: "p2", icon: .PLAN, title: "为「\(project.name)」制定迭代计划", prompt: "/plan 针对 \(project.name) 制定下一阶段研发计划与测试验证清单"),
        StarterCardItem(id: "p3", icon: .USERS, title: "并行排查「\(project.name)」潜在缺陷", prompt: "/agents 针对 \(project.name) 开启只读调研与交叉审查子代理")
    ]
}

private func hasWideMarkdownTable(_ text: String) -> Bool {
    guard text.utf8.contains(UInt8(ascii: "|")) else { return false }
    for line in text.split(separator: "\n") {
        var pipes = 0
        for byte in line.utf8 where byte == UInt8(ascii: "|") {
            pipes += 1
            if pipes >= 7 { return true }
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
        hasher.combine(step.title)
        hasher.combine(step.command)
        hasher.combine(step.durationLabel)
        hasher.combine(step.outputLog)
        hasher.combine(step.isWarning)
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

private struct ChatMessageStreamView: View {
    @Environment(\.miloPalette) private var palette
    let sessionId: String
    let messages: [ChatMessage]
    let forkedFromLabel: String?
    let isRunning: Bool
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
    let editingMsgId: String?
    @Binding var editDraft: String
    let scrollToBottomTrigger: Int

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
    @State private var fullThinkingIds: Set<String> = []
    @State private var allStepsIds: Set<String> = []
    @State private var searchJumpSeq = 0
    @State private var searchJump: MiloVirtualScrollJump? = nil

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
        let lineCount = max(1, msg.text.split(separator: "\n", omittingEmptySubsequences: false).count)
        let extraLines = msg.codeSnippet?.split(separator: "\n", omittingEmptySubsequences: false).count ?? 0
        let proseLines = max(lineCount, (msg.text.count / 68) + 1)
        let traceHeight: CGFloat = (!msg.isUser && (!msg.processSteps.isEmpty || !(msg.thinkingText?.isEmpty ?? true))) ? 42 : 0
        let attHeight: CGFloat = msg.attachments.isEmpty ? 0 : 140
        let base: CGFloat = msg.isUser ? 68 : 88
        return min(1800, max(64, base + traceHeight + attHeight + CGFloat(proseLines + extraLines) * 23))
    }

    private func estimateChunkHeight(_ chunkText: String, isFirst: Bool, isLast: Bool, msg: ChatMessage) -> CGFloat {
        let lineCount = max(1, chunkText.split(separator: "\n", omittingEmptySubsequences: false).count)
        let proseLines = max(lineCount, (chunkText.count / 68) + 1)
        let extraLines = isLast ? (msg.codeSnippet?.split(separator: "\n", omittingEmptySubsequences: false).count ?? 0) : 0
        let headH: CGFloat = isFirst ? (52 + ((!msg.processSteps.isEmpty || !(msg.thinkingText?.isEmpty ?? true)) ? 42 : 0) + (msg.attachments.isEmpty ? 0 : 140)) : 8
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
        var result: [MiloVirtualRowItem] = []
        result.reserveCapacity(messages.count + 16)

        for msg in messages {
            let msgId = msg.id
            let isMatch = !query.isEmpty && matchIdSet.contains(msgId)
            let isFocusedMatch = activeMatchId == msgId
            let isMsgStreaming = msgId == streamingAssistantId
            let isLastAsst = msgId == lastAssistantId && !isMsgStreaming
            let isEditing = editingMsgId == msgId
            let isProcExpanded = isMsgStreaming
                ? !manuallyCollapsedProcessIds.contains(msgId)
                : expandedProcessIds.contains(msgId)
            let isFullThinking = fullThinkingIds.contains(msgId)
            let isAllSteps = allStepsIds.contains(msgId)
            let effectiveEditDraft = isEditing ? editDraft : ""

            var hasher = Hasher()
            combineChatMessage(msg, into: &hasher)
            hasher.combine(defaultProvider)
            hasher.combine(defaultModel)
            hasher.combine(isReadOnly)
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
            hasher.combine(isFullThinking)
            hasher.combine(isAllSteps)
            let baseRevKey = hasher.finalize()

            let canChunkAssistant = !msg.isUser && !isMsgStreaming && !isEditing && !isMatch
                && msg.approvalCard == nil && msg.runDiffCard == nil
            let chunks = canChunkAssistant
                ? MiloMarkdownInspector.splitLongMarkdownForVirtualization(msg.text)
                : [msg.text]

            if chunks.count <= 1 {
                let rowBinding = $editDraft
                let row = ChatMessageRowView(
                    msg: msg,
                    defaultProvider: defaultProvider,
                    defaultModel: defaultModel,
                    isReadOnly: isReadOnly,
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
                    showFullThinking: isFullThinking,
                    showAllSteps: isAllSteps,
                    showBottomActions: true,
                    editDraft: rowBinding,
                    onToggleProcess: {
                        if isMsgStreaming {
                            if manuallyCollapsedProcessIds.contains(msgId) {
                                manuallyCollapsedProcessIds.remove(msgId)
                            } else {
                                manuallyCollapsedProcessIds.insert(msgId)
                            }
                        } else {
                            if expandedProcessIds.contains(msgId) {
                                expandedProcessIds.remove(msgId)
                            } else {
                                expandedProcessIds.insert(msgId)
                            }
                        }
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

                result.append(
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
                            && codeWordWrap
                            && !hasWideMarkdownTable(msg.text)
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

                        result.append(
                            MiloVirtualRowItem(
                                id: rowId,
                                revisionKey: chunkRevKey,
                                estimatedHeight: estimateChunkHeight(chunkText, isFirst: true, isLast: false, msg: msg),
                                canRasterizeWhileScrolling: msg.attachments.isEmpty
                                    && !MiloMarkdownInspector.containsInlineMedia(chunkText),
                                prefersImageRenderer: msg.attachments.isEmpty
                                    && codeWordWrap
                                    && !hasWideMarkdownTable(chunkText)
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
                            fullMessageText: msg.text,
                            extraCodeSnippet: isLast ? msg.codeSnippet : nil,
                            extraCodeLanguage: isLast ? msg.codeLanguage : nil,
                            isLastChunk: isLast,
                            isLastAssistant: isLastAsst,
                            isReadOnly: isReadOnly,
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

                        result.append(
                            MiloVirtualRowItem(
                                id: rowId,
                                revisionKey: chunkRevKey,
                                estimatedHeight: estimateChunkHeight(chunkText, isFirst: false, isLast: isLast, msg: msg),
                                canRasterizeWhileScrolling: !MiloMarkdownInspector.containsInlineMedia(chunkText),
                                prefersImageRenderer: codeWordWrap
                                    && !hasWideMarkdownTable(chunkText)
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
        }
        return result
    }

    var body: some View {
        let lastAssistantId = messages.last(where: { !$0.isUser })?.id
        let streamingAssistantId: String? = {
            guard isRunning else { return nil }
            if let last = messages.last, !last.isUser {
                return last.id
            }
            if let emptyAsst = messages.last(where: { !$0.isUser && $0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) {
                return emptyAsst.id
            }
            return nil
        }()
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

        let headerKey: Int? = forkedFromLabel?.hashValue
        let showTrailingRunner = isRunning && streamingAssistantId == nil
        let footerKey: Int? = showTrailingRunner ? {
            var h = Hasher()
            h.combine(modelConfig.providerName)
            h.combine(modelConfig.modelName)
            h.combine(palette.isDark)
            h.combine(palette.accentHex)
            return h.finalize()
        }() : nil

        let emptyKey: Int = {
            var h = Hasher()
            h.combine(project?.id)
            h.combine(project?.name)
            h.combine(project?.workspacePath)
            h.combine(project?.branch)
            h.combine(palette.isDark)
            h.combine(palette.accentHex)
            return h.finalize()
        }()

        let streamToken: Int = {
            var h = Hasher()
            h.combine(messages.last?.id)
            h.combine(messages.last?.text.utf8.count ?? 0)
            h.combine(messages.last?.thinkingText?.utf8.count ?? 0)
            h.combine(messages.last?.processSteps.count ?? 0)
            return h.finalize()
        }()

        let headerBuilder: (@MainActor () -> AnyView)? = forkedFromLabel.map { label in
            { @MainActor in
                AnyView(
                    Text(label)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .padding(.horizontal, 12)
                        .frame(height: 26)
                        .background(palette.bgElevated, in: Capsule())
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
                        label: "正在推理并执行任务…",
                        fontSize: MiloTypography.base
                    )
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            )
        } : nil
        let emptyBuilder: (@MainActor () -> AnyView) = { @MainActor in
            AnyView(emptyStarterHero)
        }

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
            scrollToBottomTrigger: scrollToBottomTrigger,
            showsScrollToBottomButton: true,
            jumpRequest: searchJump,
            headerView: headerBuilder,
            footerView: footerBuilder,
            emptyView: emptyBuilder
        )
        .clipped()
        .onChange(of: sessionId) { _, _ in
            expandedProcessIds.removeAll()
            manuallyCollapsedProcessIds.removeAll()
            searchJump = nil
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

    @ViewBuilder
    private var emptyStarterHero: some View {
        let cards = contextualStarterCards(for: project)
        VStack(spacing: 26) {
            VStack(spacing: 16) {
                MiloBrandEmblemView(size: 54, framed: true)
                Text(project != nil ? "在「\(project!.name)」我们要构建什么？" : "我们要构建什么？")
                    .font(.system(size: MiloTypography.hero, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                    .multilineTextAlignment(.center)
                if let project {
                    Text("\(project.workspacePath) · 分支 \(project.branch)")
                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                        .foregroundStyle(palette.textMuted)
                }
            }

            HStack(spacing: 12) {
                ForEach(cards) { card in
                    Button {
                        onPickStarterPrompt(card.prompt)
                    } label: {
                        VStack(alignment: .leading, spacing: 10) {
                            AppIconView(name: card.icon, size: 18, color: palette.accent)
                            Text(card.title)
                                .font(.system(size: MiloTypography.base, weight: .medium))
                                .foregroundStyle(palette.textPrimary)
                                .multilineTextAlignment(.leading)
                            Spacer(minLength: 0)
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, minHeight: 96, alignment: .topLeading)
                        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(palette.border, lineWidth: 1))
                    }
                    .buttonStyle(.miloPlain)
                }
            }
        }
        .frame(maxWidth: 740)
        .padding(.top, 56)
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
        .background(highlightBackground, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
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
    let showFullThinking: Bool
    let showAllSteps: Bool
    let showBottomActions: Bool
    @Binding var editDraft: String
    let onToggleProcess: () -> Void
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
                        showFullThinking: showFullThinking,
                        showAllSteps: showAllSteps,
                        selectionEnabled: selectionArmed,
                        onToggleProcess: onToggleProcess,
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
                                GhostMsgIconButton(icon: .EDIT, helpText: "编辑并重发", action: onStartEdit)
                            }
                            GhostMsgIconButton(icon: .COPY, helpText: "复制消息") {
                                onCopy(msg.text, "已复制消息")
                            }
                            GhostMsgIconButton(icon: .FORK, helpText: "从此处分叉", action: onFork)
                            if !isReadOnly {
                                GhostMsgIconButton(icon: .TRASH, helpText: "删除此消息", action: onDelete)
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
                        showFullThinking: showFullThinking,
                        showAllSteps: showAllSteps,
                        selectionEnabled: selectionArmed,
                        onToggleProcess: onToggleProcess,
                        onToggleFullThinking: onToggleFullThinking,
                        onShowAllSteps: onShowAllSteps,
                        onCopy: onCopy,
                        onOpenAttachment: onOpenAttachment
                    )
                    .equatable()
                } actions: { isHovered in
                    if !isStreaming && showBottomActions {
                        if isHovered || isLastAssistant {
                            HStack(spacing: 2) {
                                GhostMsgIconButton(icon: .COPY, helpText: "复制回复") {
                                    onCopy(msg.text, "已复制回复")
                                }
                                if !isReadOnly {
                                    GhostMsgIconButton(icon: .REFRESH, helpText: "重新生成", action: onRegenerate)
                                }
                                GhostMsgIconButton(icon: .FORK, helpText: "从此处分叉", action: onFork)
                                if !isReadOnly {
                                    GhostMsgIconButton(icon: .TRASH, helpText: "删除此消息", action: onDelete)
                                }
                            }
                            .opacity(isHovered ? 1 : 0.52)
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
                onCopy(copiedCode, "已复制代码")
            }
            .equatable()
        } actions: { isHovered in
            if isLastChunk {
                HStack(spacing: 2) {
                    GhostMsgIconButton(icon: .COPY, helpText: "复制回复") {
                        onCopy(fullMessageText, "已复制回复")
                    }
                    if !isReadOnly {
                        GhostMsgIconButton(icon: .REFRESH, helpText: "重新生成", action: onRegenerate)
                    }
                    GhostMsgIconButton(icon: .FORK, helpText: "从此处分叉", action: onFork)
                    if !isReadOnly {
                        GhostMsgIconButton(icon: .TRASH, helpText: "删除此消息", action: onDelete)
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
    let showFullThinking: Bool
    let showAllSteps: Bool
    let selectionEnabled: Bool
    let onToggleProcess: () -> Void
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
                        canvasHex: palette.isDark ? "#0E0E11" : "#FFFFFF"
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
                    .background(palette.userBubble, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 18, style: .continuous)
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
            let hasSteps = !msg.processSteps.isEmpty
            let showProcessTrace = isStreaming || hasThinking || hasSteps

            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 7) {
                    ProviderLogoView(provider: prov, size: 15)
                    Text(mName)
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    if let effort = displayEffort, !effort.isEmpty {
                        Text("思考 · \(effort)")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .padding(.horizontal, 7)
                            .frame(height: 20)
                            .background(palette.bgElevated, in: Capsule())
                    }
                }

                if showProcessTrace {
                    ChatProcessTraceCardView(
                        isStreaming: isStreaming,
                        msgText: msg.text,
                        trimmedThinking: trimmedThinking,
                        steps: msg.processSteps,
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

                if trimmedText.isEmpty && !hasCodeSnippet && isStreaming {
                    MiloLiveStreamingStatusView(
                        label: (hasThinking || hasSteps) ? "正在推进任务并整理回复…" : "正在推理中…",
                        fontSize: MiloTypography.base
                    )
                    .padding(.vertical, 2)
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
                        selectionEnabled: selectionEnabled
                    ) { copiedCode in
                        onCopy(copiedCode, "已复制代码")
                    }
                    .equatable()
                    .transition(.opacity)

                    if isStreaming {
                        MiloLiveStreamingStatusView(
                            label: "正在继续推理并生成…",
                            fontSize: MiloTypography.sm
                        )
                        .padding(.top, 2)
                    }
                }

                if let app = msg.approvalCard {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 6) {
                            Text("权限审批")
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.warning)
                            Text(app.riskLabel)
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                            Spacer()
                            Text(app.decision == .APPROVED ? "已批准" : (app.decision == .REJECTED ? "已拒绝" : "待确认"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(app.decision == .APPROVED ? Color(hex: palette.isDark ? "#22C55E" : "#16A34A") : (app.decision == .REJECTED ? palette.danger : palette.warning))
                        }
                        Text(app.title)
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
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))
                }

                if let diff = msg.runDiffCard {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 6) {
                            Text("代码变更摘要")
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.accent)
                            Spacer()
                            Text("\(diff.files.count) 个文件")
                                .font(.system(size: MiloTypography.xs))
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
                                    .font(.system(size: MiloTypography.xs, design: .monospaced))
                                    .foregroundStyle(Color(hex: palette.isDark ? "#22C55E" : "#16A34A"))
                                Text("-\(file.deletions)")
                                    .font(.system(size: MiloTypography.xs, design: .monospaced))
                                    .foregroundStyle(palette.danger)
                            }
                        }
                    }
                    .padding(12)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))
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
                TextField("编辑消息…", text: $editDraft, axis: .vertical)
                    .textFieldStyle(.plain)
                    .focused($isFocused)
                    .font(.system(size: MiloTypography.chat(fontScale)))
                    .padding(12)
                    .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))
                    .onKeyPress(.escape) {
                        if (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() == true {
                            return .ignored
                        }
                        onCancelEdit()
                        return .handled
                    }
                HStack(spacing: 8) {
                    Button("取消", action: onCancelEdit)
                        .buttonStyle(.miloPlain)
                        .padding(.horizontal, 12)
                        .frame(height: 30)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                    Button("保存并重发") {
                        guard canCommit else { return }
                        onCommitEdit()
                    }
                    .buttonStyle(.miloPlain)
                    .disabled(!canCommit)
                    .foregroundStyle(palette.bgSurface)
                    .padding(.horizontal, 14)
                    .frame(height: 30)
                    .background(palette.textPrimary.opacity(canCommit ? 1 : 0.35), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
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

    var body: some View {
        let hasThinking = !trimmedThinking.isEmpty
        let hasSteps = !steps.isEmpty
        let isThinkingLong = trimmedThinking.count > 360 || trimmedThinking.split(separator: "\n", omittingEmptySubsequences: false).count > 8
        let traceHeader = MiloProcessTraceHelper.processHeaderPresentation(
            isStreaming: isStreaming,
            msgText: msgText,
            thinkingRaw: trimmedThinking,
            steps: steps
        )

        VStack(alignment: .leading, spacing: 6) {
            Button {
                onToggleProcess()
            } label: {
                HStack(spacing: 7) {
                    if traceHeader.isFatalError {
                        ActivityDotView(activity: .FAILED)
                    } else if isStreaming {
                        ActivityDotView(activity: .RUNNING)
                    } else {
                        ActivityDotView(activity: .COMPLETED_DOT)
                    }
                    Text(traceHeader.title)
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(traceHeader.isFatalError ? palette.danger : palette.textPrimary)
                        .lineLimit(1)
                    if !traceHeader.rightMeta.isEmpty {
                        Text(traceHeader.rightMeta)
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .monospacedDigit()
                            .foregroundStyle(traceHeader.isFatalError ? palette.danger : palette.textMuted)
                    }
                    MiloIconView(.CHEVRON_DOWN, size: 13)
                        .foregroundStyle(palette.textMuted)
                        .rotationEffect(.degrees(isProcessExpanded ? 180 : 0))
                }
                .padding(.horizontal, 11)
                .frame(height: 30)
                .background(palette.bgElevated, in: Capsule())
                .overlay(
                    Capsule().stroke(
                        traceHeader.isFatalError
                            ? palette.danger.opacity(0.42)
                            : (isStreaming ? palette.accent.opacity(0.28) : palette.border),
                        lineWidth: 1
                    )
                )
            }
            .buttonStyle(.miloPlain)

            if isProcessExpanded && (hasThinking || hasSteps) {
                let collapsedMidCount = (!showAllSteps && steps.count > 8) ? (steps.count - 7) : 0
                let visibleSteps: [BotProcessStep] = collapsedMidCount > 0
                    ? Array(steps.prefix(2)) + Array(steps.suffix(5))
                    : steps

                VStack(alignment: .leading, spacing: 8) {
                    if hasThinking {
                        VStack(alignment: .leading, spacing: 6) {
                            if selectionEnabled {
                                Text(trimmedThinking)
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(palette.textSecondary)
                                    .lineLimit(showFullThinking ? nil : 10)
                                    .textSelection(.enabled)
                            } else {
                                Text(trimmedThinking)
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(palette.textSecondary)
                                    .lineLimit(showFullThinking ? nil : 10)
                            }
                            if isThinkingLong {
                                Button(showFullThinking ? "收起思考" : "展开全部") {
                                    onToggleFullThinking()
                                }
                                .buttonStyle(.miloPlain)
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.accent)
                            }
                        }
                    }
                    if hasThinking && hasSteps {
                        Rectangle().fill(palette.border).frame(height: 1)
                    }
                    ForEach(Array(visibleSteps.enumerated()), id: \.offset) { idx, st in
                        if collapsedMidCount > 0 && idx == 2 {
                            Button {
                                onShowAllSteps()
                            } label: {
                                Text("… 已折叠中间 \(collapsedMidCount) 步（点击展开全部）…")
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(palette.accent)
                                    .padding(.vertical, 2)
                            }
                            .buttonStyle(.miloPlain)
                            Rectangle().fill(palette.border).frame(height: 1)
                        }
                        VStack(alignment: .leading, spacing: 3) {
                            HStack {
                                Text(st.title)
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(st.isWarning ? palette.danger : palette.textPrimary)
                                Spacer()
                                Text(st.durationLabel)
                                    .font(.system(size: MiloTypography.xs))
                                    .monospacedDigit()
                                    .foregroundStyle(st.isWarning ? palette.danger : palette.textMuted)
                            }
                            let cleanedCmd = MiloProcessTraceHelper.cleanCommandPreview(st.command, maxChars: 140)
                            if !cleanedCmd.isEmpty {
                                Text("$ \(cleanedCmd)")
                                    .font(.system(size: MiloTypography.xs, design: .monospaced))
                                    .foregroundStyle(palette.accent)
                                    .lineLimit(2)
                            }
                            if !st.outputLog.isEmpty {
                                Text(st.outputLog)
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textSecondary)
                                    .lineLimit(3)
                            }
                        }
                        if idx < visibleSteps.count - 1 {
                            Rectangle().fill(palette.border).frame(height: 1)
                        }
                    }
                }
                .padding(12)
                .frame(maxWidth: 660, alignment: .leading)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))
            }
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
                .background(hovering ? palette.bgHover : Color.clear, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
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
                Text("允许").font(.system(size: MiloTypography.sm, weight: .semibold))
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.small)

            Button {
                send(approve: false)
            } label: {
                Text("拒绝").font(.system(size: MiloTypography.sm, weight: .medium))
            }
            .buttonStyle(.bordered)
            .controlSize(.small)

            if submitted {
                Text("已提交…")
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
            }
            Spacer()
        }
        .disabled(submitted)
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
