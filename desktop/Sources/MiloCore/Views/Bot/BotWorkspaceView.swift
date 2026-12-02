import AppKit
import SwiftUI
import UniformTypeIdentifiers

public struct BotWorkspaceView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.controlActiveState) private var controlActiveState
    @Bindable public var store: AppStore

    @State private var showModelPopover = false
    @State private var showPlusPopover = false
    @State private var showMorePopover = false
    @State private var showDiscussionModePopover = false
    @State private var showMiniProgramPopover = false
    @State private var showMentionTray = false

    @State private var showQueueSheet = false
    @State private var showForwardSheet = false
    @State private var showNewTopicSheet = false
    @State private var renamingBucket: (id: String, title: String, isGroup: Bool)? = nil
    @State private var renameBucketDraft = ""
    @State private var confirmClearMessages = false
    @State private var confirmDeleteMulti = false

    @State private var draftText = ""
    @State private var draftSyncTask: Task<Void, Never>? = nil
    @State private var syncedScopeKey = ""
    @State private var isDropTargeted = false
    @State private var lightboxAttachment: ComposerAttachment? = nil
    @State private var botPasteCoordinator = MiloPasteKeyCoordinator()

    @State private var newTopicTitle = ""
    @State private var newTopicSoul = ""
    @State private var replyQuote: BotReplyQuote? = nil
    @State private var attachments: [ComposerAttachment] = []
    @State private var multiSelectMode = false
    @State private var selectedBubbleIds: Set<String> = []
    @State private var editingQueuedId: String? = nil
    @State private var editingQueuedText = ""
    @State private var forwardTargets: Set<String> = []
    @State private var forwardMerged = true
    @State private var forwardNote = ""
    @State private var viewingForwardRecord: BotForwardRecord? = nil
    @State private var activeJumpBubbleId: String? = nil
    @State private var jumpHighlightTask: Task<Void, Never>? = nil
    @State private var botJumpSeq: Int = 0
    @State private var botJumpRequest: MiloVirtualScrollJump? = nil
    @State private var botSendScrollTrigger: Int = 0
    @State private var dismissedMentionHintBubbleId: String? = nil
    @State private var headerAvatarBurst: BotAvatarBurstTrigger? = nil
    @State private var headerBurstSeq: Int = 0
    @State private var headerPunctuationPulse: BotAvatarPunctuationPulse? = nil
    @State private var headerPunctSeq: Int = 0
    @State private var lastObservedRunState: BotRunState = .IDLE
    @State private var lastObservedLiveAction: BotAvatarAction? = nil
    @State private var lastObservedLiveEye: BotAvatarEyeStyle? = nil
    @State private var lastStreamedBubbleId: String? = nil
    @State private var lastStreamedTextLen: Int = 0
    @State private var botComposerFocusTrigger: Int = 0
    @State private var isBotComposerFocusedState: Bool = false

    public init(store: AppStore) {
        self.store = store
    }

    private var state: AppState { store.state }

    public var body: some View {
        switch state.botViewMode {
        case .PROFILE:
            if let bid = state.viewingBotProfileId, let bot = store.botById(bid) {
                BotProfileView(store: store, bot: bot)
                    .id(bot.id)
            } else {
                botChatStage
            }
        case .GROUP_PROFILE:
            if let gid = state.viewingGroupProfileConvId,
               let conv = state.botConversations.first(where: { $0.id == gid }) {
                GroupProfileView(store: store, conv: conv)
                    .id(conv.id)
            } else {
                botChatStage
            }
        case .CREATE_BOT:
            CreateBotView(store: store)
        case .CREATE_GROUP:
            CreateGroupView(store: store)
        case .CHAT:
            botChatStage
        }
    }

    @ViewBuilder
    private var botChatStage: some View {
        let conv = state.botConversations.first { $0.id == state.activeBotConversationId } ?? state.botConversations.first
        let currentScope = conv.map { botScopeKey($0) } ?? ""

        VStack(spacing: 0) {
            if let conv {
                let primaryBot = store.botById(conv.botId)
                let members = conv.memberBotIds.compactMap { store.botById($0) }
                let host = store.hostById(conv.hostId)
                let messages = store.activeBotMessages(conv)
                let modelConfig = store.currentBotConversationModelConfig(conv.id)

                botTopBar(conv: conv, primaryBot: primaryBot, members: members)

                if conv.kind == .GROUP || !conv.sideChats.isEmpty {
                    botTopicOrSideBar(conv: conv)
                }

                botMessageFeed(conv: conv, messages: messages)

                if multiSelectMode {
                    botMultiSelectBar(conv: conv)
                } else {
                    botComposerDock(conv: conv, primaryBot: primaryBot, members: members, host: host, modelConfig: modelConfig)
                }
            } else {
                Spacer()
                VStack(spacing: 14) {
                    MiloIconView(.BOT, size: 36)
                        .foregroundStyle(palette.textMuted)
                    Text("暂无进行中的助手对话")
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text("从左侧通讯录选择一位助手，或创建一个新的助手与协作群")
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                    HStack(spacing: 10) {
                        MiloPillButton(title: "新建助手", icon: .PLUS, isActive: true) {
                            store.openCreateBotPage()
                        }
                        MiloPillButton(title: "新建团队群", icon: .USERS) {
                            store.openCreateGroupPage()
                        }
                    }
                    .padding(.top, 4)
                }
                .padding(28)
                Spacer()
            }
        }
        .background(palette.bgChat)
        .overlay {
            if isDropTargeted {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .strokeBorder(palette.accent, style: StrokeStyle(lineWidth: 2, dash: [8, 5]))
                    .background(palette.accentSoft.opacity(0.35), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .padding(12)
                    .allowsHitTesting(false)
            }
        }
        .onDrop(of: [.fileURL], isTargeted: $isDropTargeted) { providers in
            guard conv != nil, !currentScope.isEmpty else { return false }
            return handleDroppedBotFiles(providers, targetScopeKey: currentScope)
        }
        .onAppear {
            if let conv {
                syncedScopeKey = botScopeKey(conv)
                lastObservedRunState = conv.runState
                draftText = store.currentBotDraft(conv)
                attachments = store.currentBotScopeAttachments(scopeKey: syncedScopeKey)
                if conv.kind != .GROUP && conv.runState == .IDLE {
                    fireHeaderAvatarBurst(.winkGreet, durationSec: 1.35)
                }
            }
        }
        .onChange(of: conv?.liveAction) { _, newAction in
            if let act = BotAvatarAction.fromWireKey(newAction) {
                lastObservedLiveAction = act
            }
        }
        .onChange(of: conv?.liveEye) { _, newEye in
            if let eye = BotAvatarEyeStyle.fromWireKey(newEye) {
                lastObservedLiveEye = eye
            }
        }
        .onChange(of: conv.flatMap { store.activeBotMessages($0).last(where: { !$0.isContextResetMarker }) }?.text.count ?? 0) { _, _ in
            guard let conv, conv.runState == .RUNNING,
                  let last = store.activeBotMessages(conv).last(where: { !$0.isContextResetMarker }),
                  !last.isFromUser, last.deliveryStatus == .REPLYING else { return }
            let txt = last.text
            if lastStreamedBubbleId != last.id {
                lastStreamedBubbleId = last.id
                lastStreamedTextLen = txt.count
            } else if txt.count > lastStreamedTextLen {
                let startIdx = txt.index(txt.startIndex, offsetBy: min(lastStreamedTextLen, txt.count))
                let added = txt[startIdx...]
                lastStreamedTextLen = txt.count
                if let cue = added.last(where: { $0 == "?" || $0 == "？" || $0 == "!" || $0 == "！" || $0 == "…" }) {
                    headerPunctSeq &+= 1
                    headerPunctuationPulse = BotAvatarPunctuationPulse(id: headerPunctSeq, char: cue)
                }
            }
        }
        .onChange(of: conv?.runState) { oldState, newState in
            guard let newState else { return }
            let prev = oldState ?? lastObservedRunState
            lastObservedRunState = newState
            if prev == .RUNNING && newState == .IDLE && conv?.kind != .GROUP {
                let lastMsg = conv.flatMap { store.activeBotMessages($0).last(where: { !$0.isContextResetMarker }) }
                let failedOrInterrupted = lastMsg != nil && !(lastMsg!.isFromUser) &&
                    (lastMsg?.deliveryStatus == .FAILED || lastMsg?.deliveryStatus == .INTERRUPTED)
                let afterglow = BotAvatarMotionEngine.resolveCompletionAfterglow(
                    lastAction: lastObservedLiveAction,
                    lastEye: lastObservedLiveEye,
                    failedOrInterrupted: failedOrInterrupted
                )
                fireHeaderAvatarBurst(afterglow.action, durationSec: 2.0, eyeOverride: afterglow.eye)
                lastObservedLiveAction = nil
                lastObservedLiveEye = nil
                lastStreamedBubbleId = nil
                lastStreamedTextLen = 0
            }
        }
        .onChange(of: currentScope) { oldScope, newScope in
            draftSyncTask?.cancel()
            draftSyncTask = nil
            if !oldScope.isEmpty {
                let parts = oldScope.split(separator: "|", omittingEmptySubsequences: false).map(String.init)
                let oldConvId = parts.count > 0 ? parts[0] : ""
                let oldTopicId = parts.count > 1 && !parts[1].isEmpty ? parts[1] : nil
                let oldSideId = parts.count > 2 && !parts[2].isEmpty ? parts[2] : nil
                if !oldConvId.isEmpty {
                    store.updateBotConversationDraft(
                        oldConvId,
                        draft: draftText,
                        explicitTopicId: oldTopicId,
                        explicitSideChatId: oldSideId,
                        useExplicitScope: true
                    )
                }
                store.setBotScopeAttachments(attachments, scopeKey: oldScope)
            }
            syncedScopeKey = newScope
            draftText = conv.map { store.currentBotDraft($0) } ?? ""
            attachments = newScope.isEmpty ? [] : store.currentBotScopeAttachments(scopeKey: newScope)
            showPlusPopover = false
            showMorePopover = false
            showDiscussionModePopover = false
            showMiniProgramPopover = false
            showMentionTray = false
            replyQuote = nil
            multiSelectMode = false
            selectedBubbleIds.removeAll()
            editingQueuedId = nil
            activeJumpBubbleId = nil
        }
        .onDisappear {
            draftSyncTask?.cancel()
            draftSyncTask = nil
            if let conv {
                let scopeKey = botScopeKey(conv)
                store.updateBotConversationDraft(
                    conv.id,
                    draft: draftText,
                    explicitTopicId: conv.activeTopicId,
                    explicitSideChatId: conv.activeSideChatId,
                    useExplicitScope: true
                )
                store.setBotScopeAttachments(attachments, scopeKey: scopeKey)
            }
        }
        .sheet(isPresented: $showNewTopicSheet) {
            if let conv {
                ZStack {
                    botNewTopicSheet(conv: conv)
                    ToastOverlayView(store: store)
                }
                .environment(\.miloPalette, palette)
                .miloSheetChrome()
            }
        }
        .sheet(isPresented: $showQueueSheet) {
            if let conv {
                ZStack {
                    queueManagementSheet(conv: conv)
                    ToastOverlayView(store: store)
                }
                .environment(\.miloPalette, palette)
                .miloSheetChrome()
            }
        }
        .sheet(isPresented: $showForwardSheet) {
            if let conv {
                ZStack {
                    forwardBubblesSheet(conv: conv)
                    ToastOverlayView(store: store)
                }
                .environment(\.miloPalette, palette)
                .miloSheetChrome()
            }
        }
        .sheet(isPresented: Binding(get: { renamingBucket != nil }, set: { if !$0 { renamingBucket = nil } })) {
            if let conv, let bucket = renamingBucket {
                ZStack {
                    renameBucketSheet(conv: conv, bucket: bucket)
                    ToastOverlayView(store: store)
                }
                .environment(\.miloPalette, palette)
                .miloSheetChrome()
            }
        }
        .sheet(isPresented: Binding(get: { viewingForwardRecord != nil }, set: { if !$0 { viewingForwardRecord = nil } })) {
            if let record = viewingForwardRecord {
                ZStack {
                    forwardRecordDetailSheet(record: record)
                    ToastOverlayView(store: store)
                }
                .environment(\.miloPalette, palette)
                .miloSheetChrome()
            }
        }
        .sheet(item: $lightboxAttachment) { att in
            AttachmentLightboxSheet(attachment: att) {
                lightboxAttachment = nil
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .alert(
            "清空当前对话消息？",
            isPresented: $confirmClearMessages
        ) {
            Button("清空消息", role: .destructive) {
                if let conv, store.clearBotConversationMessages(conv.id) {
                    store.showToast("已清空当前对话消息")
                }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("仅移除当前对话视图中的消息记录，该助手的 SOUL.md 人设与 MEMORY.md 长期记忆仍会完整保留。")
        }
        .alert(
            "删除所选的 \(selectedBubbleIds.count) 条消息？",
            isPresented: $confirmDeleteMulti
        ) {
            Button("删除", role: .destructive) {
                if let conv {
                    let cnt = store.deleteBotBubbles(conv.id, bubbleIds: Array(selectedBubbleIds))
                    if cnt > 0 { store.showToast("已删除 \(cnt) 条消息") }
                }
                selectedBubbleIds.removeAll()
                multiSelectMode = false
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("删除后不可恢复，但助手记忆中的已保存要点不会丢失。")
        }
    }

    private func botScopeKey(_ conv: BotConversation) -> String {
        "\(conv.id)|\(conv.activeTopicId ?? "")|\(conv.activeSideChatId ?? "")"
    }

    private func scheduleDraftSync(_ convId: String, text: String) {
        let targetScope = syncedScopeKey
        let parts = targetScope.split(separator: "|", omittingEmptySubsequences: false).map(String.init)
        let topicId = parts.count > 1 && !parts[1].isEmpty ? parts[1] : nil
        let sideChatId = parts.count > 2 && !parts[2].isEmpty ? parts[2] : nil
        draftSyncTask?.cancel()
        draftSyncTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(180))
            guard !Task.isCancelled else { return }
            store.updateBotConversationDraft(convId, draft: text, explicitTopicId: topicId, explicitSideChatId: sideChatId, useExplicitScope: true)
        }
    }

    private func handleDroppedBotFiles(_ providers: [NSItemProvider], targetScopeKey: String) -> Bool {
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
                    id: "att_bot_drop_\(Int(Date().timeIntervalSince1970 * 1000))_\(idx)",
                    kind: kind,
                    name: url.lastPathComponent,
                    uriString: url.absoluteString,
                    mimeType: mime,
                    sizeBytes: size
                )
                Task { @MainActor in
                    let next = store.currentBotScopeAttachments(scopeKey: targetScopeKey) + [att]
                    store.setBotScopeAttachments(next, scopeKey: targetScopeKey)
                    if syncedScopeKey == targetScopeKey {
                        attachments = next
                    }
                    store.showToast("已添加附件「\(url.lastPathComponent)」")
                }
            }
        }
        return accepted
    }

    // MARK: - Top Bar (52pt, Quiet Luxury + Clean Popover Menus)

    @ViewBuilder
    private func botTopBar(conv: BotConversation, primaryBot: BotContact?, members: [BotContact]) -> some View {
        HStack(spacing: 10) {
            if !state.sidebarOpen {
                MiloIconButton(icon: .PANEL_LEFT, size: 15, helpText: "展开侧边栏 (⌘B)") {
                    store.toggleSidebar()
                }
            }

            if conv.kind == .GROUP {
                Button {
                    store.openBotGroupProfile(conv.id)
                } label: {
                    GroupMosaicAvatarView(members: members, size: 30)
                }
                .buttonStyle(.miloPlain)
                .help("查看群聊资料与成员")
            } else if let primaryBot {
                let isConvActive = conv.runState == .RUNNING
                    || conv.runState == .APPROVAL_PAUSED
                    || conv.runState == .QUESTION_PENDING
                    || conv.runState == .TAKEOVER_REQUIRED
                BotAvatarView(
                    style: primaryBot.avatarStyle,
                    color: primaryBot.avatarColor,
                    size: 30,
                    mood: headerAvatarMood(conv: conv),
                    liveAction: isConvActive ? conv.liveAction : nil,
                    liveEye: isConvActive ? conv.liveEye : nil,
                    compactReadabilityBoost: true,
                    burstTrigger: headerAvatarBurst,
                    punctuationPulse: headerPunctuationPulse,
                    onPokeAction: { _ in }
                )
                .help("点按戳一戳 \(primaryBot.name)")
            }

            Button {
                if conv.kind == .GROUP {
                    store.openBotGroupProfile(conv.id)
                } else if let primaryBot {
                    store.openBotProfile(primaryBot.id)
                }
            } label: {
                HStack(spacing: 10) {
                    VStack(alignment: .leading, spacing: 1) {
                        let liveEmoji = botLiveHeaderEmoji(conv: conv)
                        HStack(spacing: 5) {
                            Text(store.conversationDisplayName(conv))
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)
                                .lineLimit(1)

                            if let liveEmoji {
                                Text(liveEmoji)
                                    .font(.system(size: MiloTypography.base))
                                    .transition(.scale(scale: 0.78).combined(with: .opacity))
                                    .id(liveEmoji)
                            }

                            if conv.kind != .GROUP, let sid = conv.activeSideChatId,
                               let sc = conv.sideChats.first(where: { $0.id == sid }) {
                                Text("#\(sc.title)")
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(palette.accent)
                                    .padding(.horizontal, 6)
                                    .frame(height: 19)
                                    .background(palette.accentSoft, in: Capsule())
                            }

                            if conv.isPinned {
                                MiloIconView(.PIN, size: 13)
                                    .foregroundStyle(palette.textMuted)
                            }
                            if conv.isMuted {
                                MiloIconView(.BELL_OFF, size: 13)
                                    .foregroundStyle(palette.textMuted)
                            }
                        }

                        let liveHeaderText = botLiveHeaderStatus(conv: conv)
                        HStack(spacing: 6) {
                            if let liveHeaderText {
                                BotHeaderLiveDot(color: conv.runState == .APPROVAL_PAUSED ? palette.warning : palette.accent)
                                Text(liveHeaderText)
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(conv.runState == .APPROVAL_PAUSED ? palette.warning : palette.accent)
                                    .lineLimit(1)
                            } else {
                                Text(botHeaderSubtitle(conv: conv, primaryBot: primaryBot, members: members))
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                                    .lineLimit(1)
                            }
                        }
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.miloPlain)
            .help(conv.kind == .GROUP ? "查看群聊资料与成员" : "查看助手资料与 MEMORY.md")

            Spacer(minLength: 8)

            if multiSelectMode {
                Text("已选 \(selectedBubbleIds.count) 条")
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                MiloPillButton(title: "完成", isActive: true) {
                    multiSelectMode = false
                    selectedBubbleIds.removeAll()
                }
            } else {
                if conv.runState == .RUNNING || conv.runState == .APPROVAL_PAUSED {
                    Button {
                        store.stopBotConversationRun(conv.id)
                        store.showToast("已停止当前运行")
                    } label: {
                        HStack(spacing: 5) {
                            MiloIconView(.STOP, size: 13)
                            Text("停止")
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                        }
                        .foregroundStyle(palette.danger)
                        .padding(.horizontal, 10)
                        .frame(height: 28)
                        .background(palette.dangerSoft, in: Capsule())
                    }
                    .buttonStyle(.miloPlain)
                }

                if !conv.queuedPrompts.isEmpty {
                    MiloPillButton(title: "队列 \(conv.queuedPrompts.count)", icon: .CLOCK) {
                        showQueueSheet = true
                    }
                }

                if conv.kind == .GROUP {
                    Button {
                        showDiscussionModePopover.toggle()
                    } label: {
                        HStack(spacing: 5) {
                            MiloIconView(.SPARKLE, size: 14)
                            Text(SeedData.groupDiscussionMeta(conv.discussionMode).shortLabel)
                                .font(.system(size: MiloTypography.sm, weight: .medium))
                            MiloIconView(.CHEVRON_DOWN, size: 13)
                                .foregroundStyle(palette.textMuted)
                        }
                        .foregroundStyle(palette.accent)
                        .padding(.horizontal, 10)
                        .frame(height: 30)
                        .background(palette.accentSoft, in: Capsule())
                    }
                    .buttonStyle(.miloPlain)
                    .help("切换群讨论协作模式")
                    .popover(isPresented: $showDiscussionModePopover, arrowEdge: .bottom) {
                        VStack(spacing: 2) {
                            ForEach(GroupDiscussionMode.allCases, id: \.self) { mode in
                                let meta = SeedData.groupDiscussionMeta(mode)
                                MiloPopoverMenuRow(
                                    title: meta.label,
                                    subtitle: meta.shortLabel,
                                    isSelected: conv.discussionMode == mode,
                                    leading: {
                                        MiloIconView(.SPARKLE, size: 15)
                                            .foregroundStyle(conv.discussionMode == mode ? palette.accent : palette.textSecondary)
                                    }
                                ) {
                                    store.setGroupDiscussionMode(conv.id, mode: mode)
                                    showDiscussionModePopover = false
                                    store.showToast("已切换为「\(meta.label)」")
                                }
                            }
                        }
                        .padding(6)
                        .frame(width: 248)
                        .miloPopoverChrome()
                    }
                }

                if state.miniProgramScheme != .SCHEME_2_PANEL_FIXED {
                    MiloIconButton(
                        icon: .MINI_PROGRAM,
                        size: 16,
                        isActive: showMiniProgramPopover,
                        helpText: "打开内置小程序"
                    ) {
                        showMiniProgramPopover.toggle()
                    }
                    .popover(isPresented: $showMiniProgramPopover, arrowEdge: .bottom) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("内置小程序")
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.textMuted)
                                .padding(.horizontal, 10)
                                .padding(.top, 4)
                                .padding(.bottom, 4)

                            ForEach(state.miniPrograms) { mp in
                                MiloPopoverMenuRow(
                                    title: mp.name,
                                    subtitle: mp.category,
                                    leading: {
                                        AppIconView(name: mp.icon, size: 15, color: Color(hex: mp.accentColor))
                                    }
                                ) {
                                    showMiniProgramPopover = false
                                    store.openMiniProgram(mp)
                                }
                            }
                        }
                        .padding(6)
                        .frame(width: 236)
                        .miloPopoverChrome()
                    }
                }

                MiloIconButton(
                    icon: .MORE_DOTS,
                    size: 16,
                    isActive: showMorePopover,
                    helpText: "更多会话操作与资料"
                ) {
                    showMorePopover.toggle()
                }
                .popover(isPresented: $showMorePopover, arrowEdge: .bottom) {
                    VStack(spacing: 2) {
                        MiloPopoverMenuRow(
                            title: conv.kind == .GROUP ? "群聊资料与成员" : "助手资料与记忆",
                            leading: {
                                MiloIconView(conv.kind == .GROUP ? .USERS : .BOT, size: 15)
                                    .foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            if conv.kind == .GROUP {
                                store.openBotGroupProfile(conv.id)
                            } else if let primaryBot {
                                store.openBotProfile(primaryBot.id)
                            }
                        }

                        MiloPopoverMenuRow(
                            title: conv.kind == .GROUP ? "新建群话题…" : "开启独立旁聊…",
                            leading: {
                                MiloIconView(.PLUS, size: 15).foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            newTopicTitle = ""
                            newTopicSoul = ""
                            showNewTopicSheet = true
                        }

                        MiloPopoverMenuRow(
                            title: conv.isPinned ? "取消置顶" : "置顶对话",
                            leading: {
                                MiloIconView(conv.isPinned ? .UNPIN : .PIN, size: 15)
                                    .foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            let pinned = store.toggleBotConversationPinned(conv.id)
                            store.showToast(pinned ? "已置顶会话" : "已取消置顶")
                        }

                        MiloPopoverMenuRow(
                            title: conv.isMuted ? "恢复消息提醒" : "消息免打扰",
                            leading: {
                                MiloIconView(.BELL_OFF, size: 15).foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            let muted = store.toggleBotConversationMuted(conv.id)
                            store.showToast(muted ? "已开启免打扰" : "已恢复消息提醒")
                        }

                        MiloPopoverMenuRow(
                            title: "多选消息与转发",
                            leading: {
                                MiloIconView(.MULTI_SELECT, size: 15).foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            selectedBubbleIds.removeAll()
                            multiSelectMode = true
                        }

                        MiloPopoverMenuRow(
                            title: "重置引擎上下文 (/reset)",
                            leading: {
                                MiloIconView(.REFRESH, size: 15).foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            store.resetBotConversationContext(conv.id)
                            store.showToast("已重置引擎上下文")
                        }

                        Rectangle().fill(palette.border).frame(height: 1).padding(.vertical, 3)

                        MiloPopoverMenuRow(
                            title: "清空当前对话消息",
                            leading: {
                                MiloIconView(.TRASH, size: 15).foregroundStyle(palette.danger)
                            }
                        ) {
                            showMorePopover = false
                            confirmClearMessages = true
                        }
                    }
                    .padding(6)
                    .frame(width: 230)
                    .miloPopoverChrome()
                }
            }
        }
        .padding(.horizontal, 18)
        .frame(height: 52)
        .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
        .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
    }

    private func botLiveHeaderEmoji(conv: BotConversation) -> String? {
        let last = store.activeBotMessages(conv).last { !$0.isContextResetMarker }
        let isBotLast = last != nil && !(last!.isFromUser)
        return BotPresenceEmoji.resolve(
            runState: conv.runState,
            liveStatusText: conv.liveStatusText,
            activityLabel: isBotLast ? last?.activityLabel : nil,
            hasThinking: isBotLast && !(last?.thinkingText?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true),
            hasStreamingText: isBotLast && last?.deliveryStatus == .REPLYING && !(last?.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true),
            hasProcessSteps: isBotLast && !(last?.processSteps.isEmpty ?? true),
            liveEmoji: conv.liveEmoji
        )
    }

    private func botLiveHeaderStatus(conv: BotConversation) -> String? {
        let custom = conv.liveStatusText?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        switch conv.runState {
        case .RUNNING:
            if !custom.isEmpty { return custom }
            let active = store.activeBotMessages(conv).last
            if let act = active?.activityLabel, !act.isEmpty { return act }
            if let think = active?.thinkingText, !think.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
               (active?.text.isEmpty ?? true) {
                return "正在思考…"
            }
            return "正在输入…"
        case .APPROVAL_PAUSED:
            return custom.isEmpty ? "等待你确认" : custom
        case .QUESTION_PENDING:
            return custom.isEmpty ? "等待你选择" : custom
        case .TAKEOVER_REQUIRED:
            return custom.isEmpty ? "等待你接管" : custom
        case .IDLE, .SCHEDULED_WATCH:
            return nil
        }
    }

    private func fireHeaderAvatarBurst(_ action: BotAvatarAction, durationSec: Double? = nil, eyeOverride: BotAvatarEyeStyle? = nil) {
        headerBurstSeq &+= 1
        headerAvatarBurst = BotAvatarBurstTrigger(id: headerBurstSeq, action: action, durationSec: durationSec, eyeOverride: eyeOverride)
    }

    private func headerAvatarMood(conv: BotConversation) -> BotAvatarMood {
        let isWaiting = conv.runState == .APPROVAL_PAUSED
            || conv.runState == .QUESTION_PENDING
            || conv.runState == .TAKEOVER_REQUIRED
        let last = store.activeBotMessages(conv).last { !$0.isContextResetMarker }
        let isBotLast = last != nil && !(last!.isFromUser)
        return BotAvatarMotionEngine.resolveMood(
            isRunning: conv.runState == .RUNNING,
            isWaiting: isWaiting,
            liveStatusText: conv.liveStatusText,
            activityLabel: isBotLast ? last?.activityLabel : nil,
            hasThinking: isBotLast && !(last?.thinkingText?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true),
            hasStreamingText: isBotLast && last?.deliveryStatus == .REPLYING && !(last?.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true),
            hasProcessSteps: isBotLast && !(last?.processSteps.isEmpty ?? true)
        )
    }

    private func botHeaderSubtitle(conv: BotConversation, primaryBot: BotContact?, members: [BotContact]) -> String {
        if conv.kind == .GROUP {
            return "\(members.count) 位队友 · \(SeedData.groupDiscussionMeta(conv.discussionMode).label)"
        }
        if let primaryBot {
            let role = primaryBot.roleKind == .DISPATCHER ? "幕僚长总控" : primaryBot.roleTag
            return "\(role) · \(primaryBot.handle)"
        }
        return "助手对话"
    }

    // MARK: - Conditional Topic / Side-Chat Strip

    @ViewBuilder
    private func botTopicOrSideBar(conv: BotConversation) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                if conv.kind == .GROUP {
                    ForEach(conv.topics) { topic in
                        let active = conv.activeTopicId == topic.id
                        Button {
                            store.selectGroupTopic(conv.id, topicId: topic.id)
                        } label: {
                            HStack(spacing: 5) {
                                Text("#\(topic.title)")
                                    .font(.system(size: MiloTypography.sm, weight: active ? .semibold : .medium))
                                if topic.hasUnread && !active {
                                    Circle().fill(palette.danger).frame(width: 6, height: 6)
                                }
                            }
                            .foregroundStyle(active ? palette.bgSurface : palette.textSecondary)
                            .padding(.horizontal, 11)
                            .frame(height: 28)
                            .background(active ? palette.textPrimary : palette.bgElevated, in: Capsule())
                        }
                        .buttonStyle(.miloPlain)
                        .contextMenu {
                            Button("重命名话题") {
                                renameBucketDraft = topic.title
                                renamingBucket = (topic.id, topic.title, true)
                            }
                            if conv.topics.count > 1 {
                                Button("删除话题", role: .destructive) {
                                    store.deleteGroupTopic(conv.id, topicId: topic.id)
                                }
                            }
                        }
                    }

                    Button {
                        newTopicTitle = ""
                        newTopicSoul = ""
                        showNewTopicSheet = true
                    } label: {
                        HStack(spacing: 4) {
                            MiloIconView(.PLUS, size: 13)
                            Text("新话题")
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                        }
                        .foregroundStyle(palette.textMuted)
                        .padding(.horizontal, 10)
                        .frame(height: 28)
                        .background(palette.bgSurface, in: Capsule())
                        .overlay(Capsule().stroke(palette.border, lineWidth: 1))
                    }
                    .buttonStyle(.miloPlain)
                } else {
                    let mainActive = conv.activeSideChatId == nil
                    Button {
                        store.selectBotSideChat(conv.id, sideChatId: nil)
                    } label: {
                        Text("主聊")
                            .font(.system(size: MiloTypography.sm, weight: mainActive ? .semibold : .medium))
                            .foregroundStyle(mainActive ? palette.bgSurface : palette.textSecondary)
                            .padding(.horizontal, 11)
                            .frame(height: 28)
                            .background(mainActive ? palette.textPrimary : palette.bgElevated, in: Capsule())
                    }
                    .buttonStyle(.miloPlain)

                    ForEach(conv.sideChats) { sc in
                        let active = conv.activeSideChatId == sc.id
                        Button {
                            store.selectBotSideChat(conv.id, sideChatId: sc.id)
                        } label: {
                            HStack(spacing: 5) {
                                Text("#\(sc.title)")
                                    .font(.system(size: MiloTypography.sm, weight: active ? .semibold : .medium))
                                if sc.hasUnread && !active {
                                    Circle().fill(palette.danger).frame(width: 6, height: 6)
                                }
                            }
                            .foregroundStyle(active ? palette.bgSurface : palette.textSecondary)
                            .padding(.horizontal, 11)
                            .frame(height: 28)
                            .background(active ? palette.textPrimary : palette.bgElevated, in: Capsule())
                        }
                        .buttonStyle(.miloPlain)
                        .contextMenu {
                            Button("重命名旁聊") {
                                renameBucketDraft = sc.title
                                renamingBucket = (sc.id, sc.title, false)
                            }
                            Button("删除旁聊", role: .destructive) {
                                store.deleteBotSideChat(conv.id, sideChatId: sc.id)
                            }
                        }
                    }

                    Button {
                        newTopicTitle = ""
                        newTopicSoul = ""
                        showNewTopicSheet = true
                    } label: {
                        HStack(spacing: 4) {
                            MiloIconView(.PLUS, size: 13)
                            Text("新旁聊")
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                        }
                        .foregroundStyle(palette.textMuted)
                        .padding(.horizontal, 10)
                        .frame(height: 28)
                        .background(palette.bgSurface, in: Capsule())
                        .overlay(Capsule().stroke(palette.border, lineWidth: 1))
                    }
                    .buttonStyle(.miloPlain)
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 7)
        }
        .background(palette.bgChat)
        .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }
    }

    // MARK: - Message Stream

    private func triggerBotJump(to bubbleId: String) {
        triggerJumpHighlight(bubbleId)
        botJumpSeq += 1
        botJumpRequest = MiloVirtualScrollJump(seq: botJumpSeq, rowId: bubbleId, anchor: .center, animated: true)
    }

    private func combineBotBubble(_ bubble: BotChatBubble, into hasher: inout Hasher) {
        hasher.combine(bubble.id)
        hasher.combine(bubble.isFromUser)
        hasher.combine(bubble.text)
        hasher.combine(bubble.timestamp)
        hasher.combine(bubble.miniProgramTag)
        hasher.combine(bubble.speakerBotId)
        hasher.combine(bubble.engineBadge)
        hasher.combine(bubble.deliveryStatus.rawValue)
        hasher.combine(bubble.thinkingText)
        hasher.combine(bubble.activityLabel)
        hasher.combine(bubble.reactions.count)
        for r in bubble.reactions {
            hasher.combine(r.emoji)
            hasher.combine(r.actorId)
            hasher.combine(r.isFromUser)
        }
        hasher.combine(bubble.isProcessExpanded)
        hasher.combine(bubble.isContextResetMarker)
        hasher.combine(bubble.createdAtMs)
        hasher.combine(bubble.processSteps.count)
        for step in bubble.processSteps {
            hasher.combine(step.title)
            hasher.combine(step.command)
            hasher.combine(step.durationLabel)
            hasher.combine(step.outputLog)
            hasher.combine(step.isWarning)
        }
        if let app = bubble.approvalCard {
            hasher.combine(app.id)
            hasher.combine(app.decision.rawValue)
        }
        if let q = bubble.questionCard {
            hasher.combine(q.id)
            hasher.combine(q.selectedOption)
        }
        if let diff = bubble.runDiffCard {
            hasher.combine(diff.summary)
            hasher.combine(diff.files.count)
        }
        if let tk = bubble.takeoverCard {
            hasher.combine(tk.id)
            hasher.combine(tk.isResolved)
        }
        hasher.combine(bubble.attachments.count)
        for att in bubble.attachments {
            hasher.combine(att.id)
            hasher.combine(att.kind.rawValue)
            hasher.combine(att.name)
            hasher.combine(att.uriString)
            hasher.combine(att.remotePath)
            hasher.combine(att.mimeType)
            hasher.combine(att.sizeBytes)
        }
        if let rq = bubble.replyQuote {
            hasher.combine(rq.bubbleId)
            hasher.combine(rq.excerpt)
        }
        if let fw = bubble.forwardRecord {
            hasher.combine(fw.title)
            hasher.combine(fw.lines.count)
        }
    }

    private func estimateBotBubbleHeight(_ bubble: BotChatBubble, showTimeDivider: Bool) -> CGFloat {
        if bubble.isContextResetMarker { return showTimeDivider ? 70 : 40 }
        let lineCount = max(1, bubble.text.split(separator: "\n", omittingEmptySubsequences: false).count)
        let proseLines = max(lineCount, (bubble.text.count / 64) + 1)
        let dividerH: CGFloat = showTimeDivider ? 28 : 0
        let cardH: CGFloat = (bubble.approvalCard != nil || bubble.questionCard != nil || bubble.runDiffCard != nil || bubble.takeoverCard != nil || bubble.forwardRecord != nil) ? 140 : 0
        let attachH: CGFloat = bubble.attachments.isEmpty ? 0 : CGFloat(min(bubble.attachments.count, 3)) * 148
        let procH: CGFloat = bubble.isProcessExpanded ? 160 : (bubble.processSteps.isEmpty ? 0 : 40)
        return min(1800, max(68, 72 + dividerH + cardH + attachH + procH + CGFloat(proseLines) * 22))
    }

    @ViewBuilder
    private func botMessageFeed(conv: BotConversation, messages: [BotChatBubble]) -> some View {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let pendingJump = state.pendingBotJumpBubbleId
        let lastUserBubbleId = messages.last(where: { $0.isFromUser && !$0.isContextResetMarker })?.id
        let items: [MiloVirtualRowItem] = Array(messages.enumerated()).map { index, bubble in
            let prev = index > 0 ? messages[index - 1] : nil
            let showTimeDivider: Bool = {
                if bubble.isContextResetMarker { return false }
                guard let prev else { return true }
                if bubble.createdAtMs > 0 && prev.createdAtMs > 0 {
                    return BotTimeFormat.needsSeparator(prevMs: prev.createdAtMs, currMs: bubble.createdAtMs)
                }
                return false
            }()
            let timeLabel = showTimeDivider
                ? BotTimeFormat.separatorLabel(timestampMs: bubble.createdAtMs, fallback: bubble.timestamp, nowMs: nowMs)
                : ""
            let senderName = store.botBubbleSenderName(conv: conv, bubble: bubble)
            let speaker = bubble.speakerBotId.flatMap { store.botById($0) } ?? store.botById(conv.botId)
            let isJumpHighlighted = activeJumpBubbleId == bubble.id || pendingJump == bubble.id
            let isSelected = selectedBubbleIds.contains(bubble.id)
            let isLatestUserBubble = bubble.isFromUser && bubble.id == lastUserBubbleId

            var hasher = Hasher()
            combineBotBubble(bubble, into: &hasher)
            hasher.combine(showTimeDivider)
            hasher.combine(timeLabel)
            hasher.combine(isLatestUserBubble)
            hasher.combine(conv.id)
            hasher.combine(conv.kind.rawValue)
            hasher.combine(conv.activeSideChatId)
            hasher.combine(senderName)
            hasher.combine(speaker?.id)
            hasher.combine(speaker?.name)
            hasher.combine(speaker?.avatarStyle.rawValue)
            hasher.combine(speaker?.avatarColor)
            hasher.combine(speaker?.runState.rawValue)
            hasher.combine(state.miniPrograms.count)
            hasher.combine(isJumpHighlighted)
            hasher.combine(multiSelectMode)
            hasher.combine(isSelected)
            hasher.combine(state.codeWordWrap)
            hasher.combine(state.chatFontScale.rawValue)
            hasher.combine(palette.isDark)
            hasher.combine(palette.accentHex)
            hasher.combine(palette.userBubbleHex)
            let revKey = hasher.finalize()

            let rowView = BotBubbleRowView(
                bubble: bubble,
                convId: conv.id,
                convKind: conv.kind,
                activeSideChatId: conv.activeSideChatId,
                senderName: senderName,
                speaker: speaker,
                miniPrograms: state.miniPrograms,
                isLatestUserBubble: isLatestUserBubble,
                isJumpHighlighted: isJumpHighlighted,
                multiSelectMode: multiSelectMode,
                isSelected: isSelected,
                codeWordWrap: state.codeWordWrap,
                fontScale: state.chatFontScale,
                isDark: palette.isDark,
                accentHex: palette.accentHex,
                userBubbleHex: palette.userBubbleHex,
                onToggleSelect: {
                    if selectedBubbleIds.contains(bubble.id) { selectedBubbleIds.remove(bubble.id) }
                    else { selectedBubbleIds.insert(bubble.id) }
                },
                onOpenProfile: { botId in
                    store.openBotProfile(botId)
                },
                onCopyText: {
                    copyToClipboard(store.botBubblePlainText(bubble), toast: "已复制到剪贴板")
                },
                onCopyCode: { snippet in
                    copyToClipboard(snippet, toast: "已复制代码")
                },
                onReplyQuote: {
                    replyQuote = BotReplyQuote(
                        bubbleId: bubble.id,
                        senderName: senderName,
                        excerpt: String(store.botBubblePlainText(bubble).prefix(56))
                    )
                    botComposerFocusTrigger += 1
                },
                onJumpToBubble: { targetId in
                    triggerBotJump(to: targetId)
                },
                onForwardSingle: {
                    selectedBubbleIds = [bubble.id]
                    forwardTargets = []
                    forwardNote = ""
                    forwardMerged = false
                    showForwardSheet = true
                },
                onDistillToMemory: {
                    if store.distillSideChatBubbleToMemory(conv.botId, rawText: bubble.text) {
                        store.showToast("已写入该 Bot 的 MEMORY.md")
                    } else {
                        store.showToast("该条记忆已存在")
                    }
                },
                onEnterMultiSelect: {
                    multiSelectMode = true
                    selectedBubbleIds = [bubble.id]
                },
                onDeleteBubble: {
                    _ = store.deleteBotBubbles(conv.id, bubbleIds: [bubble.id])
                    store.showToast("已删除该条消息")
                },
                onResendFailed: {
                    store.resendFailedBotBubble(conv.id, bubbleId: bubble.id)
                },
                onRetryReply: {
                    store.retryBotReply(conv.id, bubbleId: bubble.id)
                },
                onToggleProcess: {
                    store.toggleProcessExpanded(conv.id, bubbleId: bubble.id)
                },
                onToggleReaction: { emoji in
                    let alreadyUserReacted = bubble.reactions.contains { $0.isFromUser && $0.emoji == emoji }
                    store.toggleBotBubbleReaction(conv.id, bubbleId: bubble.id, emoji: emoji)
                    if !alreadyUserReacted && !bubble.isFromUser && ["👍", "❤️", "🔥"].contains(emoji) {
                        fireHeaderAvatarBurst(emoji == "❤️" ? .loveSwoon : .giggleShiver, durationSec: 1.85)
                    }
                },
                onResolveApproval: { approve in
                    store.resolveBotApproval(conv.id, bubbleId: bubble.id, approve: approve)
                },
                onAnswerQuestion: { opt in
                    store.answerBotQuestion(conv.id, bubbleId: bubble.id, option: opt)
                },
                onResolveTakeover: {
                    store.resolveBotTakeover(conv.id, bubbleId: bubble.id)
                },
                onQuoteDiffFollowUp: { diff in
                    let firstFile = diff.files.first?.path ?? "改动"
                    replyQuote = BotReplyQuote(
                        bubbleId: bubble.id,
                        senderName: senderName,
                        excerpt: "\(diff.summary) (\(firstFile))"
                    )
                    botComposerFocusTrigger += 1
                },
                onQuoteDiffFile: { file in
                    replyQuote = BotReplyQuote(
                        bubbleId: bubble.id,
                        senderName: senderName,
                        excerpt: "文件 \(file.path) (+\(file.additions)/-\(file.deletions))"
                    )
                    botComposerFocusTrigger += 1
                },
                onOpenAttachment: { att in
                    lightboxAttachment = att
                },
                onOpenMiniProgram: { mp in
                    store.openMiniProgram(mp)
                },
                onOpenForwardRecord: { fw in
                    viewingForwardRecord = fw
                }
            )
            .equatable()

            return MiloVirtualRowItem(
                id: bubble.id,
                revisionKey: revKey,
                estimatedHeight: estimateBotBubbleHeight(bubble, showTimeDivider: showTimeDivider),
                canRasterizeWhileScrolling: bubble.deliveryStatus != .QUEUED
                    && bubble.deliveryStatus != .REPLYING
                    && !(conv.runState == .RUNNING && index == messages.count - 1)
                    && bubble.attachments.isEmpty
                    && !MiloMarkdownInspector.containsInlineMedia(bubble.text)
                    && bubble.takeoverCard?.previewBase64 == nil
            ) {
                if showTimeDivider {
                    AnyView(
                        VStack(spacing: 14) {
                            Text(timeLabel)
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                                .padding(.top, index == 0 ? 4 : 8)
                            rowView
                        }
                    )
                } else {
                    AnyView(rowView)
                }
            }
        }

        let streamToken: Int = {
            var h = Hasher()
            h.combine(messages.last?.id)
            h.combine(messages.last?.text.utf8.count ?? 0)
            h.combine(messages.last?.thinkingText?.utf8.count ?? 0)
            h.combine(messages.last?.activityLabel)
            h.combine(messages.last?.processSteps.count ?? 0)
            return h.finalize()
        }()

        MiloVirtualizedScrollView(
            scopeKey: botScopeKey(conv),
            items: items,
            maxContentWidth: 820,
            horizontalPadding: 24,
            topPadding: 20,
            bottomPadding: 26,
            rowSpacing: 14,
            newMessageScrollToken: messages.count,
            streamPinToken: streamToken,
            isStreamingPinEnabled: conv.runState == .RUNNING && pendingJump == nil,
            scrollToBottomTrigger: botSendScrollTrigger,
            showsScrollToBottomButton: true,
            jumpRequest: botJumpRequest
        )
        .clipped()
        .onAppear {
            if let jumpId = state.pendingBotJumpBubbleId {
                triggerBotJump(to: jumpId)
                DispatchQueue.main.async {
                    store.clearPendingBotJump()
                }
            }
        }
        .onChange(of: state.pendingBotJumpBubbleId) { _, jumpId in
            guard let jumpId else { return }
            triggerBotJump(to: jumpId)
            store.clearPendingBotJump()
        }
    }

    // MARK: - Multi-Select Bottom Bar

    @ViewBuilder
    private func botMultiSelectBar(conv: BotConversation) -> some View {
        let count = selectedBubbleIds.count
        HStack(spacing: 10) {
            Text("已选 \(count) 条消息")
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            Spacer()

            MiloPillButton(title: "合并转发", icon: .FORWARD) {
                forwardMerged = true
                forwardTargets = []
                forwardNote = ""
                showForwardSheet = true
            }
            .disabled(count == 0)
            .opacity(count == 0 ? 0.45 : 1)

            MiloPillButton(title: "逐条转发", icon: .SHARE) {
                forwardMerged = false
                forwardTargets = []
                forwardNote = ""
                showForwardSheet = true
            }
            .disabled(count == 0)
            .opacity(count == 0 ? 0.45 : 1)

            MiloPillButton(title: "复制", icon: .COPY) {
                let picked = store.activeBotMessages(conv)
                    .filter { selectedBubbleIds.contains($0.id) && !$0.isContextResetMarker }
                    .map { "\(store.botBubbleSenderName(conv: conv, bubble: $0))：\(store.botBubblePlainText($0))" }
                if !picked.isEmpty {
                    copyToClipboard(picked.joined(separator: "\n\n"), toast: "已复制 \(picked.count) 条消息")
                }
            }
            .disabled(count == 0)
            .opacity(count == 0 ? 0.45 : 1)

            Button {
                confirmDeleteMulti = true
            } label: {
                HStack(spacing: 5) {
                    MiloIconView(.TRASH, size: 14)
                    Text("删除")
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                }
                .foregroundStyle(palette.danger)
                .padding(.horizontal, 12)
                .frame(height: 32)
                .background(palette.dangerSoft, in: Capsule())
            }
            .buttonStyle(.miloPlain)
            .disabled(count == 0)

            MiloIconButton(icon: .CLOSE, size: 14, helpText: "退出多选") {
                multiSelectMode = false
                selectedBubbleIds.removeAll()
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(palette.bgSurface)
                .shadow(color: Color.black.opacity(palette.isDark ? 0.28 : 0.06), radius: 12, y: 4)
        )
        .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))
        .frame(maxWidth: 820)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 24)
        .padding(.bottom, 18)
    }

    // MARK: - Codex-Style Two-Tier Composer Dock

    @ViewBuilder
    private func botComposerDock(
        conv: BotConversation,
        primaryBot: BotContact?,
        members: [BotContact],
        host: ConnectedDevice?,
        modelConfig: SessionModelConfig
    ) -> some View {
        let canSend = !draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachments.isEmpty
        let mentionQuery = activeMentionQuery(in: draftText)
        let showMentions = conv.kind == .GROUP && !members.isEmpty && (showMentionTray || mentionQuery != nil)
        let activeMsgs = store.activeBotMessages(conv).filter { !$0.isContextResetMarker }
        let hasActiveReplyingBubble = activeMsgs.contains { !$0.isFromUser && $0.deliveryStatus == .REPLYING }
        let unmentionedUserBubble: BotChatBubble? = {
            guard conv.kind == .GROUP,
                  conv.discussionMode == .MENTION_ONLY,
                  conv.runState == .IDLE,
                  !members.isEmpty,
                  let last = activeMsgs.last,
                  last.isFromUser,
                  last.id != dismissedMentionHintBubbleId else { return nil }
            let txt = last.text
            if txt.contains("@全体") { return nil }
            let lower = txt.lowercased()
            let hit = members.contains { m in
                txt.contains("@\(m.name)") || lower.contains(m.handle.lowercased())
            }
            return hit ? nil : last
        }()

        VStack(spacing: 8) {
            if conv.kind == .GROUP && conv.runState == .RUNNING && !hasActiveReplyingBubble {
                HStack(spacing: 8) {
                    BotTypingDotsView(dotSize: 5, tint: palette.accent)
                    Text(conv.liveStatusText?.isEmpty == false ? conv.liveStatusText! : "队友正在思考…")
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .lineLimit(1)
                    Spacer()
                }
                .padding(.horizontal, 12)
                .frame(height: 32)
                .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 11, style: .continuous).stroke(palette.border, lineWidth: 1))
            }

            if let unmentioned = unmentionedUserBubble {
                HStack(spacing: 8) {
                    Text("指定回应模式 · 点选队友接话：")
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .fixedSize()
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(members) { m in
                                Button {
                                    dismissedMentionHintBubbleId = unmentioned.id
                                    store.sendBotConversationMessage(conv.id, text: "@\(m.name) \(unmentioned.text)")
                                    botSendScrollTrigger += 1
                                } label: {
                                    HStack(spacing: 5) {
                                        BotAvatarView(style: m.avatarStyle, color: m.avatarColor, size: 18)
                                        Text(m.name)
                                            .font(.system(size: MiloTypography.xs, weight: .medium))
                                            .foregroundStyle(palette.textPrimary)
                                    }
                                    .padding(.horizontal, 8)
                                    .frame(height: 26)
                                    .background(palette.bgElevated, in: Capsule())
                                    .overlay(Capsule().stroke(palette.border, lineWidth: 1))
                                }
                                .buttonStyle(.miloPlain)
                            }
                            Button {
                                dismissedMentionHintBubbleId = unmentioned.id
                                store.sendBotConversationMessage(conv.id, text: "@全体 \(unmentioned.text)")
                                botSendScrollTrigger += 1
                            } label: {
                                Text("@全体")
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    .foregroundStyle(palette.accent)
                                    .padding(.horizontal, 9)
                                    .frame(height: 26)
                                    .background(palette.accentSoft, in: Capsule())
                            }
                            .buttonStyle(.miloPlain)
                        }
                    }
                    MiloIconButton(icon: .CLOSE, size: 13, helpText: "关闭提示") {
                        dismissedMentionHintBubbleId = unmentioned.id
                    }
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 11, style: .continuous).stroke(palette.border, lineWidth: 1))
            }

            if !conv.queuedPrompts.isEmpty {
                HStack(spacing: 8) {
                    MiloIconView(.CLOCK, size: 13)
                        .foregroundStyle(palette.accent)
                    Text("待执行指令队列 · \(conv.queuedPrompts.count) 条")
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textPrimary)
                    Spacer()
                    Button("立即派发下一条") {
                        store.dispatchNextQueuedPrompt(conv.id)
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.accent)
                    Button("管理") {
                        showQueueSheet = true
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textSecondary)
                }
                .padding(.horizontal, 12)
                .frame(height: 32)
                .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 11, style: .continuous).stroke(palette.border, lineWidth: 1))
            }

            if showMentions {
                mentionCandidateStrip(conv: conv, members: members, draft: draftText, query: mentionQuery)
            }

            VStack(spacing: 0) {
                // Upper Context Bar
                HStack(spacing: 8) {
                    if let host {
                        HStack(spacing: 5) {
                            HostOsIconView(os: host.osKind, size: 13)
                                .foregroundStyle(palette.textSecondary)
                            Text(host.name)
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.textSecondary)
                        }
                    }

                    Text("·")
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)

                    if conv.kind == .GROUP {
                        HStack(spacing: 4) {
                            MiloIconView(.SPARKLE, size: 13)
                                .foregroundStyle(palette.accent)
                            Text(SeedData.groupDiscussionMeta(conv.discussionMode).label)
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.textSecondary)
                        }
                    } else if let wp = primaryBot?.workspacePath, !wp.isEmpty {
                        HStack(spacing: 5) {
                            MiloIconView(.FOLDER, size: 13)
                                .foregroundStyle(palette.textMuted)
                            Text(wp)
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(palette.textMuted)
                                .lineLimit(1)
                                .truncationMode(.head)
                        }
                    }

                    Spacer(minLength: 8)

                    Button {
                        newTopicTitle = ""
                        newTopicSoul = ""
                        showNewTopicSheet = true
                    } label: {
                        HStack(spacing: 4) {
                            MiloIconView(.PLUS, size: 13)
                            Text(conv.kind == .GROUP ? "新话题" : "开启旁聊")
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                        }
                        .foregroundStyle(palette.textSecondary)
                        .padding(.horizontal, 8)
                        .frame(height: 22)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.miloPlain)
                }
                .padding(.horizontal, 14)
                .frame(height: 34)

                // Lower Composer Surface
                VStack(alignment: .leading, spacing: 10) {
                    if let rq = replyQuote {
                        HStack(spacing: 8) {
                            Rectangle()
                                .fill(palette.accent)
                                .frame(width: 2.5, height: 18)
                                .clipShape(Capsule())
                            Text("回复 \(rq.senderName)：\(rq.excerpt)")
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textSecondary)
                                .lineLimit(1)
                            Spacer()
                            Button { replyQuote = nil } label: {
                                MiloIconView(.CLOSE, size: MiloTypography.xs)
                                    .foregroundStyle(palette.textMuted)
                                    .frame(width: 22, height: 22)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.miloPlain)
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                    }

                    let scopeKey = botScopeKey(conv)
                    let liveBotAttachments = store.currentBotScopeAttachments(scopeKey: scopeKey)
                    if !liveBotAttachments.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(liveBotAttachments) { att in
                                    MiloStagedAttachmentPillView(
                                        attachment: att,
                                        canRemove: true,
                                        onPreview: { lightboxAttachment = att },
                                        onRetry: {
                                            store.retryStagedAttachmentUpload(
                                                attachmentId: att.id,
                                                sessionId: nil,
                                                viewingProjId: nil,
                                                botScopeKey: scopeKey
                                            )
                                        },
                                        onRemove: {
                                            let next = store.currentBotScopeAttachments(scopeKey: scopeKey).filter { $0.id != att.id }
                                            attachments = next
                                            store.setBotScopeAttachments(next, scopeKey: scopeKey)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    BotIsolatedComposerField(
                        placeholder: conv.kind == .GROUP
                            ? "向群组发消息，输入 @ 点名成员，或输入 /reset 重置上下文…"
                            : (conv.activeSideChatId != nil
                                ? "在旁聊中提问（独立临时上下文，不计入主聊记忆）…"
                                : "向 \(store.conversationDisplayName(conv)) 发消息，输入 /reset 重置引擎上下文…"),
                        text: $draftText,
                        fontSize: MiloTypography.chat(state.chatFontScale),
                        focusTrigger: botComposerFocusTrigger,
                        onFocusChanged: { isFocused in
                            isBotComposerFocusedState = isFocused
                            refreshBotPasteCoordinator(scopeKey: scopeKey)
                        },
                        onSubmit: {
                            let shouldSteer = conv.runState == .RUNNING
                                && conv.kind != .GROUP
                                && state.midTurnSendMode == .STEER
                            sendBotMsg(conv: conv, asSteer: shouldSteer)
                        }
                    )
                    .onAppear {
                        refreshBotPasteCoordinator(scopeKey: scopeKey)
                    }
                    .onChange(of: draftText) { _, newValue in
                        if syncedScopeKey == scopeKey {
                            scheduleDraftSync(conv.id, text: newValue)
                        }
                    }
                    .onChange(of: scopeKey) { _, nextScope in
                        refreshBotPasteCoordinator(scopeKey: nextScope)
                    }
                    .onChange(of: controlActiveState) { _, _ in
                        refreshBotPasteCoordinator(scopeKey: scopeKey)
                    }
                    .onDisappear {
                        botPasteCoordinator.stop()
                    }

                    HStack(spacing: 6) {
                        // Circular + Menu
                        Button {
                            showPlusPopover.toggle()
                        } label: {
                            MiloIconView(.PLUS, size: 15)
                                .foregroundStyle(palette.textSecondary)
                                .frame(width: 30, height: 30)
                                .background(palette.bgElevated, in: Circle())
                        }
                        .buttonStyle(.miloPlain)
                        .help("添加附件或快捷指令")
                        .popover(isPresented: $showPlusPopover, arrowEdge: .top) {
                            VStack(spacing: 2) {
                                MiloPopoverMenuRow(title: "添加图片或文件…", leading: {
                                    MiloIconView(.IMAGE, size: 15).foregroundStyle(palette.textSecondary)
                                }) {
                                    let targetScope = botScopeKey(conv)
                                    showPlusPopover = false
                                    DispatchQueue.main.async {
                                        let picked = pickAttachmentsViaOpenPanel()
                                        guard !picked.isEmpty else { return }
                                        let next = store.currentBotScopeAttachments(scopeKey: targetScope) + picked
                                        store.setBotScopeAttachments(next, scopeKey: targetScope)
                                        if syncedScopeKey == targetScope {
                                            attachments = next
                                        }
                                    }
                                }

                                MiloPopoverMenuRow(
                                    title: conv.kind == .GROUP ? "新建群话题…" : "开启独立旁聊…",
                                    leading: {
                                        MiloIconView(.PLUS, size: 15).foregroundStyle(palette.textSecondary)
                                    }
                                ) {
                                    showPlusPopover = false
                                    newTopicTitle = ""
                                    newTopicSoul = ""
                                    showNewTopicSheet = true
                                }

                                if conv.kind == .GROUP {
                                    MiloPopoverMenuRow(title: "@ 点名群成员", leading: {
                                        MiloIconView(.USERS, size: 15).foregroundStyle(palette.textSecondary)
                                    }) {
                                        showPlusPopover = false
                                        showMentionTray.toggle()
                                        botComposerFocusTrigger += 1
                                    }
                                }

                                if state.miniProgramScheme != .SCHEME_2_PANEL_FIXED, let firstMp = state.miniPrograms.first {
                                    MiloPopoverMenuRow(title: "小程序：\(firstMp.name)…", leading: {
                                        MiloIconView(.MINI_PROGRAM, size: 15).foregroundStyle(palette.accent)
                                    }) {
                                        showPlusPopover = false
                                        showMiniProgramPopover = true
                                    }
                                }

                                Rectangle().fill(palette.border).frame(height: 1).padding(.vertical, 3)

                                MiloPopoverMenuRow(
                                    title: "重置引擎上下文",
                                    subtitle: "/reset",
                                    leading: {
                                        MiloIconView(.REFRESH, size: 15).foregroundStyle(palette.textSecondary)
                                    }
                                ) {
                                    showPlusPopover = false
                                    store.resetBotConversationContext(conv.id)
                                    store.showToast("已重置引擎上下文")
                                }
                            }
                            .padding(6)
                            .frame(width: 232)
                            .miloPopoverChrome()
                        }

                        if conv.kind == .GROUP && !members.isEmpty {
                            Button {
                                showMentionTray.toggle()
                                botComposerFocusTrigger += 1
                            } label: {
                                Text("@ 成员")
                                    .font(.system(size: MiloTypography.xs, weight: showMentionTray ? .semibold : .medium))
                                    .foregroundStyle(showMentionTray ? palette.accent : palette.textSecondary)
                                    .padding(.horizontal, 10)
                                    .frame(height: 28)
                                    .background(showMentionTray ? palette.accentSoft : palette.bgElevated, in: Capsule())
                            }
                            .buttonStyle(.miloPlain)
                        }

                        Spacer(minLength: 8)

                        MiloModelTriggerPill(config: modelConfig, showPermission: true) {
                            showModelPopover.toggle()
                        }
                        .popover(isPresented: $showModelPopover, arrowEdge: .top) {
                            ModelSelectorPopoverView(config: modelConfig, store: store) { prov, mod, eff, perm, fast in
                                store.setBotConversationModelConfig(
                                    conversationId: conv.id,
                                    providerName: prov,
                                    modelName: mod,
                                    effort: eff,
                                    permission: perm,
                                    fastMode: fast
                                )
                            } onClose: {
                                showModelPopover = false
                            }
                            .miloPopoverChrome()
                        }

                        MiloIconButton(icon: .MIC, size: 15, helpText: "语音输入（系统听写）") {
                            botComposerFocusTrigger += 1
                            startSystemDictation(store: store)
                        }

                        if conv.runState == .RUNNING || conv.runState == .APPROVAL_PAUSED {
                            if conv.kind != .GROUP && canSend {
                                Button("引导") {
                                    sendBotMsg(conv: conv, asSteer: true)
                                }
                                .buttonStyle(.miloPlain)
                                .font(.system(size: MiloTypography.sm, weight: .semibold))
                                .foregroundStyle(palette.accent)
                                .padding(.horizontal, 11)
                                .frame(height: 30)
                                .background(palette.accentSoft, in: Capsule())

                                Button("排队") {
                                    sendBotMsg(conv: conv, asSteer: false)
                                }
                                .buttonStyle(.miloPlain)
                                .font(.system(size: MiloTypography.sm, weight: .semibold))
                                .foregroundStyle(palette.onAccent)
                                .padding(.horizontal, 12)
                                .frame(height: 32)
                                .background(palette.accent, in: Capsule())
                            } else if conv.kind == .GROUP && canSend {
                                Button {
                                    sendBotMsg(conv: conv, asSteer: false)
                                } label: {
                                    MiloIconView(.SEND_UP, size: 15)
                                        .foregroundStyle(palette.onAccent)
                                        .frame(width: 32, height: 32)
                                        .background(palette.accent, in: Circle())
                                }
                                .buttonStyle(.miloPlain)
                            }

                            Button {
                                store.stopBotConversationRun(conv.id)
                                store.showToast("已停止当前运行")
                            } label: {
                                MiloIconView(.STOP, size: 13)
                                    .foregroundStyle(.white)
                                    .frame(width: 32, height: 32)
                                    .background(palette.danger, in: Circle())
                            }
                            .buttonStyle(.miloPlain)
                            .help("停止当前生成")
                        } else {
                            Button {
                                sendBotMsg(conv: conv, asSteer: false)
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
                .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))
            }
            .background(
                RoundedRectangle(cornerRadius: 19, style: .continuous)
                    .fill(palette.isDark ? Color.white.opacity(0.035) : Color(hex: "#F5F6F9"))
                    .shadow(color: Color.black.opacity(palette.isDark ? 0.26 : 0.05), radius: 10, y: 4)
            )
            .overlay(RoundedRectangle(cornerRadius: 19, style: .continuous).stroke(palette.border, lineWidth: 1))
            .compositingGroup()
        }
        .frame(maxWidth: 820)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 28)
        .padding(.top, 6)
        .padding(.bottom, 18)
        .onChange(of: store.pendingComposerInject?.seq) { _, _ in
            if let inj = store.pendingComposerInject, inj.target == .BOT {
                let merged = draftText.isEmpty ? inj.text : "\(draftText)\n\n\(inj.text)"
                draftSyncTask?.cancel()
                draftSyncTask = nil
                draftText = merged
                store.updateBotConversationDraft(conv.id, draft: merged)
                store.clearComposerInject(inj.seq)
                botComposerFocusTrigger += 1
            }
        }
    }

    @ViewBuilder
    private func mentionCandidateStrip(conv: BotConversation, members: [BotContact], draft: String, query: String?) -> some View {
        let cleanQ = (query ?? "").lowercased()
        let matchedMembers = cleanQ.isEmpty ? members : members.filter {
            $0.name.lowercased().contains(cleanQ)
                || $0.handle.lowercased().contains(cleanQ)
                || $0.roleTag.lowercased().contains(cleanQ)
        }
        let showAllOption = cleanQ.isEmpty || "全体成员".contains(cleanQ) || "all".contains(cleanQ)

        if showAllOption || !matchedMembers.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    if showAllOption {
                        Button {
                            insertMentionToken("@全体成员", into: draft, convId: conv.id)
                        } label: {
                            HStack(spacing: 5) {
                                MiloIconView(.USERS, size: 13)
                                    .foregroundStyle(palette.accent)
                                Text("@全体成员")
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                            }
                            .padding(.horizontal, 10)
                            .frame(height: 28)
                            .background(palette.bgSurface, in: Capsule())
                            .overlay(Capsule().stroke(palette.borderStrong, lineWidth: 1))
                        }
                        .buttonStyle(.miloPlain)
                    }

                    ForEach(matchedMembers) { m in
                        Button {
                            insertMentionToken("@\(m.name)", into: draft, convId: conv.id)
                        } label: {
                            HStack(spacing: 6) {
                                BotAvatarView(style: m.avatarStyle, color: m.avatarColor, size: 18)
                                Text(m.name)
                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                                Text(m.roleTag)
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                            }
                            .padding(.horizontal, 9)
                            .frame(height: 28)
                            .background(palette.bgSurface, in: Capsule())
                            .overlay(Capsule().stroke(palette.border, lineWidth: 1))
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
                .padding(.horizontal, 2)
            }
        }
    }

    private func trailingMentionAtIndex(in draft: String) -> String.Index? {
        guard let atIdx = draft.lastIndex(of: "@") else { return nil }
        if atIdx > draft.startIndex {
            let prevChar = draft[draft.index(before: atIdx)]
            if prevChar.isASCII && (prevChar.isLetter || prevChar.isNumber || prevChar == "." || prevChar == "_" || prevChar == "-") {
                return nil
            }
        }
        let suffix = draft[draft.index(after: atIdx)...]
        if suffix.contains(where: { $0.isWhitespace || $0.isNewline }) {
            return nil
        }
        return atIdx
    }

    private func activeMentionQuery(in draft: String) -> String? {
        guard let atIdx = trailingMentionAtIndex(in: draft) else { return nil }
        return String(draft[draft.index(after: atIdx)...])
    }

    private func insertMentionToken(_ token: String, into draft: String, convId: String) {
        let nextText: String
        if let atIdx = trailingMentionAtIndex(in: draft) {
            nextText = String(draft[..<atIdx]) + "\(token) "
        } else {
            nextText = draft.isEmpty ? "\(token) " : (draft.hasSuffix(" ") ? "\(draft)\(token) " : "\(draft) \(token) ")
        }
        draftSyncTask?.cancel()
        draftSyncTask = nil
        draftText = nextText
        store.updateBotConversationDraft(convId, draft: nextText)
        showMentionTray = false
        botComposerFocusTrigger += 1
    }

    // MARK: - Sheets

    @ViewBuilder
    private func botNewTopicSheet(conv: BotConversation) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(conv.kind == .GROUP ? "新建群内话题" : "开启独立旁聊")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14) { showNewTopicSheet = false }
            }

            TextField(conv.kind == .GROUP ? "话题标题…" : "旁聊标题…", text: $newTopicTitle)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))

            if conv.kind != .GROUP {
                TextField("旁聊临时人设提示词（可选，不污染主聊记忆）…", text: $newTopicSoul, axis: .vertical)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .lineLimit(2...4)
                    .padding(10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
            }

            HStack {
                Spacer()
                Button("取消") { showNewTopicSheet = false }
                    .buttonStyle(.miloPlain)
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                Button("创建并切换") {
                    let trimmedTitle = newTopicTitle.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !trimmedTitle.isEmpty else { return }
                    if conv.kind == .GROUP {
                        store.createGroupTopic(conv.id, title: trimmedTitle)
                    } else {
                        store.createBotSideChat(conv.id, title: trimmedTitle, soulPrompt: newTopicSoul)
                    }
                    showNewTopicSheet = false
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 16)
                .frame(height: 36)
                .background(
                    palette.textPrimary.opacity(newTopicTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.35 : 1),
                    in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                )
                .disabled(newTopicTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding(20)
        .frame(width: 440)
        .foregroundStyle(palette.textPrimary)
    }

    @ViewBuilder
    private func renameBucketSheet(conv: BotConversation, bucket: (id: String, title: String, isGroup: Bool)) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(bucket.isGroup ? "重命名群话题" : "重命名旁聊")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14) { renamingBucket = nil }
            }
            TextField("输入名称…", text: $renameBucketDraft)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
            HStack {
                Spacer()
                Button("取消") { renamingBucket = nil }
                    .buttonStyle(.miloPlain)
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 14)
                    .frame(height: 34)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                Button("保存") {
                    let trimmed = renameBucketDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !trimmed.isEmpty else { return }
                    if bucket.isGroup {
                        _ = store.renameGroupTopic(conv.id, topicId: bucket.id, newTitle: trimmed)
                    } else {
                        _ = store.renameBotSideChat(conv.id, sideChatId: bucket.id, newTitle: trimmed)
                    }
                    renamingBucket = nil
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 16)
                .frame(height: 34)
                .background(
                    palette.textPrimary.opacity(renameBucketDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.35 : 1),
                    in: RoundedRectangle(cornerRadius: 9, style: .continuous)
                )
                .disabled(renameBucketDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
        .padding(20)
        .frame(width: 380)
        .foregroundStyle(palette.textPrimary)
    }

    @ViewBuilder
    private func queueManagementSheet(conv: BotConversation) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("待执行指令队列 (\(conv.queuedPrompts.count))")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloPillButton(title: "立即派发下一条") {
                    store.dispatchNextQueuedPrompt(conv.id)
                }
                MiloIconButton(icon: .CLOSE, size: 14) { showQueueSheet = false }
            }

            ScrollView {
                VStack(spacing: 8) {
                    ForEach(conv.queuedPrompts) { qp in
                        MiloSurfaceCard(padding: 12, radius: 12) {
                            VStack(alignment: .leading, spacing: 8) {
                                if editingQueuedId == qp.id {
                                    TextField("编辑指令…", text: $editingQueuedText)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.base))
                                        .padding(8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8))
                                    HStack {
                                        Button("保存") {
                                            store.editQueuedPrompt(conv.id, promptId: qp.id, newText: editingQueuedText)
                                            editingQueuedId = nil
                                        }
                                        .buttonStyle(.miloPlain)
                                        .foregroundStyle(palette.accent)
                                        Button("取消") { editingQueuedId = nil }
                                            .buttonStyle(.miloPlain)
                                            .foregroundStyle(palette.textSecondary)
                                    }
                                } else {
                                    Text(qp.text)
                                        .font(.system(size: MiloTypography.base, weight: .medium))
                                    HStack {
                                        Text(qp.isLockedDispatched ? "已锁发执行中" : "等待顺位派发")
                                            .font(.system(size: MiloTypography.sm))
                                            .foregroundStyle(palette.textSecondary)
                                        Spacer()
                                        if !qp.isLockedDispatched {
                                            MiloIconButton(icon: .CHEVRON_UP, size: 14, helpText: "上移") { store.moveQueuedPrompt(conv.id, promptId: qp.id, delta: -1) }
                                            MiloIconButton(icon: .CHEVRON_DOWN, size: 14, helpText: "下移") { store.moveQueuedPrompt(conv.id, promptId: qp.id, delta: 1) }
                                            MiloIconButton(icon: .EDIT, size: 13) {
                                                editingQueuedText = qp.text
                                                editingQueuedId = qp.id
                                            }
                                            MiloIconButton(icon: .TRASH, size: 13) { store.cancelQueuedPrompt(conv.id, promptId: qp.id) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        .padding(20)
        .frame(width: 500, height: 420)
        .foregroundStyle(palette.textPrimary)
    }

    @ViewBuilder
    private func forwardBubblesSheet(conv: BotConversation) -> some View {
        let targets = store.sortedBotConversations(filter: .ALL, query: "").filter { $0.id != conv.id }
        let canForward = !forwardTargets.isEmpty && !selectedBubbleIds.isEmpty

        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(forwardMerged ? "合并转发聊天记录" : "逐条转发选中消息")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14) { showForwardSheet = false }
            }

            ScrollView {
                VStack(spacing: 6) {
                    ForEach(targets) { target in
                        let checked = forwardTargets.contains(target.id)
                        let bot = store.botById(target.botId)
                        let members = target.memberBotIds.compactMap { store.botById($0) }
                        Button {
                            if checked { forwardTargets.remove(target.id) }
                            else { forwardTargets.insert(target.id) }
                        } label: {
                            HStack(spacing: 10) {
                                MiloCheckCircle(checked: checked)
                                if target.kind == .GROUP {
                                    GroupMosaicAvatarView(members: members, size: 26)
                                } else if let bot {
                                    BotAvatarView(style: bot.avatarStyle, color: bot.avatarColor, size: 26)
                                }
                                Text(store.conversationDisplayName(target))
                                    .font(.system(size: MiloTypography.base))
                                    .foregroundStyle(palette.textPrimary)
                                Spacer()
                            }
                            .padding(.horizontal, 10)
                            .frame(height: 42)
                            .background(checked ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
            }

            TextField("附言（可选）…", text: $forwardNote)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))

            HStack {
                Spacer()
                Button("取消") { showForwardSheet = false }
                    .buttonStyle(.miloPlain)
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                Button("确认转发") {
                    let count = store.forwardBotBubbles(
                        sourceConversationId: conv.id,
                        bubbleIds: Array(selectedBubbleIds),
                        targetConversationIds: Array(forwardTargets),
                        merged: forwardMerged,
                        leaveMessage: forwardNote
                    )
                    if count > 0 { store.showToast("已转发到 \(count) 个会话") }
                    showForwardSheet = false
                    multiSelectMode = false
                    selectedBubbleIds.removeAll()
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 16)
                .frame(height: 36)
                .background(palette.textPrimary.opacity(canForward ? 1 : 0.35), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .disabled(!canForward)
            }
        }
        .padding(20)
        .frame(width: 460, height: 490)
        .foregroundStyle(palette.textPrimary)
    }

    @ViewBuilder
    private func forwardRecordDetailSheet(record: BotForwardRecord) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                MiloIconView(.FORWARD, size: 16)
                    .foregroundStyle(palette.accent)
                Text(record.title)
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14) { viewingForwardRecord = nil }
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(Array(record.lines.enumerated()), id: \.offset) { _, line in
                        Text(line)
                            .font(.system(size: MiloTypography.base))
                            .foregroundStyle(palette.textPrimary)
                            .padding(10)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    }
                }
            }
        }
        .padding(20)
        .frame(width: 500, height: 420)
        .foregroundStyle(palette.textPrimary)
    }

    private func refreshBotPasteCoordinator(scopeKey: String) {
        let shouldMonitor = isBotComposerFocusedState && controlActiveState == .key
        botPasteCoordinator.update(active: shouldMonitor) { pasted in
            guard !pasted.isEmpty else { return }
            let next = store.currentBotScopeAttachments(scopeKey: scopeKey) + pasted
            store.setBotScopeAttachments(next, scopeKey: scopeKey)
            if syncedScopeKey == scopeKey {
                attachments = next
            }
            store.showToast("已从剪贴板添加 \(pasted.count) 个附件")
        }
    }

    private func sendBotMsg(conv: BotConversation, asSteer: Bool) {
        let trimmed = draftText.trimmingCharacters(in: .whitespacesAndNewlines)
        let scopeKey = botScopeKey(conv)
        let outgoingAttachments = store.currentBotScopeAttachments(scopeKey: scopeKey)
        guard !trimmed.isEmpty || !outgoingAttachments.isEmpty else { return }
        if store.hasFailedAttachments(outgoingAttachments) {
            store.showToast("有附件上传失败，请点击重试或移除后再发送")
            return
        }
        if store.hasUploadingAttachments(outgoingAttachments) {
            store.showToast("附件正在上传中，请等待上传完成后再发送")
            return
        }
        draftSyncTask?.cancel()
        draftSyncTask = nil
        let payload = draftText
        draftText = ""
        store.updateBotConversationDraft(
            conv.id,
            draft: "",
            explicitTopicId: conv.activeTopicId,
            explicitSideChatId: conv.activeSideChatId,
            useExplicitScope: true
        )
        store.setBotScopeAttachments([], scopeKey: scopeKey)
        botSendScrollTrigger += 1
        store.sendBotConversationMessage(conv.id, text: payload, asSteer: asSteer, attachments: outgoingAttachments, replyQuote: replyQuote)
        attachments = []
        replyQuote = nil
        showMentionTray = false
    }

    private func triggerJumpHighlight(_ bubbleId: String) {
        jumpHighlightTask?.cancel()
        activeJumpBubbleId = bubbleId
        jumpHighlightTask = Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(2400))
            guard !Task.isCancelled else { return }
            if activeJumpBubbleId == bubbleId {
                activeJumpBubbleId = nil
            }
        }
    }

    private func copyToClipboard(_ text: String, toast: String) {
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(text, forType: .string)
        store.showToast(toast)
    }
}

// MARK: - Isolated Bot Bubble Row (Hover-isolated Equatable display + ghost bar)

private struct BotBubbleHoverShell<Content: View, Actions: View>: View {
    @ViewBuilder let content: (_ selectionArmed: Bool) -> Content
    @ViewBuilder let actions: (_ isHovered: Bool) -> Actions

    @State private var isHovered = false
    @State private var selectionArmed = false

    init(
        @ViewBuilder content: @escaping (_ selectionArmed: Bool) -> Content,
        @ViewBuilder actions: @escaping (_ isHovered: Bool) -> Actions
    ) {
        self.content = content
        self.actions = actions
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            content(selectionArmed)
            actions(isHovered)
        }
        .contentShape(Rectangle())
        .onHover { hovering in
            if hovering && MiloScrollActivityTracker.shared.isScrolling { return }
            if hovering && !selectionArmed { selectionArmed = true }
            if isHovered != hovering { isHovered = hovering }
        }
    }
}

private struct BotBubbleRowView: View, Equatable {
    @Environment(\.miloPalette) private var palette
    let bubble: BotChatBubble
    let convId: String
    let convKind: BotConvKind
    let activeSideChatId: String?
    let senderName: String
    let speaker: BotContact?
    let miniPrograms: [MiniProgramItem]
    let isLatestUserBubble: Bool
    let isJumpHighlighted: Bool
    let multiSelectMode: Bool
    let isSelected: Bool
    let codeWordWrap: Bool
    let fontScale: ChatFontScale
    let isDark: Bool
    let accentHex: String
    let userBubbleHex: String

    let onToggleSelect: () -> Void
    let onOpenProfile: (String) -> Void
    let onCopyText: () -> Void
    let onCopyCode: (String) -> Void
    let onReplyQuote: () -> Void
    let onJumpToBubble: (String) -> Void
    let onForwardSingle: () -> Void
    let onDistillToMemory: () -> Void
    let onEnterMultiSelect: () -> Void
    let onDeleteBubble: () -> Void
    let onResendFailed: () -> Void
    let onRetryReply: () -> Void
    let onToggleProcess: () -> Void
    let onToggleReaction: (String) -> Void
    let onResolveApproval: (Bool) -> Void
    let onAnswerQuestion: (String) -> Void
    let onResolveTakeover: () -> Void
    let onQuoteDiffFollowUp: (BotRunDiffCard) -> Void
    let onQuoteDiffFile: (BotDiffFile) -> Void
    let onOpenAttachment: (ComposerAttachment) -> Void
    let onOpenMiniProgram: (MiniProgramItem) -> Void
    let onOpenForwardRecord: (BotForwardRecord) -> Void

    nonisolated static func == (lhs: BotBubbleRowView, rhs: BotBubbleRowView) -> Bool {
        lhs.bubble == rhs.bubble
            && lhs.convId == rhs.convId
            && lhs.convKind == rhs.convKind
            && lhs.activeSideChatId == rhs.activeSideChatId
            && lhs.senderName == rhs.senderName
            && lhs.speaker == rhs.speaker
            && lhs.miniPrograms == rhs.miniPrograms
            && lhs.isLatestUserBubble == rhs.isLatestUserBubble
            && lhs.isJumpHighlighted == rhs.isJumpHighlighted
            && lhs.multiSelectMode == rhs.multiSelectMode
            && lhs.isSelected == rhs.isSelected
            && lhs.codeWordWrap == rhs.codeWordWrap
            && lhs.fontScale == rhs.fontScale
            && lhs.isDark == rhs.isDark
            && lhs.accentHex == rhs.accentHex
            && lhs.userBubbleHex == rhs.userBubbleHex
    }

    var body: some View {
        if bubble.isContextResetMarker {
            HStack(spacing: 10) {
                Rectangle().fill(palette.border).frame(height: 1)
                Text(bubble.text)
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
                    .fixedSize()
                Rectangle().fill(palette.border).frame(height: 1)
            }
            .padding(.vertical, 6)
        } else {
            HStack(alignment: .top, spacing: 12) {
                if multiSelectMode {
                    Button(action: onToggleSelect) {
                        MiloCheckCircle(checked: isSelected, size: 20)
                    }
                    .buttonStyle(.miloPlain)
                    .padding(.top, 8)
                }

                BotBubbleHoverShell { selectionArmed in
                    BotBubbleDisplayView(
                        bubble: bubble,
                        senderName: senderName,
                        speaker: speaker,
                        miniPrograms: miniPrograms,
                        isLatestUserBubble: isLatestUserBubble,
                        isJumpHighlighted: isJumpHighlighted,
                        codeWordWrap: codeWordWrap,
                        fontScale: fontScale,
                        isDark: isDark,
                        accentHex: accentHex,
                        userBubbleHex: userBubbleHex,
                        selectionEnabled: selectionArmed,
                        onOpenProfile: onOpenProfile,
                        onCopyCode: onCopyCode,
                        onJumpToBubble: onJumpToBubble,
                        onResendFailed: onResendFailed,
                        onRetryReply: onRetryReply,
                        onToggleProcess: onToggleProcess,
                        onToggleReaction: onToggleReaction,
                        onResolveApproval: onResolveApproval,
                        onAnswerQuestion: onAnswerQuestion,
                        onResolveTakeover: onResolveTakeover,
                        onQuoteDiffFollowUp: onQuoteDiffFollowUp,
                        onQuoteDiffFile: onQuoteDiffFile,
                        onOpenAttachment: onOpenAttachment,
                        onOpenMiniProgram: onOpenMiniProgram,
                        onOpenForwardRecord: onOpenForwardRecord
                    )
                    .equatable()
                } actions: { isHovered in
                    if bubble.isFromUser {
                        HStack {
                            Spacer(minLength: 80)
                            ghostActionBar(isBot: false, isHovered: isHovered)
                        }
                    } else {
                        HStack(spacing: 6) {
                            if bubble.deliveryStatus == .INTERRUPTED || bubble.deliveryStatus == .FAILED {
                                Button(action: onRetryReply) {
                                    HStack(spacing: 5) {
                                        MiloIconView(.REFRESH, size: 13)
                                        Text("重新生成")
                                            .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    }
                                    .foregroundStyle(palette.warning)
                                    .padding(.horizontal, 10)
                                    .frame(height: 26)
                                    .background(palette.warningSoft, in: Capsule())
                                }
                                .buttonStyle(.miloPlain)
                            }

                            ghostActionBar(isBot: true, isHovered: isHovered)
                        }
                        .padding(.leading, speaker != nil ? 44 : 0)
                    }
                }
            }
            .contextMenu {
                Menu("表情表态") {
                    ForEach(["👍", "❤️", "🔥", "🤔", "👀"], id: \.self) { emoji in
                        Button(emoji) { onToggleReaction(emoji) }
                    }
                }
                Divider()
                Button("复制文本", action: onCopyText)
                Button("引用回复", action: onReplyQuote)
                Button("转发消息", action: onForwardSingle)
                if !bubble.isFromUser && activeSideChatId != nil && !bubble.text.isEmpty {
                    Button("记入 MEMORY.md", action: onDistillToMemory)
                }
                Button("多选管理", action: onEnterMultiSelect)
                Divider()
                Button("删除消息", role: .destructive, action: onDeleteBubble)
            }
        }
    }

    @ViewBuilder
    private func ghostActionBar(isBot: Bool, isHovered: Bool) -> some View {
        if isHovered && bubble.deliveryStatus != .REPLYING {
            HStack(spacing: 2) {
                HStack(spacing: 1) {
                    ForEach(["👍", "❤️", "🔥", "🤔"], id: \.self) { emoji in
                        Button {
                            onToggleReaction(emoji)
                        } label: {
                            Text(emoji)
                                .font(.system(size: MiloTypography.xs))
                                .frame(width: 24, height: 24)
                                .background(
                                    bubble.reactions.contains(where: { $0.isFromUser && $0.emoji == emoji }) ? palette.accentSoft : Color.clear,
                                    in: RoundedRectangle(cornerRadius: 6, style: .continuous)
                                )
                        }
                        .buttonStyle(.miloPlain)
                        .help("表情回应 \(emoji)")
                    }
                }
                .padding(.trailing, 3)

                Rectangle().fill(palette.border).frame(width: 1, height: 14).padding(.trailing, 2)

                BotGhostActionBtn(icon: .COPY, helpText: "复制文本", action: onCopyText)
                BotGhostActionBtn(icon: .REPLY, helpText: "引用回复", action: onReplyQuote)
                BotGhostActionBtn(icon: .FORWARD, helpText: "转发消息", action: onForwardSingle)
                if isBot && activeSideChatId != nil && !bubble.text.isEmpty {
                    BotGhostActionBtn(icon: .FILE, helpText: "提炼到 MEMORY.md", action: onDistillToMemory)
                }
                BotGhostActionBtn(icon: .MULTI_SELECT, helpText: "多选管理", action: onEnterMultiSelect)
                BotGhostActionBtn(icon: .TRASH, helpText: "删除消息", action: onDeleteBubble)
            }
        } else {
            Color.clear.frame(width: 26, height: 26)
        }
    }
}

private struct BotBubbleDisplayView: View, Equatable {
    @Environment(\.miloPalette) private var palette
    let bubble: BotChatBubble
    let senderName: String
    let speaker: BotContact?
    let miniPrograms: [MiniProgramItem]
    let isLatestUserBubble: Bool
    let isJumpHighlighted: Bool
    let codeWordWrap: Bool
    let fontScale: ChatFontScale
    let isDark: Bool
    let accentHex: String
    let userBubbleHex: String
    let selectionEnabled: Bool

    let onOpenProfile: (String) -> Void
    let onCopyCode: (String) -> Void
    let onJumpToBubble: (String) -> Void
    let onResendFailed: () -> Void
    let onRetryReply: () -> Void
    let onToggleProcess: () -> Void
    let onToggleReaction: (String) -> Void
    let onResolveApproval: (Bool) -> Void
    let onAnswerQuestion: (String) -> Void
    let onResolveTakeover: () -> Void
    let onQuoteDiffFollowUp: (BotRunDiffCard) -> Void
    let onQuoteDiffFile: (BotDiffFile) -> Void
    let onOpenAttachment: (ComposerAttachment) -> Void
    let onOpenMiniProgram: (MiniProgramItem) -> Void
    let onOpenForwardRecord: (BotForwardRecord) -> Void

    nonisolated static func == (lhs: BotBubbleDisplayView, rhs: BotBubbleDisplayView) -> Bool {
        lhs.bubble == rhs.bubble
            && lhs.senderName == rhs.senderName
            && lhs.speaker == rhs.speaker
            && lhs.miniPrograms == rhs.miniPrograms
            && lhs.isLatestUserBubble == rhs.isLatestUserBubble
            && lhs.isJumpHighlighted == rhs.isJumpHighlighted
            && lhs.codeWordWrap == rhs.codeWordWrap
            && lhs.fontScale == rhs.fontScale
            && lhs.isDark == rhs.isDark
            && lhs.accentHex == rhs.accentHex
            && lhs.userBubbleHex == rhs.userBubbleHex
            && lhs.selectionEnabled == rhs.selectionEnabled
    }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            if bubble.isFromUser {
                userBubbleBody
            } else {
                botBubbleBody
            }
        }
    }

    @ViewBuilder
    private var userBubbleBody: some View {
        Spacer(minLength: 80)
        VStack(alignment: .trailing, spacing: 6) {
            if let mpTag = bubble.miniProgramTag {
                let matchedMp = miniPrograms.first { $0.name == mpTag }
                Button {
                    if let matchedMp { onOpenMiniProgram(matchedMp) }
                } label: {
                    HStack(spacing: 4) {
                        if let matchedMp {
                            AppIconView(name: matchedMp.icon, size: 13, color: Color(hex: matchedMp.accentColor))
                        } else {
                            MiloIconView(.MINI_PROGRAM, size: 13)
                                .foregroundStyle(palette.accent)
                        }
                        Text("小程序 · \(mpTag)")
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.accent)
                    }
                    .padding(.horizontal, 8)
                    .frame(height: 21)
                    .background(palette.accentSoft, in: Capsule())
                }
                .buttonStyle(.miloPlain)
            }

            if !bubble.attachments.isEmpty {
                bubbleAttachmentsStrip(alignTrailing: true)
            }

            if let rq = bubble.replyQuote {
                Button {
                    onJumpToBubble(rq.bubbleId)
                } label: {
                    HStack(spacing: 7) {
                        Rectangle()
                            .fill(palette.accent)
                            .frame(width: 2.5, height: 16)
                            .clipShape(Capsule())
                        Text("\(rq.senderName)：\(rq.excerpt)")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.miloPlain)
            }

            if let fw = bubble.forwardRecord {
                forwardRecordCard(fw)
                    .overlay(alignment: .topLeading) {
                        if !bubble.reactions.isEmpty {
                            BotReactionCornerBadgeView(reactions: bubble.reactions, onToggle: onToggleReaction)
                                .offset(x: -6, y: -11)
                        }
                    }
            } else if !bubble.text.isEmpty {
                let needsOutline = MiloColorMath.bubbleNeedsContrastOutline(
                    bubbleHex: palette.userBubbleHex,
                    canvasHex: palette.isDark ? "#0E0E11" : "#FFFFFF"
                )
                MarkdownContentView(
                    text: bubble.text,
                    codeWordWrap: codeWordWrap,
                    fontScale: fontScale,
                    textColorOverride: palette.wechatBubbleOutText,
                    accentOverride: palette.wechatBubbleOutText,
                    accentHex: palette.userBubbleHex,
                    isDark: palette.isDark,
                    selectionEnabled: selectionEnabled
                ) { code in
                    onCopyCode(code)
                }
                .equatable()
                .padding(.horizontal, 16)
                .padding(.vertical, 11)
                .background(palette.wechatBubbleOut, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                        .stroke(
                            isJumpHighlighted ? palette.accent : (needsOutline ? palette.borderStrong : (palette.isDark ? palette.border : Color.clear)),
                            lineWidth: isJumpHighlighted ? 1.5 : 1
                        )
                )
                .overlay(alignment: .topLeading) {
                    if !bubble.reactions.isEmpty {
                        BotReactionCornerBadgeView(reactions: bubble.reactions, onToggle: onToggleReaction)
                            .offset(x: -6, y: -11)
                    }
                }
                .frame(maxWidth: 600, alignment: .trailing)
            } else if !bubble.reactions.isEmpty {
                BotReactionCornerBadgeView(reactions: bubble.reactions, onToggle: onToggleReaction)
            }

            if bubble.deliveryStatus == .QUEUED || bubble.deliveryStatus == .FAILED {
                HStack(spacing: 8) {
                    if bubble.deliveryStatus == .QUEUED {
                        HStack(spacing: 4) {
                            MiloIconView(.CLOCK, size: 13)
                            Text("已记下，处理完这步马上看")
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                        }
                        .foregroundStyle(palette.textSecondary)
                    } else if bubble.deliveryStatus == .FAILED {
                        Button(action: onResendFailed) {
                            HStack(spacing: 4) {
                                MiloIconView(.REFRESH, size: 13)
                                Text("发送失败 · 点击重发")
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                            }
                            .foregroundStyle(palette.danger)
                            .padding(.horizontal, 9)
                            .frame(height: 24)
                            .background(palette.dangerSoft, in: Capsule())
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
            } else if isLatestUserBubble {
                let receiptText: String = switch bubble.deliveryStatus {
                case .SENDING: "发送中…"
                case .SENT: "✓ 已送达"
                case .READ, .REPLIED: "✓✓ 已读"
                default: ""
                }
                if !receiptText.isEmpty {
                    Text(receiptText)
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                }
            }
        }
    }

    @ViewBuilder
    private var botBubbleBody: some View {
        let isReplying = bubble.deliveryStatus == .REPLYING
        let trimmedText = bubble.text.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedThinking = bubble.thinkingText?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let hasTrace = !trimmedThinking.isEmpty || !bubble.processSteps.isEmpty
        let bubbleAvatarMood: BotAvatarMood = BotAvatarMotionEngine.resolveMood(
            isRunning: isReplying,
            isWaiting: false,
            liveStatusText: nil,
            activityLabel: bubble.activityLabel,
            hasThinking: !trimmedThinking.isEmpty,
            hasStreamingText: isReplying && !trimmedText.isEmpty,
            hasProcessSteps: !bubble.processSteps.isEmpty
        )

        if let speaker {
            Button {
                onOpenProfile(speaker.id)
            } label: {
                BotAvatarView(style: speaker.avatarStyle, color: speaker.avatarColor, size: 32, mood: bubbleAvatarMood)
            }
            .buttonStyle(.miloPlain)
            .help("查看 \(speaker.name) 资料")
        }

        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 7) {
                Text(speaker?.name ?? "助手")
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)

                if isReplying {
                    let bubbleEmoji = BotPresenceEmoji.resolve(
                        runState: .RUNNING,
                        liveStatusText: nil,
                        activityLabel: bubble.activityLabel,
                        hasThinking: !trimmedThinking.isEmpty,
                        hasStreamingText: !trimmedText.isEmpty,
                        hasProcessSteps: !bubble.processSteps.isEmpty
                    )
                    if let bubbleEmoji {
                        Text(bubbleEmoji)
                            .font(.system(size: MiloTypography.sm))
                    }
                }

                if let badge = bubble.engineBadge, !badge.isEmpty {
                    Text(badge)
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                }

                if let mpTag = bubble.miniProgramTag {
                    let matchedMp = miniPrograms.first { $0.name == mpTag }
                    Button {
                        if let matchedMp { onOpenMiniProgram(matchedMp) }
                    } label: {
                        HStack(spacing: 4) {
                            if let matchedMp {
                                AppIconView(name: matchedMp.icon, size: 13, color: Color(hex: matchedMp.accentColor))
                            } else {
                                MiloIconView(.MINI_PROGRAM, size: 13)
                                    .foregroundStyle(palette.accent)
                            }
                            Text("小程序 · \(mpTag)")
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.accent)
                        }
                        .padding(.horizontal, 8)
                        .frame(height: 21)
                        .background(palette.accentSoft, in: Capsule())
                    }
                    .buttonStyle(.miloPlain)
                }

                Spacer(minLength: 8)

                Text(bubble.timestamp)
                    .font(.system(size: MiloTypography.xs))
                    .foregroundStyle(palette.textMuted)
            }

            if hasTrace && (!isReplying || !trimmedText.isEmpty || bubble.isProcessExpanded) {
                processTraceBlock
            }

            if let rq = bubble.replyQuote {
                Button {
                    onJumpToBubble(rq.bubbleId)
                } label: {
                    HStack(spacing: 7) {
                        Rectangle()
                            .fill(palette.accent)
                            .frame(width: 2.5, height: 16)
                            .clipShape(Capsule())
                        Text("\(rq.senderName)：\(rq.excerpt)")
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
                .buttonStyle(.miloPlain)
            }

            if !bubble.attachments.isEmpty {
                bubbleAttachmentsStrip(alignTrailing: false)
            }

            if let fw = bubble.forwardRecord {
                forwardRecordCard(fw)
            } else if isReplying && trimmedText.isEmpty {
                BotLivePresenceBubbleView(
                    createdAtMs: bubble.createdAtMs,
                    activityLabel: bubble.activityLabel,
                    thinkingText: trimmedThinking,
                    processStepsCount: bubble.processSteps.count,
                    canExpandTrace: hasTrace || bubble.isProcessExpanded,
                    isExpanded: bubble.isProcessExpanded,
                    onToggleTrace: onToggleProcess
                )
            } else if !bubble.text.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    MarkdownContentView(
                        text: bubble.text,
                        codeWordWrap: codeWordWrap,
                        fontScale: fontScale,
                        accentHex: palette.accentHex,
                        isDark: palette.isDark,
                        selectionEnabled: selectionEnabled
                    ) { code in
                        onCopyCode(code)
                    }
                    .equatable()

                    if isReplying {
                        HStack(spacing: 6) {
                            BotTypingDotsView(dotSize: 5, tint: palette.textMuted)
                            Text("正在输入…")
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                        }
                        .padding(.top, 2)
                    }
                }
                .padding(.horizontal, 15)
                .padding(.vertical, 12)
                .background(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .fill(palette.bgSurface)
                        .shadow(color: Color.black.opacity(palette.isDark ? 0.18 : 0.03), radius: 8, y: 2)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .stroke(isJumpHighlighted ? palette.accent : palette.border, lineWidth: isJumpHighlighted ? 1.5 : 1)
                )
                .overlay(alignment: .topTrailing) {
                    if !bubble.reactions.isEmpty {
                        BotReactionCornerBadgeView(reactions: bubble.reactions, onToggle: onToggleReaction)
                            .offset(x: 6, y: -11)
                    }
                }
                .frame(maxWidth: 640, alignment: .leading)
            } else if !bubble.reactions.isEmpty {
                BotReactionCornerBadgeView(reactions: bubble.reactions, onToggle: onToggleReaction)
            }

            if let app = bubble.approvalCard {
                approvalCardView(app)
            }

            if let qc = bubble.questionCard {
                questionCardView(qc)
            }

            if let tk = bubble.takeoverCard {
                takeoverCardView(tk)
            }

            if let diff = bubble.runDiffCard {
                runDiffCardView(diff)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    // MARK: - Rich Subviews

    @ViewBuilder
    private func bubbleAttachmentsStrip(alignTrailing: Bool) -> some View {
        VStack(alignment: alignTrailing ? .trailing : .leading, spacing: 6) {
            ForEach(bubble.attachments) { att in
                CachedAttachmentImageView(
                    attachment: att,
                    maxWidth: 240,
                    maxHeight: 168,
                    cornerRadius: 12
                ) {
                    onOpenAttachment(att)
                }
            }
        }
    }

    @ViewBuilder
    private var processTraceBlock: some View {
        let trimmedThinking = bubble.thinkingText?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let hasThinking = !trimmedThinking.isEmpty
        let hasSteps = !bubble.processSteps.isEmpty
        let totalLabel = bubble.processSteps.last?.durationLabel ?? ""
        let summaryLabel: String = {
            if hasSteps && hasThinking {
                return "已思考并执行 \(bubble.processSteps.count) 步\(totalLabel.isEmpty ? "" : " · \(totalLabel)")"
            }
            if hasSteps {
                return "已执行 \(bubble.processSteps.count) 步\(totalLabel.isEmpty ? "" : " · \(totalLabel)")"
            }
            return "已思考过程"
        }()

        VStack(alignment: .leading, spacing: 6) {
            Button(action: onToggleProcess) {
                HStack(spacing: 6) {
                    MiloIconView(bubble.isProcessExpanded ? .CHEVRON_DOWN : .CHEVRON_RIGHT, size: 13)
                        .foregroundStyle(palette.textMuted)
                    Text(summaryLabel)
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                }
                .padding(.horizontal, 10)
                .frame(height: 26)
                .background(palette.bgElevated, in: Capsule())
            }
            .buttonStyle(.miloPlain)

            if bubble.isProcessExpanded {
                VStack(alignment: .leading, spacing: 8) {
                    if hasThinking {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("思考过程")
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.textMuted)
                            Text(trimmedThinking)
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.codeText.opacity(0.86))
                                .lineLimit(16)
                        }
                        if hasSteps {
                            Rectangle().fill(Color.white.opacity(0.08)).frame(height: 1)
                        }
                    }
                    ForEach(bubble.processSteps) { st in
                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text(st.title)
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.codeText)
                                Spacer()
                                Text(st.durationLabel)
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                            }
                            let cleanedCmd = MiloProcessTraceHelper.cleanCommandPreview(st.command, maxChars: 140)
                            if !cleanedCmd.isEmpty {
                                Text("$ \(cleanedCmd)")
                                    .font(.system(size: MiloTypography.xs, design: .monospaced))
                                    .foregroundStyle(palette.heroAccent)
                                    .lineLimit(2)
                            }
                            if !st.outputLog.isEmpty {
                                Text(st.outputLog)
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.codeText.opacity(0.78))
                            }
                        }
                        if st.id != bubble.processSteps.last?.id {
                            Rectangle().fill(Color.white.opacity(0.08)).frame(height: 1)
                        }
                    }
                }
                .padding(12)
                .frame(maxWidth: 620, alignment: .leading)
                .background(palette.codeBg, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(palette.border, lineWidth: 1))
            }
        }
    }

    @ViewBuilder
    private func forwardRecordCard(_ fw: BotForwardRecord) -> some View {
        Button {
            onOpenForwardRecord(fw)
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 6) {
                    MiloIconView(.FORWARD, size: 14)
                        .foregroundStyle(palette.accent)
                    Text(fw.title)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                }
                ForEach(Array(fw.lines.prefix(3).enumerated()), id: \.offset) { _, line in
                    Text(line)
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                        .lineLimit(1)
                }
                Text("查看全部 \(fw.lines.count) 条聊天记录 ▸")
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textMuted)
                    .padding(.top, 2)
            }
            .padding(14)
            .frame(maxWidth: 460, alignment: .leading)
            .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(palette.border, lineWidth: 1))
        }
        .buttonStyle(.miloPlain)
    }

    @ViewBuilder
    private func approvalCardView(_ app: BotApprovalCard) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                Circle()
                    .fill(app.decision == .PENDING ? palette.warning : (app.decision == .APPROVED ? palette.accent : palette.danger))
                    .frame(width: 8, height: 8)
                Text("\(app.riskLabel) · \(app.hostName)")
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(app.decision == .PENDING ? palette.warning : (app.decision == .APPROVED ? palette.accent : palette.danger))
                Spacer()
            }

            Text(app.title)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            Text(app.commandPreview)
                .font(.system(size: MiloTypography.sm, design: .monospaced))
                .foregroundStyle(palette.codeText)
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.codeBg, in: RoundedRectangle(cornerRadius: 9, style: .continuous))

            if app.decision == .PENDING {
                HStack(spacing: 8) {
                    Button("批准执行") { onResolveApproval(true) }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.bgSurface)
                        .padding(.horizontal, 14)
                        .frame(height: 32)
                        .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 8, style: .continuous))

                    Button("驳回") { onResolveApproval(false) }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.danger)
                        .padding(.horizontal, 14)
                        .frame(height: 32)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(palette.border, lineWidth: 1))
                }
            } else {
                Text(app.decision == .APPROVED ? "已批准执行" : "已驳回")
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(app.decision == .APPROVED ? palette.accent : palette.danger)
            }
        }
        .padding(15)
        .frame(maxWidth: 580, alignment: .leading)
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 15, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))
    }

    @ViewBuilder
    private func questionCardView(_ qc: BotQuestionCard) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 7) {
                Circle().fill(palette.accent).frame(width: 8, height: 8)
                Text("需要你的确认")
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.accent)
            }

            Text(qc.question)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            VStack(alignment: .leading, spacing: 6) {
                let locked = qc.selectedOption != nil
                ForEach(qc.options, id: \.self) { opt in
                    let chosen = qc.selectedOption == opt
                    Button {
                        onAnswerQuestion(opt)
                    } label: {
                        HStack {
                            Text(opt)
                                .font(.system(size: MiloTypography.sm, weight: chosen ? .semibold : .regular))
                            Spacer()
                            if chosen { MiloCheckCircle(checked: true) }
                        }
                        .foregroundStyle(chosen ? palette.accent : palette.textPrimary)
                        .padding(.horizontal, 12)
                        .frame(height: 34)
                        .background(chosen ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(chosen ? palette.accent : palette.border, lineWidth: 1))
                        .opacity(locked && !chosen ? 0.55 : 1)
                    }
                    .buttonStyle(.miloPlain)
                    .disabled(locked)
                }
            }
        }
        .padding(15)
        .frame(maxWidth: 540, alignment: .leading)
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 15, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))
    }

    @ViewBuilder
    private func takeoverCardView(_ tk: BotTakeoverCard) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 7) {
                Circle().fill(tk.isResolved ? palette.accent : palette.danger).frame(width: 8, height: 8)
                Text(tk.isResolved ? "人工接管已完成 · \(tk.hostName)" : "需要人工接管 · \(tk.hostName)")
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(tk.isResolved ? palette.accent : palette.danger)
            }
            Text(tk.title)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.textPrimary)
            if let pageUrl = tk.pageUrl, !pageUrl.isEmpty {
                Text(tk.pageTitle.flatMap { $0.isEmpty ? nil : "\($0) · \(pageUrl)" } ?? pageUrl)
                    .font(.system(size: MiloTypography.xs, design: .monospaced))
                    .foregroundStyle(palette.textMuted)
                    .lineLimit(1)
            }
            Text(tk.detail)
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textSecondary)
            if let b64 = tk.previewBase64, !b64.isEmpty,
               let raw = Data(base64Encoded: b64, options: .ignoreUnknownCharacters),
               let nsImg = NSImage(data: raw) {
                Image(nsImage: nsImg)
                    .resizable()
                    .scaledToFit()
                    .frame(maxWidth: 520, maxHeight: 280)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
            }

            if !tk.isResolved {
                Button("我已接管并完成确认 · 交还 Bot 继续", action: onResolveTakeover)
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 14)
                    .frame(height: 32)
                    .background(palette.danger, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            }
        }
        .padding(15)
        .frame(maxWidth: 560, alignment: .leading)
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 15, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))
    }

    @ViewBuilder
    private func runDiffCardView(_ diff: BotRunDiffCard) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 7) {
                MiloIconView(.CODE, size: 15)
                    .foregroundStyle(palette.accent)
                Text(diff.summary)
                    .font(.system(size: MiloTypography.base, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
            }

            ForEach(diff.files) { f in
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 8) {
                        Text(f.path)
                            .font(.system(size: MiloTypography.sm, design: .monospaced))
                            .foregroundStyle(palette.textPrimary)
                            .lineLimit(1)
                        Spacer()
                        Text("+\(f.additions)")
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                            .foregroundStyle(Color(hex: "#34D399"))
                        Text("-\(f.deletions)")
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                            .foregroundStyle(palette.danger)
                        Button {
                            onQuoteDiffFile(f)
                        } label: {
                            Text("引用此文件")
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.textSecondary)
                                .padding(.horizontal, 8)
                                .frame(height: 22)
                                .background(palette.bgElevated, in: Capsule())
                                .overlay(Capsule().stroke(palette.border, lineWidth: 1))
                        }
                        .buttonStyle(.miloPlain)
                    }

                    VStack(alignment: .leading, spacing: 2) {
                        let snippetLines = f.diffSnippet.components(separatedBy: "\n")
                        ForEach(Array(snippetLines.enumerated()), id: \.offset) { _, rawLine in
                            let lineColor: Color = if rawLine.hasPrefix("@@") {
                                palette.textMuted
                            } else if rawLine.hasPrefix("+") {
                                Color(hex: "#34D399")
                            } else if rawLine.hasPrefix("-") {
                                palette.danger
                            } else {
                                palette.codeText
                            }
                            let lineBg: Color = if rawLine.hasPrefix("+") {
                                Color(hex: "#34D399").opacity(0.12)
                            } else if rawLine.hasPrefix("-") {
                                palette.danger.opacity(0.10)
                            } else {
                                Color.clear
                            }
                            Text(rawLine.isEmpty ? " " : rawLine)
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(lineColor)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.horizontal, 6)
                                .background(lineBg)
                        }
                    }
                    .padding(.vertical, 7)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(palette.codeBg, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                }
            }

            Button {
                onQuoteDiffFollowUp(diff)
            } label: {
                HStack(spacing: 5) {
                    MiloIconView(.REPLY, size: 13)
                    Text("引用此改动追问")
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                }
                .foregroundStyle(palette.textSecondary)
                .padding(.horizontal, 10)
                .frame(height: 28)
                .background(palette.bgElevated, in: Capsule())
                .overlay(Capsule().stroke(palette.border, lineWidth: 1))
            }
            .buttonStyle(.miloPlain)
        }
        .padding(15)
        .frame(maxWidth: 620, alignment: .leading)
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 15, style: .continuous).stroke(palette.borderStrong, lineWidth: 1))
    }
}

private struct BotGhostActionBtn: View {
    @Environment(\.miloPalette) private var palette
    let icon: MiloIcon
    let helpText: String
    let action: () -> Void

    @State private var hovering = false

    var body: some View {
        Button(action: action) {
            MiloIconView(icon, size: 14)
                .foregroundStyle(hovering ? palette.textPrimary : palette.textMuted)
                .frame(width: 26, height: 26)
                .background(hovering ? palette.bgHover : Color.clear, in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
        }
        .buttonStyle(.miloPlain)
        .onHover { newHover in
            if newHover && MiloScrollActivityTracker.shared.isScrolling { return }
            if hovering != newHover { hovering = newHover }
        }
        .help(helpText)
    }
}

private struct BotHeaderLiveDot: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let color: Color

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 20.0, paused: reduceMotion)) { context in
            let t = reduceMotion ? 0.0 : context.date.timeIntervalSinceReferenceDate
            let alpha = reduceMotion ? 0.9 : (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 3.4)))
            Circle()
                .fill(color.opacity(alpha))
                .frame(width: 6, height: 6)
        }
    }
}

private struct BotTypingDotsView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var dotSize: CGFloat = 6
    var tint: Color

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 24.0, paused: reduceMotion)) { context in
            let t = reduceMotion ? 0.0 : context.date.timeIntervalSinceReferenceDate
            HStack(spacing: max(4, dotSize * 0.65)) {
                ForEach(0..<3, id: \.self) { idx in
                    let phase = t * 5.2 - Double(idx) * 0.72
                    let wave = reduceMotion ? 0.5 : max(0.0, sin(phase))
                    let opacity = 0.34 + 0.62 * wave
                    let offsetY = reduceMotion ? 0.0 : -wave * 3.0
                    Circle()
                        .fill(tint.opacity(opacity))
                        .frame(width: dotSize, height: dotSize)
                        .offset(y: offsetY)
                }
            }
            .frame(height: dotSize + 6)
        }
    }
}

private struct BotLivePresenceBubbleView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let createdAtMs: Int64
    let activityLabel: String?
    let thinkingText: String
    let processStepsCount: Int
    let canExpandTrace: Bool
    let isExpanded: Bool
    let onToggleTrace: () -> Void

    private var thinkingSnippet: String {
        let lines = thinkingText
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard let last = lines.last else { return "" }
        let cleaned = last
            .replacingOccurrences(of: "**", with: "")
            .replacingOccurrences(of: "`", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if cleaned.count <= 34 { return cleaned }
        return String(cleaned.prefix(33)) + "…"
    }

    var body: some View {
        TimelineView(.animation(minimumInterval: 0.25, paused: reduceMotion)) { context in
            let nowMs = Int64(context.date.timeIntervalSince1970 * 1000)
            let elapsedSec = createdAtMs > 0 ? max(0.0, Double(nowMs - createdAtMs) / 1000.0) : 0.0
            let cleanAct = activityLabel?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let snippet = thinkingSnippet
            let showActivityPill = !cleanAct.isEmpty || !snippet.isEmpty || processStepsCount > 0 || elapsedSec >= 2.5

            if !showActivityPill {
                // Stage A/B: Natural IM compact typing capsule
                HStack(spacing: 6) {
                    BotTypingDotsView(dotSize: 6.5, tint: palette.textSecondary)
                }
                .padding(.horizontal, 15)
                .padding(.vertical, 11)
                .background(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .fill(palette.bgSurface)
                        .shadow(color: Color.black.opacity(palette.isDark ? 0.16 : 0.03), radius: 6, y: 2)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .stroke(palette.border, lineWidth: 1)
                )
                .opacity(elapsedSec < 0.22 && !reduceMotion ? 0.65 : 1.0)
            } else {
                // Stage C: Humanized single-line live activity capsule (tappable when trace exists)
                let primaryLabel: String = {
                    if !cleanAct.isEmpty { return cleanAct }
                    if !snippet.isEmpty { return "正在想 · \(snippet)" }
                    if processStepsCount > 0 { return "正在处理第 \(processStepsCount) 步…" }
                    return "正在梳理思路…"
                }()
                let timerText = elapsedSec >= 1.5 ? String(format: "%.1fs", elapsedSec) : ""

                Button {
                    if canExpandTrace { onToggleTrace() }
                } label: {
                    HStack(spacing: 9) {
                        BotTypingDotsView(dotSize: 5.5, tint: palette.accent)
                        Text(primaryLabel)
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .foregroundStyle(palette.textPrimary)
                            .lineLimit(1)
                        if !timerText.isEmpty {
                            Text(timerText)
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(palette.textMuted)
                                .monospacedDigit()
                        }
                        if canExpandTrace {
                            MiloIconView(isExpanded ? .CHEVRON_DOWN : .CHEVRON_RIGHT, size: 13)
                                .foregroundStyle(palette.textMuted)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .fill(palette.bgSurface)
                            .shadow(color: Color.black.opacity(palette.isDark ? 0.16 : 0.03), radius: 6, y: 2)
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .stroke(palette.borderStrong, lineWidth: 1)
                    )
                }
                .buttonStyle(.miloPlain)
                .disabled(!canExpandTrace)
            }
        }
    }
}

enum BotPresenceEmoji {
    static func resolve(
        runState: BotRunState,
        liveStatusText: String?,
        activityLabel: String?,
        hasThinking: Bool,
        hasStreamingText: Bool,
        hasProcessSteps: Bool,
        liveEmoji: String? = nil
    ) -> String? {
        let explicit = liveEmoji?.trimmingCharacters(in: .whitespacesAndNewlines)
        switch runState {
        case .IDLE, .SCHEDULED_WATCH:
            return nil
        case .APPROVAL_PAUSED:
            return (explicit?.isEmpty == false) ? explicit : "✋"
        case .QUESTION_PENDING:
            return (explicit?.isEmpty == false) ? explicit : "❓"
        case .TAKEOVER_REQUIRED:
            return (explicit?.isEmpty == false) ? explicit : "🤝"
        case .RUNNING:
            if let explicit, !explicit.isEmpty { return explicit }
            if hasStreamingText && (activityLabel?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true) {
                return "⌨️"
            }
            let phrase = [activityLabel, liveStatusText]
                .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
                .first(where: { !$0.isEmpty }) ?? ""
            return emojiForPhrase(phrase, hasThinking: hasThinking, hasProcessSteps: hasProcessSteps)
        }
    }

    static func emojiForPhrase(_ phrase: String, hasThinking: Bool = false, hasProcessSteps: Bool = false) -> String {
        let s = phrase.lowercased()
        if s.contains("正在输入") || s.contains("回复") { return "⌨️" }
        if s == "已读" || s.contains("已读") { return "👀" }
        if s.contains("长期记忆") || s.contains("画像") { return "🗂️" }
        if s.contains("技能") || s.contains("扩展工具") || s.contains("mcp") { return "🧩" }
        if s.contains("盲审") || s.contains("辩论") { return "⚖️" }
        if s.contains("协作") || s.contains("队友") || s.contains("协同") { return "🤝" }
        if s.contains("浏览器") { return "🖥️" }
        if s.contains("配图") || s.contains("生成图") { return "🎨" }
        if s.contains("回滚") || s.contains("快照") { return "⏪" }
        if s.contains("定时") || s.contains("例程") { return "⏰" }
        if s.contains("本机") || s.contains("日历") || s.contains("备忘") { return "📅" }
        if s.contains("查资料") || s.contains("联网") || s.contains("网页") || s.contains("web") { return "🌐" }
        if s.contains("测试") || s.contains("test") { return "🧪" }
        if s.contains("构建") || s.contains("编译") || s.contains("打包") || s.contains("build") { return "⚙️" }
        if s.contains("变更") || s.contains("git") || s.contains("diff") { return "🔀" }
        if s.contains("修改") || s.contains("编辑") || s.contains("写入") || s.contains("edit") { return "✍️" }
        if s.contains("翻看") || s.contains("读取") || s.contains("查看") || s.contains("read") { return "📖" }
        if s.contains("检索") || s.contains("搜索") || s.contains("查找") || s.contains("search") { return "🔍" }
        if s.contains("执行命令") || s.contains("终端") || s.contains("shell") || s.contains("命令") { return "⚡" }
        if s.contains("拆解") || s.contains("派单") || s.contains("工单") || s.contains("协调") || s.contains("汇总") { return "🤝" }
        if s.contains("等待") || s.contains("确认") { return "✋" }
        if s.contains("思考") || s.contains("梳理") || s.contains("分析") || s.contains("规划") { return "🤔" }
        if s.contains("推进") || s.contains("处理") { return "⚡" }
        if hasThinking { return "🧠" }
        if hasProcessSteps { return "⚡" }
        return "⌨️"
    }
}

/// Muse-style floating corner reaction badge perched on the upper edge of a message bubble.
private struct BotReactionCornerBadgeView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let reactions: [BotBubbleReaction]
    let onToggle: (String) -> Void
    @State private var appeared = false

    private struct ReactionGroup: Identifiable {
        let emoji: String
        let count: Int
        let hasUser: Bool
        var id: String { emoji }
    }

    private var grouped: [ReactionGroup] {
        var order: [String] = []
        var counts: [String: Int] = [:]
        var userSet: Set<String> = []
        for r in reactions where !r.emoji.isEmpty {
            if counts[r.emoji] == nil { order.append(r.emoji) }
            counts[r.emoji, default: 0] += 1
            if r.isFromUser { userSet.insert(r.emoji) }
        }
        return order.map { ReactionGroup(emoji: $0, count: counts[$0] ?? 1, hasUser: userSet.contains($0)) }
    }

    var body: some View {
        HStack(spacing: 3) {
            ForEach(grouped) { g in
                Button {
                    if !g.hasUser {
                        NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .now)
                    }
                    onToggle(g.emoji)
                } label: {
                    HStack(spacing: 2) {
                        Text(g.emoji)
                            .font(.system(size: MiloTypography.xs))
                        if g.count > 1 {
                            Text("\(g.count)")
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(g.hasUser ? palette.accent : palette.textSecondary)
                        }
                    }
                    .padding(.horizontal, g.count > 1 ? 6 : 5)
                    .frame(minWidth: 24, minHeight: 24)
                    .background(
                        Capsule()
                            .fill(g.hasUser ? palette.accentSoft : palette.bgSurface)
                            .shadow(color: Color.black.opacity(palette.isDark ? 0.34 : 0.12), radius: 5, y: 1.5)
                    )
                    .overlay(
                        Capsule().stroke(g.hasUser ? palette.accent.opacity(0.65) : palette.borderStrong, lineWidth: 1)
                    )
                }
                .buttonStyle(.miloPlain)
                .help("点按切换 \(g.emoji) 回应")
            }
        }
        .scaleEffect(appeared || reduceMotion ? 1.0 : 0.55)
        .opacity(appeared || reduceMotion ? 1.0 : 0.0)
        .onAppear {
            if !reduceMotion {
                withAnimation(.spring(response: 0.24, dampingFraction: 0.66)) {
                    appeared = true
                }
            } else {
                appeared = true
            }
            if reactions.contains(where: { !$0.isFromUser }) {
                NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .now)
            }
        }
    }
}

private struct BotIsolatedComposerField: View {
    let placeholder: String
    @Binding var text: String
    let fontSize: CGFloat
    let focusTrigger: Int
    let onFocusChanged: (Bool) -> Void
    let onSubmit: () -> Void

    @FocusState private var focused: Bool

    var body: some View {
        TextField(placeholder, text: $text, axis: .vertical)
            .textFieldStyle(.plain)
            .focused($focused)
            .font(.system(size: fontSize))
            .lineLimit(1...7)
            .onSubmit(onSubmit)
            .onChange(of: focusTrigger) { _, _ in
                focused = true
            }
            .onChange(of: focused) { _, isFocused in
                onFocusChanged(isFocused)
            }
    }
}
