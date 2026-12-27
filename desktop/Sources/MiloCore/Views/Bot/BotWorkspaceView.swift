import AppKit
import ImageIO
import SwiftUI
import UniformTypeIdentifiers

public struct BotWorkspaceView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.controlActiveState) private var controlActiveState
    @Bindable public var store: AppStore

    @State private var showMorePopover = false
    @State private var showDiscussionModePopover = false
    @State private var showMiniProgramPopover = false

    @State private var showQueueSheet = false
    @State private var showForwardSheet = false
    @State private var showNewTopicSheet = false
    @State private var renamingBucket: (id: String, title: String, isGroup: Bool)? = nil
    @State private var renameBucketDraft = ""
    @State private var confirmClearMessages = false
    @State private var confirmDeleteMulti = false

    @State private var isDropTargeted = false
    @State private var lightboxRequest: AttachmentLightboxRequest? = nil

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
    @State private var activeBrowserTakeover: DesktopBrowserTakeoverContext? = nil
    @State private var activeJumpBubbleId: String? = nil
    @State private var jumpHighlightTask: Task<Void, Never>? = nil
    @State private var botJumpSeq: Int = 0
    @State private var botJumpRequest: MiloVirtualScrollJump? = nil
    @State private var botSendScrollTrigger: Int = 0
    @State private var headerAvatarBurst: BotAvatarBurstTrigger? = nil
    @State private var headerBurstSeq: Int = 0
    @State private var headerPunctuationPulse: BotAvatarPunctuationPulse? = nil
    @State private var headerPunctSeq: Int = 0
    @State private var lastObservedRunState: BotRunState = .IDLE
    @State private var lastObservedLiveAction: BotAvatarAction? = nil
    @State private var lastObservedLiveEye: BotAvatarEyeStyle? = nil
    @State private var lastStreamedBubbleId: String? = nil
    @State private var lastStreamedTextUTF8Len: Int = 0
    @State private var botComposerFocusTrigger: Int = 0
    @State private var quickPromptInjectSeq: Int = 0
    @State private var quickPromptInjectText: String = ""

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

    private var botChatStage: some View {
        let conv = state.botConversations.first { $0.id == state.activeBotConversationId } ?? state.botConversations.first
        let currentScope = conv.map { botScopeKey($0) } ?? ""

        return botChatStageWithPrimarySheets(conv: conv, currentScope: currentScope)
            .sheet(item: $lightboxRequest) { req in
                AttachmentLightboxSheet(attachments: req.attachments, initialIndex: req.initialIndex) {
                    lightboxRequest = nil
                }
                .environment(\.miloPalette, palette)
                .environment(\.miloLanguage, store.effectiveLanguage)
                .miloSheetChrome()
            }
            .sheet(item: $activeBrowserTakeover) { ctx in
                ZStack {
                    DesktopBrowserTakeoverSheet(
                        store: store,
                        context: ctx,
                        onClose: { activeBrowserTakeover = nil },
                        onResolve: { handoff in
                            if !ctx.bubbleId.isEmpty {
                                store.resolveBotTakeover(ctx.conversationId, bubbleId: ctx.bubbleId, handoffValue: handoff)
                            }
                            activeBrowserTakeover = nil
                        }
                    )
                    ToastOverlayView(store: store)
                }
                .environment(\.miloPalette, palette)
                .environment(\.miloLanguage, store.effectiveLanguage)
                .miloSheetChrome()
            }
            .alert(
                L("清空当前对话消息？", "Clear messages in this chat?"),
                isPresented: $confirmClearMessages
            ) {
                Button(L("清空消息", "Clear Messages"), role: .destructive) {
                    if let conv, store.clearBotConversationMessages(conv.id) {
                        store.showToast(L("已清空当前对话消息", "Cleared messages in this chat"))
                    }
                }
                Button(L("取消", "Cancel"), role: .cancel) {}
            } message: {
                Text(L("仅移除当前对话视图中的消息记录，该助手的 SOUL.md 人设与 MEMORY.md 长期记忆仍会完整保留。", "Removes messages from this chat view only. SOUL.md and MEMORY.md remain intact."))
            }
            .alert(
                L("删除所选的 \(selectedBubbleIds.count) 条消息？", "Delete \(selectedBubbleIds.count) selected message\(selectedBubbleIds.count == 1 ? "" : "s")?"),
                isPresented: $confirmDeleteMulti
            ) {
                Button(L("删除", "Delete"), role: .destructive) {
                    if let conv {
                        let cnt = store.deleteBotBubbles(conv.id, bubbleIds: Array(selectedBubbleIds))
                        if cnt > 0 { store.showToast(L("已删除 \(cnt) 条消息", "Deleted \(cnt) message\(cnt == 1 ? "" : "s")")) }
                    }
                    selectedBubbleIds.removeAll()
                    multiSelectMode = false
                }
                Button(L("取消", "Cancel"), role: .cancel) {}
            } message: {
                Text(L("删除后不可恢复，但助手记忆中的已保存要点不会丢失。", "Deleted messages cannot be recovered, though saved items in bot memory are kept."))
            }
    }

    private func botChatStageWithPrimarySheets(conv: BotConversation?, currentScope: String) -> some View {
        botChatStageWithLifecycle(conv: conv, currentScope: currentScope)
            .sheet(isPresented: $showNewTopicSheet) {
                if let conv {
                    ZStack {
                        botNewTopicSheet(conv: conv)
                        ToastOverlayView(store: store)
                    }
                    .environment(\.miloPalette, palette)
                    .environment(\.miloLanguage, store.effectiveLanguage)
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
                    .environment(\.miloLanguage, store.effectiveLanguage)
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
                    .environment(\.miloLanguage, store.effectiveLanguage)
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
                    .environment(\.miloLanguage, store.effectiveLanguage)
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
                    .environment(\.miloLanguage, store.effectiveLanguage)
                    .miloSheetChrome()
                }
            }
    }

    private func botChatStageWithLifecycle(conv: BotConversation?, currentScope: String) -> some View {
        let activeStreamUTF8Count: Int = {
            guard let conv else { return 0 }
            return store.activeBotMessages(conv).last(where: { !$0.isContextResetMarker })?.text.utf8.count ?? 0
        }()

        return botChatStageBase(conv: conv, currentScope: currentScope)
            .onAppear {
                if let conv {
                    let scopeKey = botScopeKey(conv)
                    lastObservedRunState = conv.runState
                    attachments = store.currentBotScopeAttachments(scopeKey: scopeKey)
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
            .onChange(of: activeStreamUTF8Count) { _, _ in
                guard let conv, conv.runState == .RUNNING,
                      let last = store.activeBotMessages(conv).last(where: { !$0.isContextResetMarker }),
                      !last.isFromUser, last.deliveryStatus == .REPLYING else { return }
                let txt = last.text
                let utf8Count = txt.utf8.count
                if lastStreamedBubbleId != last.id {
                    lastStreamedBubbleId = last.id
                    lastStreamedTextUTF8Len = utf8Count
                } else if utf8Count > lastStreamedTextUTF8Len {
                    let delta = utf8Count - lastStreamedTextUTF8Len
                    let utf8 = txt.utf8
                    let rawStart = utf8.index(utf8.endIndex, offsetBy: -delta, limitedBy: utf8.startIndex) ?? utf8.startIndex
                    let alignedStart = rawStart.samePosition(in: txt) ?? txt.startIndex
                    let added = txt[alignedStart...]
                    lastStreamedTextUTF8Len = utf8Count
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
                    lastStreamedTextUTF8Len = 0
                }
            }
            .onChange(of: currentScope) { oldScope, newScope in
                if !oldScope.isEmpty {
                    store.setBotScopeAttachments(attachments, scopeKey: oldScope)
                }
                attachments = newScope.isEmpty ? [] : store.currentBotScopeAttachments(scopeKey: newScope)
                showMorePopover = false
                showDiscussionModePopover = false
                showMiniProgramPopover = false
                replyQuote = nil
                multiSelectMode = false
                selectedBubbleIds.removeAll()
                editingQueuedId = nil
                activeJumpBubbleId = nil
            }
            .onDisappear {
                if let conv {
                    let scopeKey = botScopeKey(conv)
                    store.setBotScopeAttachments(attachments, scopeKey: scopeKey)
                }
            }
    }

    private func botChatStageBase(conv: BotConversation?, currentScope: String) -> some View {
        VStack(spacing: 0) {
            if let conv {
                botActiveConversationBody(conv: conv)
            } else {
                botEmptyConversationPlaceholder
            }
        }
        .background(palette.bgChat)
        .overlay {
            if isDropTargeted {
                RoundedRectangle(cornerRadius: 16, style: .circular)
                    .strokeBorder(palette.accent, style: StrokeStyle(lineWidth: 2, dash: [8, 5]))
                    .background(palette.accentSoft.opacity(0.35), in: RoundedRectangle(cornerRadius: 16, style: .circular))
                    .padding(12)
                    .allowsHitTesting(false)
            }
        }
        .onDrop(of: [.fileURL], isTargeted: $isDropTargeted) { providers in
            guard conv != nil, !currentScope.isEmpty else { return false }
            return handleDroppedBotFiles(providers, targetScopeKey: currentScope)
        }
    }

    @ViewBuilder
    private func botActiveConversationBody(conv: BotConversation) -> some View {
        let primaryBot = store.botById(conv.botId)
        let members = conv.memberBotIds.compactMap { store.botById($0) }
        let host = store.hostById(conv.hostId)
        let messages = store.activeBotMessages(conv)
        let modelConfig = store.currentBotConversationModelConfig(conv.id)

        botTopBar(conv: conv, primaryBot: primaryBot, members: members)

        if conv.kind == .GROUP || !conv.sideChats.isEmpty {
            botTopicOrSideBar(conv: conv)
        }

        botMessageFeedSection(conv: conv, messages: messages)

        if multiSelectMode {
            botMultiSelectBar(conv: conv)
        } else {
            BotComposerDockView(
                store: store,
                conv: conv,
                primaryBot: primaryBot,
                members: members,
                host: host,
                modelConfig: modelConfig,
                replyQuote: $replyQuote,
                attachments: $attachments,
                externalFocusTrigger: botComposerFocusTrigger,
                quickPromptInjectSeq: quickPromptInjectSeq,
                quickPromptInjectText: quickPromptInjectText,
                onRequestNewTopic: {
                    newTopicTitle = ""
                    newTopicSoul = ""
                    showNewTopicSheet = true
                },
                onRequestShowQueue: { showQueueSheet = true },
                onRequestShowMiniProgram: { showMiniProgramPopover = true },
                onOpenLightbox: { req in lightboxRequest = req },
                onSentMessage: { botSendScrollTrigger += 1 }
            )
        }
    }

    private func botMessageFeedSection(conv: BotConversation, messages: [BotChatBubble]) -> some View {
        let convId = conv.id
        let convBotId = conv.botId
        return BotMessageFeedView(
            palette: palette,
            convId: convId,
            convKind: conv.kind,
            convTitle: conv.title,
            convBotId: convBotId,
            convMemberBotIds: conv.memberBotIds,
            convActiveSideChatId: conv.activeSideChatId,
            convRunState: conv.runState,
            scopeKey: botScopeKey(conv),
            messages: messages,
            bots: state.bots,
            miniPrograms: state.miniPrograms,
            activeJumpBubbleId: activeJumpBubbleId,
            pendingJump: state.pendingBotJumpBubbleId,
            multiSelectMode: multiSelectMode,
            selectedBubbleIds: selectedBubbleIds,
            codeWordWrap: state.codeWordWrap,
            fontScale: state.chatFontScale,
            languageRaw: MiloL10n.current.rawValue,
            scrollToBottomTrigger: botSendScrollTrigger &+ store.botEntryScrollSeq,
            jumpRequest: botJumpRequest,
            onToggleSelect: { bubbleId in
                if selectedBubbleIds.contains(bubbleId) { selectedBubbleIds.remove(bubbleId) }
                else { selectedBubbleIds.insert(bubbleId) }
            },
            onOpenProfile: { botId in
                store.openBotProfile(botId)
            },
            onCopyText: { bubble in
                copyToClipboard(store.botBubblePlainText(bubble), toast: L("已复制到剪贴板", "Copied to clipboard"))
            },
            onCopyCode: { snippet in
                copyToClipboard(snippet, toast: L("已复制代码", "Code copied"))
            },
            onReplyQuote: { bubble, senderName in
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
            onForwardSingle: { bubbleId in
                selectedBubbleIds = [bubbleId]
                forwardTargets = []
                forwardNote = ""
                forwardMerged = false
                showForwardSheet = true
            },
            onDistillToMemory: { rawText in
                if store.distillSideChatBubbleToMemory(convBotId, rawText: rawText) {
                    store.showToast(L("已写入该 Bot 的 MEMORY.md", "Saved to this bot's MEMORY.md"))
                } else {
                    store.showToast(L("该条记忆已存在", "Memory item already exists"))
                }
            },
            onEnterMultiSelect: { bubbleId in
                multiSelectMode = true
                selectedBubbleIds = [bubbleId]
            },
            onDeleteBubble: { bubbleId in
                _ = store.deleteBotBubbles(convId, bubbleIds: [bubbleId])
                store.showToast(L("已删除该条消息", "Deleted message"))
            },
            onResendFailed: { bubbleId in
                store.resendFailedBotBubble(convId, bubbleId: bubbleId)
            },
            onRetryReply: { bubbleId in
                store.retryBotReply(convId, bubbleId: bubbleId)
            },
            onToggleProcess: { bubbleId in
                store.toggleProcessExpanded(convId, bubbleId: bubbleId)
            },
            onToggleReaction: { bubble, emoji in
                let alreadyUserReacted = bubble.reactions.contains { $0.isFromUser && $0.emoji == emoji }
                store.toggleBotBubbleReaction(convId, bubbleId: bubble.id, emoji: emoji)
                if !alreadyUserReacted && !bubble.isFromUser && ["👍", "❤️", "🔥"].contains(emoji) {
                    fireHeaderAvatarBurst(emoji == "❤️" ? .loveSwoon : .giggleShiver, durationSec: 1.85)
                }
            },
            onResolveApproval: { bubbleId, approve in
                store.resolveBotApproval(convId, bubbleId: bubbleId, approve: approve)
            },
            onAnswerQuestion: { bubbleId, opt in
                store.answerBotQuestion(convId, bubbleId: bubbleId, option: opt)
            },
            onResolveTakeover: { bubbleId in
                store.resolveBotTakeover(convId, bubbleId: bubbleId)
            },
            onDismissTakeover: { bubbleId in
                store.dismissBotTakeover(convId, bubbleId: bubbleId)
            },
            onOpenBrowserTakeover: { bubbleId, senderName, tk in
                let sid = (tk.sessionId?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 }
                    ?? (convBotId.isEmpty ? convId : convBotId)
                activeBrowserTakeover = DesktopBrowserTakeoverContext(
                    id: "\(bubbleId)_\(sid)",
                    conversationId: convId,
                    bubbleId: bubbleId,
                    sessionId: sid,
                    botName: senderName,
                    title: tk.title,
                    initialUrl: tk.pageUrl ?? "",
                    previewBase64: tk.previewBase64
                )
            },
            onQuoteDiffFollowUp: { bubbleId, senderName, diff in
                let firstFile = diff.files.first?.path ?? L("改动", "changes")
                replyQuote = BotReplyQuote(
                    bubbleId: bubbleId,
                    senderName: senderName,
                    excerpt: "\(diff.summary) (\(firstFile))"
                )
                botComposerFocusTrigger += 1
            },
            onQuoteDiffFile: { bubbleId, senderName, file in
                replyQuote = BotReplyQuote(
                    bubbleId: bubbleId,
                    senderName: senderName,
                    excerpt: L("文件 \(file.path) (+\(file.additions)/-\(file.deletions))", "File \(file.path) (+\(file.additions)/-\(file.deletions))")
                )
                botComposerFocusTrigger += 1
            },
            onOpenAttachment: { bubbleAttachments, att in
                let siblings = bubbleAttachments.isEmpty ? [att] : bubbleAttachments
                let idx = siblings.firstIndex(where: { $0.id == att.id }) ?? 0
                lightboxRequest = AttachmentLightboxRequest(attachments: siblings, initialIndex: idx)
            },
            onOpenMiniProgram: { mp in
                store.openMiniProgram(mp)
            },
            onOpenForwardRecord: { fw in
                viewingForwardRecord = fw
            },
            onPickQuickPrompt: { prompt in
                quickPromptInjectText = prompt
                quickPromptInjectSeq &+= 1
                botComposerFocusTrigger &+= 1
            },
            onHandlePendingJump: { jumpId, asyncClear in
                triggerBotJump(to: jumpId)
                if asyncClear {
                    DispatchQueue.main.async {
                        store.clearPendingBotJump()
                    }
                } else {
                    store.clearPendingBotJump()
                }
            }
        )
        .equatable()
    }

    @ViewBuilder
    private var botEmptyConversationPlaceholder: some View {
        Spacer()
        VStack(spacing: 14) {
            MiloIconView(.BOT, size: 36)
                .foregroundStyle(palette.textMuted)
            Text(L("暂无对话", "No Bot Chats"))
                .font(.system(size: MiloTypography.lg, weight: .semibold))
                .foregroundStyle(palette.textPrimary)
            HStack(spacing: 10) {
                MiloPillButton(title: L("新建助手", "New Bot"), icon: .PLUS, isActive: true) {
                    store.openCreateBotPage()
                }
                MiloPillButton(title: L("新建群聊", "New Group"), icon: .USERS) {
                    store.openCreateGroupPage()
                }
            }
            .padding(.top, 4)
        }
        .padding(28)
        Spacer()
    }

    private func botScopeKey(_ conv: BotConversation) -> String {
        "\(conv.id)|\(conv.activeTopicId ?? "")|\(conv.activeSideChatId ?? "")"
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
                    let activeConv = store.state.botConversations.first { $0.id == store.state.activeBotConversationId } ?? store.state.botConversations.first
                    if activeConv.map({ botScopeKey($0) }) == targetScopeKey {
                        attachments = next
                    }
                    store.showToast(L("已添加附件「\(url.lastPathComponent)」", "Added attachment \"\(url.lastPathComponent)\""))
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
                MiloIconButton(icon: .PANEL_LEFT, size: 15, helpText: L("展开侧边栏 (⌘B)", "Show Sidebar (⌘B)")) {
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
                .help(L("查看群聊资料与成员", "View group profile & members"))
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
                .help(L("点按戳一戳 \(primaryBot.name)", "Tap to poke \(primaryBot.name)"))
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
                                    .background(palette.accentSoft, in: Capsule(style: .circular))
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
                        .animation(MiloMotion.quick, value: liveEmoji)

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
            .help(conv.kind == .GROUP ? L("查看群聊资料与成员", "View group profile & members") : L("查看助手资料与 MEMORY.md", "View bot profile & MEMORY.md"))

            Spacer(minLength: 8)

            if multiSelectMode {
                Text(L("已选 \(selectedBubbleIds.count) 条", "\(selectedBubbleIds.count) selected"))
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                MiloPillButton(title: L("完成", "Done"), isActive: true) {
                    multiSelectMode = false
                    selectedBubbleIds.removeAll()
                }
            } else {
                if conv.runState == .RUNNING || conv.runState == .APPROVAL_PAUSED {
                    Button {
                        store.stopBotConversationRun(conv.id)
                        store.showToast(L("已停止当前运行", "Stopped current run"))
                    } label: {
                        HStack(spacing: 5) {
                            MiloIconView(.STOP, size: 13)
                            Text(L("停止", "Stop"))
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                        }
                        .foregroundStyle(palette.danger)
                        .padding(.horizontal, 10)
                        .frame(height: 28)
                        .background(palette.dangerSoft, in: Capsule(style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                }

                if !conv.queuedPrompts.isEmpty {
                    MiloPillButton(title: L("队列 \(conv.queuedPrompts.count)", "Queue \(conv.queuedPrompts.count)"), icon: .CLOCK) {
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
                        .background(palette.accentSoft, in: Capsule(style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                    .help(L("切换群讨论协作模式", "Switch group discussion mode"))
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
                                    store.showToast(L("已切换为「\(meta.label)」", "Switched to \"\(meta.label)\""))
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
                        helpText: L("打开内置小程序", "Open built-in mini apps")
                    ) {
                        showMiniProgramPopover.toggle()
                    }
                    .popover(isPresented: $showMiniProgramPopover, arrowEdge: .bottom) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L("内置小程序", "Built-in Mini Apps"))
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.textMuted)
                                .padding(.horizontal, 10)
                                .padding(.top, 4)
                                .padding(.bottom, 4)

                            ForEach(state.miniPrograms) { mp in
                                MiloPopoverMenuRow(
                                    title: localizedMiniProgramName(mp),
                                    subtitle: localizedMiniProgramCategory(mp.category),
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
                    helpText: L("更多会话操作与资料", "More actions & info")
                ) {
                    showMorePopover.toggle()
                }
                .popover(isPresented: $showMorePopover, arrowEdge: .bottom) {
                    VStack(spacing: 2) {
                        MiloPopoverMenuRow(
                            title: conv.kind == .GROUP ? L("群聊资料与成员", "Group Info & Members") : L("助手资料与记忆", "Profile & Memory"),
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
                            title: conv.kind == .GROUP ? L("新建群话题…", "New Group Topic…") : L("开启独立旁聊…", "Start Side Chat…"),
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
                            title: L("打开浏览器", "Open Browser"),
                            leading: {
                                MiloIconView(.GLOBE, size: 15).foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            let sid = conv.botId.isEmpty ? conv.id : conv.botId
                            activeBrowserTakeover = DesktopBrowserTakeoverContext(
                                id: "proactive_\(sid)",
                                conversationId: conv.id,
                                bubbleId: "",
                                sessionId: sid,
                                botName: store.conversationDisplayName(conv),
                                title: L("应用内浏览器", "In-App Browser"),
                                initialUrl: "",
                                previewBase64: nil
                            )
                        }

                        MiloPopoverMenuRow(
                            title: conv.isPinned ? L("取消置顶", "Unpin") : L("置顶对话", "Pin Chat"),
                            leading: {
                                MiloIconView(conv.isPinned ? .UNPIN : .PIN, size: 15)
                                    .foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            let pinned = store.toggleBotConversationPinned(conv.id)
                            store.showToast(pinned ? L("已置顶会话", "Pinned conversation") : L("已取消置顶", "Unpinned conversation"))
                        }

                        MiloPopoverMenuRow(
                            title: conv.isMuted ? L("恢复消息提醒", "Unmute Notifications") : L("消息免打扰", "Mute Notifications"),
                            leading: {
                                MiloIconView(.BELL_OFF, size: 15).foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            let muted = store.toggleBotConversationMuted(conv.id)
                            store.showToast(muted ? L("已开启免打扰", "Muted notifications") : L("已恢复消息提醒", "Notifications restored"))
                        }

                        MiloPopoverMenuRow(
                            title: L("多选消息与转发", "Select & Forward Messages"),
                            leading: {
                                MiloIconView(.MULTI_SELECT, size: 15).foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            selectedBubbleIds.removeAll()
                            multiSelectMode = true
                        }

                        MiloPopoverMenuRow(
                            title: L("重置引擎上下文 (/reset)", "Reset Context (/reset)"),
                            leading: {
                                MiloIconView(.REFRESH, size: 15).foregroundStyle(palette.textSecondary)
                            }
                        ) {
                            showMorePopover = false
                            store.resetBotConversationContext(conv.id)
                            store.showToast(L("已重置引擎上下文", "Engine context reset"))
                        }

                        Rectangle().fill(palette.border).frame(height: 1).padding(.vertical, 3)

                        MiloPopoverMenuRow(
                            title: L("清空当前对话消息", "Clear Chat Messages"),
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
                    .environment(\.miloPalette, palette)
                    .environment(\.miloLanguage, store.effectiveLanguage)
                    .miloPopoverChrome()
                }
            }
        }
        .padding(.horizontal, 18)
        .frame(height: 50)
        .background {
            ZStack {
                palette.bgChat.ignoresSafeArea(.container, edges: .top)
                MiloWindowDragArea()
            }
        }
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
            if !custom.isEmpty { return MiloL10n.localize(custom) }
            let active = store.activeBotMessages(conv).last
            if let act = active?.activityLabel, !act.isEmpty { return MiloL10n.localize(act) }
            if let think = active?.thinkingText, !think.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
               (active?.text.isEmpty ?? true) {
                return L("正在思考…", "Thinking…")
            }
            return L("正在输入…", "Typing…")
        case .APPROVAL_PAUSED:
            return custom.isEmpty ? L("等待你确认", "Awaiting approval") : MiloL10n.localize(custom)
        case .QUESTION_PENDING:
            return custom.isEmpty ? L("等待你选择", "Awaiting choice") : MiloL10n.localize(custom)
        case .TAKEOVER_REQUIRED:
            return custom.isEmpty ? L("等待你接管", "Takeover needed") : MiloL10n.localize(custom)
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
            return L("\(members.count) 位队友 · \(SeedData.groupDiscussionMeta(conv.discussionMode).label)", "\(members.count) members · \(SeedData.groupDiscussionMeta(conv.discussionMode).label)")
        }
        if let primaryBot {
            let role = primaryBot.roleKind == .DISPATCHER ? L("幕僚长", "Chief of Staff") : MiloL10n.localize(primaryBot.roleTag)
            return "\(role) · \(primaryBot.handle)"
        }
        return L("助手对话", "Bot Chat")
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
                            .background(active ? palette.textPrimary : palette.bgElevated, in: Capsule(style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                        .contextMenu {
                            Button(L("重命名话题", "Rename Topic")) {
                                renameBucketDraft = topic.title
                                renamingBucket = (topic.id, topic.title, true)
                            }
                            if conv.topics.count > 1 {
                                Button(L("删除话题", "Delete Topic"), role: .destructive) {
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
                            Text(L("新话题", "New Topic"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                        }
                        .foregroundStyle(palette.textMuted)
                        .padding(.horizontal, 10)
                        .frame(height: 28)
                        .background(palette.bgSurface, in: Capsule(style: .circular))
                        .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
                    }
                    .buttonStyle(.miloPlain)
                } else {
                    let mainActive = conv.activeSideChatId == nil
                    Button {
                        store.selectBotSideChat(conv.id, sideChatId: nil)
                    } label: {
                        Text(L("主聊", "Main"))
                            .font(.system(size: MiloTypography.sm, weight: mainActive ? .semibold : .medium))
                            .foregroundStyle(mainActive ? palette.bgSurface : palette.textSecondary)
                            .padding(.horizontal, 11)
                            .frame(height: 28)
                            .background(mainActive ? palette.textPrimary : palette.bgElevated, in: Capsule(style: .circular))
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
                            .background(active ? palette.textPrimary : palette.bgElevated, in: Capsule(style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                        .contextMenu {
                            Button(L("重命名旁聊", "Rename Side Chat")) {
                                renameBucketDraft = sc.title
                                renamingBucket = (sc.id, sc.title, false)
                            }
                            Button(L("删除旁聊", "Delete Side Chat"), role: .destructive) {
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
                            Text(L("新旁聊", "New Side Chat"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                        }
                        .foregroundStyle(palette.textMuted)
                        .padding(.horizontal, 10)
                        .frame(height: 28)
                        .background(palette.bgSurface, in: Capsule(style: .circular))
                        .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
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

    // MARK: - Message Stream Jump Helper

    private func triggerBotJump(to bubbleId: String) {
        triggerJumpHighlight(bubbleId)
        botJumpSeq += 1
        botJumpRequest = MiloVirtualScrollJump(seq: botJumpSeq, rowId: bubbleId, anchor: .center, animated: true)
    }

    // MARK: - Multi-Select Bottom Bar

    @ViewBuilder
    private func botMultiSelectBar(conv: BotConversation) -> some View {
        let count = selectedBubbleIds.count
        HStack(spacing: 10) {
            Text(L("已选 \(count) 条消息", "\(count) selected"))
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            Spacer()

            MiloPillButton(title: L("合并转发", "Merge & Forward"), icon: .FORWARD) {
                forwardMerged = true
                forwardTargets = []
                forwardNote = ""
                showForwardSheet = true
            }
            .disabled(count == 0)
            .opacity(count == 0 ? 0.45 : 1)

            MiloPillButton(title: L("逐条转发", "Forward Each"), icon: .SHARE) {
                forwardMerged = false
                forwardTargets = []
                forwardNote = ""
                showForwardSheet = true
            }
            .disabled(count == 0)
            .opacity(count == 0 ? 0.45 : 1)

            MiloPillButton(title: L("复制", "Copy"), icon: .COPY) {
                let picked = store.activeBotMessages(conv)
                    .filter { selectedBubbleIds.contains($0.id) && !$0.isContextResetMarker }
                    .map { "\(store.botBubbleSenderName(conv: conv, bubble: $0)): \(store.botBubblePlainText($0))" }
                if !picked.isEmpty {
                    copyToClipboard(picked.joined(separator: "\n\n"), toast: L("已复制 \(picked.count) 条消息", "Copied \(picked.count) message\(picked.count == 1 ? "" : "s")"))
                }
            }
            .disabled(count == 0)
            .opacity(count == 0 ? 0.45 : 1)

            Button {
                confirmDeleteMulti = true
            } label: {
                HStack(spacing: 5) {
                    MiloIconView(.TRASH, size: 14)
                    Text(L("删除", "Delete"))
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                }
                .foregroundStyle(palette.danger)
                .padding(.horizontal, 12)
                .frame(height: 32)
                .background(palette.dangerSoft, in: Capsule(style: .circular))
            }
            .buttonStyle(.miloPlain)
            .disabled(count == 0)

            MiloIconButton(icon: .CLOSE, size: 14, helpText: L("退出多选", "Exit multi-select")) {
                multiSelectMode = false
                selectedBubbleIds.removeAll()
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .background(
            RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular)
                .fill(palette.bgSurface)
                .miloShadow(.floating, isDark: palette.isDark)
        )
        .overlay(RoundedRectangle(cornerRadius: MiloRadius.lg, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
        .frame(maxWidth: 820)
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 24)
        .padding(.bottom, 18)
    }

    // MARK: - Sheets

    @ViewBuilder
    private func botNewTopicSheet(conv: BotConversation) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(conv.kind == .GROUP ? L("新建群内话题", "New Group Topic") : L("开启独立旁聊", "Start Side Chat"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14) { showNewTopicSheet = false }
            }

            TextField(conv.kind == .GROUP ? L("话题标题…", "Topic title…") : L("旁聊标题…", "Side chat title…"), text: $newTopicTitle)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))

            if conv.kind != .GROUP {
                TextField(L("临时人设提示词（可选）…", "Temporary prompt (optional)…"), text: $newTopicSoul, axis: .vertical)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.base))
                    .lineLimit(2...4)
                    .padding(10)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
            }

            HStack {
                Spacer()
                Button(L("取消", "Cancel")) { showNewTopicSheet = false }
                    .buttonStyle(.miloPlain)
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                Button(L("创建并切换", "Create & Open")) {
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
                    in: RoundedRectangle(cornerRadius: 10, style: .circular)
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
                Text(bucket.isGroup ? L("重命名群话题", "Rename Group Topic") : L("重命名旁聊", "Rename Side Chat"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14) { renamingBucket = nil }
            }
            TextField(L("输入名称…", "Enter title…"), text: $renameBucketDraft)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
            HStack {
                Spacer()
                Button(L("取消", "Cancel")) { renamingBucket = nil }
                    .buttonStyle(.miloPlain)
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 14)
                    .frame(height: 34)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
                Button(L("保存", "Save")) {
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
                    in: RoundedRectangle(cornerRadius: 9, style: .circular)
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
                Text(L("待执行指令队列 (\(conv.queuedPrompts.count))", "Queued Prompts (\(conv.queuedPrompts.count))"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                Spacer()
                MiloPillButton(title: L("立即派发下一条", "Dispatch Next")) {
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
                                    TextField(L("编辑指令…", "Edit prompt…"), text: $editingQueuedText)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.base))
                                        .padding(8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                    HStack {
                                        Button(L("保存", "Save")) {
                                            store.editQueuedPrompt(conv.id, promptId: qp.id, newText: editingQueuedText)
                                            editingQueuedId = nil
                                        }
                                        .buttonStyle(.miloPlain)
                                        .foregroundStyle(palette.accent)
                                        Button(L("取消", "Cancel")) { editingQueuedId = nil }
                                            .buttonStyle(.miloPlain)
                                            .foregroundStyle(palette.textSecondary)
                                    }
                                } else {
                                    Text(qp.text)
                                        .font(.system(size: MiloTypography.base, weight: .medium))
                                    HStack {
                                        Text(qp.isLockedDispatched ? L("已锁发执行中", "Dispatched & Running") : L("等待顺位派发", "Queued"))
                                            .font(.system(size: MiloTypography.sm))
                                            .foregroundStyle(palette.textSecondary)
                                        Spacer()
                                        if !qp.isLockedDispatched {
                                            MiloIconButton(icon: .CHEVRON_UP, size: 14, helpText: L("上移", "Move up")) { store.moveQueuedPrompt(conv.id, promptId: qp.id, delta: -1) }
                                            MiloIconButton(icon: .CHEVRON_DOWN, size: 14, helpText: L("下移", "Move down")) { store.moveQueuedPrompt(conv.id, promptId: qp.id, delta: 1) }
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
                Text(forwardMerged ? L("合并转发聊天记录", "Merge & Forward History") : L("逐条转发选中消息", "Forward Selected Messages"))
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
                            .background(checked ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
            }

            TextField(L("附言（可选）…", "Add a note (optional)…"), text: $forwardNote)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.base))
                .padding(10)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))

            HStack {
                Spacer()
                Button(L("取消", "Cancel")) { showForwardSheet = false }
                    .buttonStyle(.miloPlain)
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                Button(L("确认转发", "Forward")) {
                    let count = store.forwardBotBubbles(
                        sourceConversationId: conv.id,
                        bubbleIds: Array(selectedBubbleIds),
                        targetConversationIds: Array(forwardTargets),
                        merged: forwardMerged,
                        leaveMessage: forwardNote
                    )
                    if count > 0 { store.showToast(L("已转发到 \(count) 个会话", "Forwarded to \(count) chat\(count == 1 ? "" : "s")")) }
                    showForwardSheet = false
                    multiSelectMode = false
                    selectedBubbleIds.removeAll()
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 16)
                .frame(height: 36)
                .background(palette.textPrimary.opacity(canForward ? 1 : 0.35), in: RoundedRectangle(cornerRadius: 10, style: .circular))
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
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                    }
                }
            }
        }
        .padding(20)
        .frame(width: 500, height: 420)
        .foregroundStyle(palette.textPrimary)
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

// MARK: - Memoized Bot Message Feed (Equatable + per-bubble CoW row cache)

private func fastBotLineCount(_ text: String) -> Int {
    guard !text.isEmpty else { return 1 }
    var lines = 1
    for byte in text.utf8 where byte == 0x0A {
        lines &+= 1
    }
    return lines
}

@MainActor
private final class BotRowItemMemoCache {
    struct ContextKey: Equatable {
        let showTimeDivider: Bool
        let timeLabel: String
        let isLatestUserBubble: Bool
        let isRunningTail: Bool
        let convId: String
        let convKind: BotConvKind
        let activeSideChatId: String?
        let senderName: String
        let speaker: BotContact?
        let miniProgramsCount: Int
        let isJumpHighlighted: Bool
        let multiSelectMode: Bool
        let isSelected: Bool
        let codeWordWrap: Bool
        let fontScale: ChatFontScale
        let isDark: Bool
        let accentHex: String
        let userBubbleHex: String
        let languageRaw: String
        let isFirstIndex: Bool
    }

    struct Entry {
        let bubble: BotChatBubble
        let ctx: ContextKey
        let item: MiloVirtualRowItem
    }

    var cachedScopeKey: String = ""
    var entries: [String: Entry] = [:]

    func resetIfScopeChanged(_ scopeKey: String) {
        if cachedScopeKey != scopeKey {
            cachedScopeKey = scopeKey
            entries.removeAll(keepingCapacity: true)
        }
    }

    func pruneIfNeeded(liveIds: Set<String>) {
        if entries.count > liveIds.count + 32 {
            entries = entries.filter { liveIds.contains($0.key) }
        }
    }
}

private struct BotMessageFeedView: View, Equatable {
    let palette: MiloPalette
    let convId: String
    let convKind: BotConvKind
    let convTitle: String
    let convBotId: String
    let convMemberBotIds: [String]
    let convActiveSideChatId: String?
    let convRunState: BotRunState
    let scopeKey: String
    let messages: [BotChatBubble]
    let bots: [BotContact]
    let miniPrograms: [MiniProgramItem]
    let activeJumpBubbleId: String?
    let pendingJump: String?
    let multiSelectMode: Bool
    let selectedBubbleIds: Set<String>
    let codeWordWrap: Bool
    let fontScale: ChatFontScale
    let languageRaw: String
    let scrollToBottomTrigger: Int
    let jumpRequest: MiloVirtualScrollJump?

    let onToggleSelect: (String) -> Void
    let onOpenProfile: (String) -> Void
    let onCopyText: (BotChatBubble) -> Void
    let onCopyCode: (String) -> Void
    let onReplyQuote: (BotChatBubble, String) -> Void
    let onJumpToBubble: (String) -> Void
    let onForwardSingle: (String) -> Void
    let onDistillToMemory: (String) -> Void
    let onEnterMultiSelect: (String) -> Void
    let onDeleteBubble: (String) -> Void
    let onResendFailed: (String) -> Void
    let onRetryReply: (String) -> Void
    let onToggleProcess: (String) -> Void
    let onToggleReaction: (BotChatBubble, String) -> Void
    let onResolveApproval: (String, Bool) -> Void
    let onAnswerQuestion: (String, String) -> Void
    let onResolveTakeover: (String) -> Void
    let onDismissTakeover: (String) -> Void
    let onOpenBrowserTakeover: (String, String, BotTakeoverCard) -> Void
    let onQuoteDiffFollowUp: (String, String, BotRunDiffCard) -> Void
    let onQuoteDiffFile: (String, String, BotDiffFile) -> Void
    let onOpenAttachment: ([ComposerAttachment], ComposerAttachment) -> Void
    let onOpenMiniProgram: (MiniProgramItem) -> Void
    let onOpenForwardRecord: (BotForwardRecord) -> Void
    let onPickQuickPrompt: (String) -> Void
    let onHandlePendingJump: (String, Bool) -> Void

    @State private var rowMemoCache = BotRowItemMemoCache()

    nonisolated static func == (lhs: BotMessageFeedView, rhs: BotMessageFeedView) -> Bool {
        lhs.palette == rhs.palette
            && lhs.convId == rhs.convId
            && lhs.convKind == rhs.convKind
            && lhs.convTitle == rhs.convTitle
            && lhs.convBotId == rhs.convBotId
            && lhs.convMemberBotIds == rhs.convMemberBotIds
            && lhs.convActiveSideChatId == rhs.convActiveSideChatId
            && lhs.convRunState == rhs.convRunState
            && lhs.scopeKey == rhs.scopeKey
            && lhs.messages == rhs.messages
            && lhs.bots == rhs.bots
            && lhs.miniPrograms == rhs.miniPrograms
            && lhs.activeJumpBubbleId == rhs.activeJumpBubbleId
            && lhs.pendingJump == rhs.pendingJump
            && lhs.multiSelectMode == rhs.multiSelectMode
            && lhs.selectedBubbleIds == rhs.selectedBubbleIds
            && lhs.codeWordWrap == rhs.codeWordWrap
            && lhs.fontScale == rhs.fontScale
            && lhs.languageRaw == rhs.languageRaw
            && lhs.scrollToBottomTrigger == rhs.scrollToBottomTrigger
            && lhs.jumpRequest == rhs.jumpRequest
    }

    private func combineBotBubble(_ bubble: BotChatBubble, into hasher: inout Hasher) {
        hasher.combine(bubble.id)
        hasher.combine(bubble.isFromUser)
        hasher.combine(bubble.text)
        hasher.combine(bubble.timestamp)
        hasher.combine(bubble.miniProgramTag)
        hasher.combine(bubble.speakerBotId)
        hasher.combine(bubble.engineBadge)
        hasher.combine(bubble.proactiveKind)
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
            hasher.combine(step.status)
            hasher.combine(step.durationMs)
            hasher.combine(step.target)
            hasher.combine(step.toolKind)
            hasher.combine(step.toolName)
            hasher.combine(step.argsSummary.count)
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
        let lineCount = fastBotLineCount(bubble.text)
        let proseLines = max(lineCount, (bubble.text.utf8.count / 64) + 1)
        let dividerH: CGFloat = showTimeDivider ? 28 : 0
        let cardH: CGFloat = (bubble.approvalCard != nil || bubble.questionCard != nil || bubble.runDiffCard != nil || bubble.takeoverCard != nil || bubble.forwardRecord != nil) ? 140 : 0
        let attachH: CGFloat = bubble.attachments.isEmpty ? 0 : CGFloat(min(bubble.attachments.count, 3)) * 148
        let hasVisibleSteps = !MiloProcessTraceHelper.visibleSteps(bubble.processSteps).isEmpty
        let procH: CGFloat = bubble.isProcessExpanded ? 160 : (hasVisibleSteps ? 40 : 0)
        return min(1800, max(68, 72 + dividerH + cardH + attachH + procH + CGFloat(proseLines) * 22))
    }

    private func buildItems(botsById: [String: BotContact]) -> [MiloVirtualRowItem] {
        rowMemoCache.resetIfScopeChanged(scopeKey)
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let lastUserBubbleId = messages.last(where: { $0.isFromUser && !$0.isContextResetMarker })?.id
        let lastIndex = messages.count - 1
        let defaultSpeaker = botsById[convBotId]

        var items: [MiloVirtualRowItem] = []
        items.reserveCapacity(messages.count)

        for index in messages.indices {
            let bubble = messages[index]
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
            let speaker = bubble.speakerBotId.flatMap { botsById[$0] } ?? defaultSpeaker
            let senderName = bubble.isFromUser ? "我" : (speaker?.name ?? "助手")
            let isJumpHighlighted = activeJumpBubbleId == bubble.id || pendingJump == bubble.id
            let isSelected = selectedBubbleIds.contains(bubble.id)
            let isLatestUserBubble = bubble.isFromUser && bubble.id == lastUserBubbleId
            let isRunningTail = convRunState == .RUNNING && index == lastIndex

            let ctxKey = BotRowItemMemoCache.ContextKey(
                showTimeDivider: showTimeDivider,
                timeLabel: timeLabel,
                isLatestUserBubble: isLatestUserBubble,
                isRunningTail: isRunningTail,
                convId: convId,
                convKind: convKind,
                activeSideChatId: convActiveSideChatId,
                senderName: senderName,
                speaker: speaker,
                miniProgramsCount: miniPrograms.count,
                isJumpHighlighted: isJumpHighlighted,
                multiSelectMode: multiSelectMode,
                isSelected: isSelected,
                codeWordWrap: codeWordWrap,
                fontScale: fontScale,
                isDark: palette.isDark,
                accentHex: palette.accentHex,
                userBubbleHex: palette.userBubbleHex,
                languageRaw: languageRaw,
                isFirstIndex: index == 0
            )

            if let cached = rowMemoCache.entries[bubble.id],
               cached.ctx == ctxKey,
               cached.bubble == bubble {
                items.append(cached.item)
                continue
            }

            var hasher = Hasher()
            combineBotBubble(bubble, into: &hasher)
            hasher.combine(showTimeDivider)
            hasher.combine(timeLabel)
            hasher.combine(isLatestUserBubble)
            hasher.combine(convId)
            hasher.combine(convKind.rawValue)
            hasher.combine(convActiveSideChatId)
            hasher.combine(senderName)
            hasher.combine(speaker?.id)
            hasher.combine(speaker?.name)
            hasher.combine(speaker?.avatarStyle.rawValue)
            hasher.combine(speaker?.avatarColor)
            hasher.combine(speaker?.runState.rawValue)
            hasher.combine(miniPrograms.count)
            hasher.combine(isJumpHighlighted)
            hasher.combine(multiSelectMode)
            hasher.combine(isSelected)
            hasher.combine(codeWordWrap)
            hasher.combine(fontScale.rawValue)
            hasher.combine(palette.isDark)
            hasher.combine(palette.accentHex)
            hasher.combine(palette.userBubbleHex)
            hasher.combine(languageRaw)
            let revKey = hasher.finalize()

            let bid = bubble.id
            let rowView = BotBubbleRowView(
                bubble: bubble,
                convId: convId,
                convKind: convKind,
                activeSideChatId: convActiveSideChatId,
                senderName: senderName,
                speaker: speaker,
                miniPrograms: miniPrograms,
                isLatestUserBubble: isLatestUserBubble,
                isJumpHighlighted: isJumpHighlighted,
                multiSelectMode: multiSelectMode,
                isSelected: isSelected,
                codeWordWrap: codeWordWrap,
                fontScale: fontScale,
                isDark: palette.isDark,
                accentHex: palette.accentHex,
                userBubbleHex: palette.userBubbleHex,
                onToggleSelect: { onToggleSelect(bid) },
                onOpenProfile: onOpenProfile,
                onCopyText: { onCopyText(bubble) },
                onCopyCode: onCopyCode,
                onReplyQuote: { onReplyQuote(bubble, senderName) },
                onJumpToBubble: onJumpToBubble,
                onForwardSingle: { onForwardSingle(bid) },
                onDistillToMemory: { onDistillToMemory(bubble.text) },
                onEnterMultiSelect: { onEnterMultiSelect(bid) },
                onDeleteBubble: { onDeleteBubble(bid) },
                onResendFailed: { onResendFailed(bid) },
                onRetryReply: { onRetryReply(bid) },
                onToggleProcess: { onToggleProcess(bid) },
                onToggleReaction: { emoji in onToggleReaction(bubble, emoji) },
                onResolveApproval: { approve in onResolveApproval(bid, approve) },
                onAnswerQuestion: { opt in onAnswerQuestion(bid, opt) },
                onResolveTakeover: { onResolveTakeover(bid) },
                onDismissTakeover: { onDismissTakeover(bid) },
                onOpenBrowserTakeover: { tk in onOpenBrowserTakeover(bid, senderName, tk) },
                onQuoteDiffFollowUp: { diff in onQuoteDiffFollowUp(bid, senderName, diff) },
                onQuoteDiffFile: { file in onQuoteDiffFile(bid, senderName, file) },
                onOpenAttachment: { att in onOpenAttachment(bubble.attachments, att) },
                onOpenMiniProgram: onOpenMiniProgram,
                onOpenForwardRecord: onOpenForwardRecord
            )
            .equatable()

            let isFirst = (index == 0)
            let item = MiloVirtualRowItem(
                id: bid,
                revisionKey: revKey,
                estimatedHeight: estimateBotBubbleHeight(bubble, showTimeDivider: showTimeDivider),
                canRasterizeWhileScrolling: bubble.deliveryStatus != .QUEUED
                    && bubble.deliveryStatus != .REPLYING
                    && !isRunningTail
                    && bubble.attachments.isEmpty
                    && !MiloMarkdownInspector.containsInlineMedia(bubble.text)
                    && bubble.takeoverCard?.previewBase64 == nil
            ) {
                if showTimeDivider {
                    AnyView(
                        VStack(spacing: 14) {
                            Text(MiloL10n.localize(timeLabel))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                                .padding(.top, isFirst ? 4 : 8)
                            rowView
                        }
                    )
                } else {
                    AnyView(rowView)
                }
            }
            rowMemoCache.entries[bid] = BotRowItemMemoCache.Entry(bubble: bubble, ctx: ctxKey, item: item)
            items.append(item)
        }
        if rowMemoCache.entries.count > messages.count + 32 {
            rowMemoCache.pruneIfNeeded(liveIds: Set(messages.map(\.id)))
        }
        return items
    }

    var body: some View {
        let botsById: [String: BotContact] = Dictionary(uniqueKeysWithValues: bots.map { ($0.id, $0) })
        let items = buildItems(botsById: botsById)
        let streamToken: Int = {
            var h = Hasher()
            h.combine(messages.last?.id)
            h.combine(messages.last?.text.utf8.count ?? 0)
            h.combine(messages.last?.thinkingText?.utf8.count ?? 0)
            h.combine(messages.last?.activityLabel)
            h.combine(messages.last?.processSteps.count ?? 0)
            return h.finalize()
        }()

        let turnAnchors = MiloAnchoredStreamScrollMath.resolveTurnAnchorCandidates(
            items: messages.map {
                MiloAnchoredStreamScrollMath.TimelineDescriptor(
                    id: $0.id,
                    isUser: $0.isFromUser,
                    isResetMarker: $0.isContextResetMarker
                )
            },
            mode: .bot
        )

        MiloVirtualizedScrollView(
            scopeKey: scopeKey,
            items: items,
            maxContentWidth: 820,
            horizontalPadding: 24,
            topPadding: 20,
            bottomPadding: 26,
            rowSpacing: 14,
            emptyRevisionKey: convId.hashValue ^ (convTitle.hashValue << 1),
            newMessageScrollToken: messages.count,
            streamPinToken: streamToken,
            isStreamingPinEnabled: convRunState == .RUNNING && pendingJump == nil,
            streamAnchorUserRowId: turnAnchors.userId,
            streamAnchorReplyRowId: turnAnchors.replyId,
            scrollToBottomTrigger: scrollToBottomTrigger,
            showsScrollToBottomButton: true,
            jumpRequest: jumpRequest,
            headerView: Optional<@MainActor () -> EmptyView>.none,
            footerView: Optional<@MainActor () -> EmptyView>.none,
            emptyView: {
                emptyConversationWelcome(botsById: botsById)
            }
        )
        .clipped()
        .onAppear {
            if let jumpId = pendingJump {
                onHandlePendingJump(jumpId, true)
            }
        }
        .onChange(of: pendingJump) { _, jumpId in
            guard let jumpId else { return }
            onHandlePendingJump(jumpId, false)
        }
    }

    @ViewBuilder
    private func emptyConversationWelcome(botsById: [String: BotContact]) -> some View {
        let primaryBot = botsById[convBotId]
            ?? convMemberBotIds.compactMap { botsById[$0] }.first
        let convDisplayName: String = {
            if convKind == .GROUP {
                return convTitle.isEmpty ? L("团队群聊", "Team Group") : convTitle
            }
            return primaryBot?.name ?? (convTitle.isEmpty ? L("助手对话", "Bot Chat") : convTitle)
        }()
        let subtitle: String = {
            if convKind == .GROUP {
                return L("输入 @ 点名成员", "Type @ to mention a member")
            }
            if let role = primaryBot?.roleTag.trimmingCharacters(in: .whitespacesAndNewlines), !role.isEmpty {
                return role
            }
            return L("发送消息开始对话", "Send a message to start")
        }()
        let quickPrompts: [String] = convKind == .GROUP
            ? [
                L("先对齐一下当前项目进展与阻塞点", "Align on current project progress and blockers"),
                L("帮我拆分本周研发任务并给出分工建议", "Break down this week's tasks with suggested owners")
            ]
            : [
                L("先介绍一下你最擅长协助处理的工作流", "Summarize what workflows you can best help me with"),
                L("帮我梳理今天最重要的 3 件事", "Help me prioritize my top 3 tasks for today")
            ]

        VStack(spacing: 16) {
            if convKind == .GROUP {
                let members = convMemberBotIds.compactMap { botsById[$0] }
                GroupMosaicAvatarView(members: members, size: 54)
            } else if let bot = primaryBot {
                BotAvatarView(style: bot.avatarStyle, color: bot.avatarColor, size: 54)
            } else {
                MiloBrandEmblemView(size: 50, framed: true)
            }

            VStack(spacing: 6) {
                Text(convDisplayName)
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                    .lineLimit(1)
                Text(subtitle)
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textSecondary)
                    .multilineTextAlignment(.center)
                    .lineSpacing(3)
                    .frame(maxWidth: 460)
            }

            HStack(spacing: 10) {
                ForEach(quickPrompts, id: \.self) { prompt in
                    Button {
                        onPickQuickPrompt(prompt)
                    } label: {
                        Text(prompt)
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.textPrimary)
                            .lineLimit(1)
                            .padding(.horizontal, 13)
                            .frame(height: 32)
                            .background(
                                palette.isDark ? palette.bgSurface : palette.bgPrimary,
                                in: Capsule(style: .circular)
                            )
                            .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
                    }
                    .buttonStyle(.miloPlain)
                }
            }
            .padding(.top, 4)
        }
        .frame(maxWidth: 560)
        .padding(.vertical, 24)
    }
}

// MARK: - Isolated Bot Composer Dock (Keystrokes never invalidate BotWorkspaceView or BotMessageFeedView)

private struct BotComposerDockView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.controlActiveState) private var controlActiveState
    @Bindable var store: AppStore
    let conv: BotConversation
    let primaryBot: BotContact?
    let members: [BotContact]
    let host: ConnectedDevice?
    let modelConfig: SessionModelConfig
    @Binding var replyQuote: BotReplyQuote?
    @Binding var attachments: [ComposerAttachment]
    let externalFocusTrigger: Int
    let quickPromptInjectSeq: Int
    let quickPromptInjectText: String
    let onRequestNewTopic: () -> Void
    let onRequestShowQueue: () -> Void
    let onRequestShowMiniProgram: () -> Void
    let onOpenLightbox: (AttachmentLightboxRequest) -> Void
    let onSentMessage: () -> Void

    @State private var draftText = ""
    @State private var draftSyncTask: Task<Void, Never>? = nil
    @State private var syncedScopeKey = ""
    @State private var showModelPopover = false
    @State private var showPlusPopover = false
    @State private var showMentionTray = false
    @State private var botPasteCoordinator = MiloPasteKeyCoordinator()
    @State private var isBotComposerFocusedState: Bool = false
    @State private var localFocusTrigger: Int = 0
    @State private var dismissedMentionHintBubbleId: String? = nil

    private var state: AppState { store.state }

    private func scopeKey(for c: BotConversation) -> String {
        "\(c.id)|\(c.activeTopicId ?? "")|\(c.activeSideChatId ?? "")"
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

    private func flushDraft(forScope rawScope: String) {
        draftSyncTask?.cancel()
        draftSyncTask = nil
        guard !rawScope.isEmpty else { return }
        let parts = rawScope.split(separator: "|", omittingEmptySubsequences: false).map(String.init)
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
    }

    private func refreshBotPasteCoordinator(scopeKey currentKey: String) {
        let shouldMonitor = isBotComposerFocusedState && controlActiveState == .key
        botPasteCoordinator.update(active: shouldMonitor) { pasted in
            guard !pasted.isEmpty else { return }
            let next = store.currentBotScopeAttachments(scopeKey: currentKey) + pasted
            store.setBotScopeAttachments(next, scopeKey: currentKey)
            if syncedScopeKey == currentKey {
                attachments = next
            }
            store.showToast(L("已从剪贴板添加 \(pasted.count) 个附件", "Added \(pasted.count) attachment\(pasted.count == 1 ? "" : "s") from clipboard"))
        }
    }

    private func sendBotMsg(asSteer: Bool) {
        let trimmed = draftText.trimmingCharacters(in: .whitespacesAndNewlines)
        let currentKey = scopeKey(for: conv)
        let outgoingAttachments = store.currentBotScopeAttachments(scopeKey: currentKey)
        guard !trimmed.isEmpty || !outgoingAttachments.isEmpty else { return }
        if store.hasFailedAttachments(outgoingAttachments) {
            store.showToast(L("有附件上传失败，请点击重试或移除后再发送", "Some attachments failed to upload; retry or remove them before sending"))
            return
        }
        if store.hasUploadingAttachments(outgoingAttachments) {
            store.showToast(L("附件正在上传中，请等待上传完成后再发送", "Attachments are still uploading; please wait before sending"))
            return
        }
        let payload = draftText
        let shouldStageScroll = conv.runState != .RUNNING
        let sent = store.sendBotConversationMessage(conv.id, text: payload, asSteer: asSteer, attachments: outgoingAttachments, replyQuote: replyQuote)
        if sent {
            draftSyncTask?.cancel()
            draftSyncTask = nil
            draftText = ""
            store.updateBotConversationDraft(
                conv.id,
                draft: "",
                explicitTopicId: conv.activeTopicId,
                explicitSideChatId: conv.activeSideChatId,
                useExplicitScope: true
            )
            store.setBotScopeAttachments([], scopeKey: currentKey)
            if shouldStageScroll {
                onSentMessage()
            }
            attachments = []
            replyQuote = nil
            showMentionTray = false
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
        localFocusTrigger += 1
    }

    var body: some View {
        let currentKey = scopeKey(for: conv)
        let canSend = !draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachments.isEmpty
        let mentionQuery = activeMentionQuery(in: draftText)
        let showMentions = conv.kind == .GROUP && !members.isEmpty && (showMentionTray || mentionQuery != nil)
        let activeMsgs = store.activeBotMessages(conv)
        let hasActiveReplyingBubble = activeMsgs.contains { !$0.isContextResetMarker && !$0.isFromUser && $0.deliveryStatus == .REPLYING }
        let unmentionedUserBubble: BotChatBubble? = {
            guard conv.kind == .GROUP,
                  conv.discussionMode == .MENTION_ONLY,
                  conv.runState == .IDLE,
                  !members.isEmpty,
                  let last = activeMsgs.last(where: { !$0.isContextResetMarker }),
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
                    Text(conv.liveStatusText?.isEmpty == false ? MiloL10n.localize(conv.liveStatusText!) : L("队友正在思考…", "Teammates are thinking…"))
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .lineLimit(1)
                    Spacer()
                }
                .padding(.horizontal, 12)
                .frame(height: 32)
                .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 11, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 11, style: .circular).stroke(palette.border, lineWidth: 1))
            }

            if let unmentioned = unmentionedUserBubble {
                HStack(spacing: 8) {
                    Text(L("指定回应模式 · 点选队友接话：", "Mention-Only · Pick who responds:"))
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .fixedSize()
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(members) { m in
                                Button {
                                    dismissedMentionHintBubbleId = unmentioned.id
                                    store.sendBotConversationMessage(conv.id, text: "@\(m.name) \(unmentioned.text)")
                                    onSentMessage()
                                } label: {
                                    HStack(spacing: 5) {
                                        BotAvatarView(style: m.avatarStyle, color: m.avatarColor, size: 18)
                                        Text(m.name)
                                            .font(.system(size: MiloTypography.xs, weight: .medium))
                                            .foregroundStyle(palette.textPrimary)
                                    }
                                    .padding(.horizontal, 8)
                                    .frame(height: 26)
                                    .background(palette.bgElevated, in: Capsule(style: .circular))
                                    .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
                                }
                                .buttonStyle(.miloPlain)
                            }
                            Button {
                                dismissedMentionHintBubbleId = unmentioned.id
                                store.sendBotConversationMessage(conv.id, text: "@全体 \(unmentioned.text)")
                                onSentMessage()
                            } label: {
                                Text(L("@全体", "@All"))
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    .foregroundStyle(palette.accent)
                                    .padding(.horizontal, 9)
                                    .frame(height: 26)
                                    .background(palette.accentSoft, in: Capsule(style: .circular))
                            }
                            .buttonStyle(.miloPlain)
                        }
                    }
                    MiloIconButton(icon: .CLOSE, size: 13, helpText: L("关闭提示", "Dismiss")) {
                        dismissedMentionHintBubbleId = unmentioned.id
                    }
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 11, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 11, style: .circular).stroke(palette.border, lineWidth: 1))
            }

            if !conv.queuedPrompts.isEmpty {
                HStack(spacing: 8) {
                    MiloIconView(.CLOCK, size: 13)
                        .foregroundStyle(palette.accent)
                    Text(L("待执行指令队列 · \(conv.queuedPrompts.count) 条", "Queued Prompts · \(conv.queuedPrompts.count)"))
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textPrimary)
                    Spacer()
                    Button(L("立即派发下一条", "Dispatch Next")) {
                        store.dispatchNextQueuedPrompt(conv.id)
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.accent)
                    Button(L("管理", "Manage")) {
                        onRequestShowQueue()
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textSecondary)
                }
                .padding(.horizontal, 12)
                .frame(height: 32)
                .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 11, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 11, style: .circular).stroke(palette.border, lineWidth: 1))
            }

            if showMentions {
                mentionCandidateStrip(draft: draftText, query: mentionQuery)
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
                        onRequestNewTopic()
                    } label: {
                        HStack(spacing: 4) {
                            MiloIconView(.PLUS, size: 13)
                            Text(conv.kind == .GROUP ? L("新话题", "New Topic") : L("开启旁聊", "New Side Chat"))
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

                MiloDivider()

                // Lower Composer Surface
                VStack(alignment: .leading, spacing: 10) {
                    if let rq = replyQuote {
                        HStack(spacing: 8) {
                            Rectangle()
                                .fill(palette.accent)
                                .frame(width: 2.5, height: 18)
                                .clipShape(Capsule(style: .circular))
                            Text(L("回复 \(rq.senderName)：\(rq.excerpt)", "Replying to \(rq.senderName): \(rq.excerpt)"))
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
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
                    }

                    let liveBotAttachments = store.currentBotScopeAttachments(scopeKey: currentKey)
                    if !liveBotAttachments.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(liveBotAttachments) { att in
                                    MiloStagedAttachmentPillView(
                                        attachment: att,
                                        canRemove: true,
                                        onPreview: {
                                            let idx = liveBotAttachments.firstIndex(where: { $0.id == att.id }) ?? 0
                                            onOpenLightbox(AttachmentLightboxRequest(attachments: liveBotAttachments, initialIndex: idx))
                                        },
                                        onRetry: {
                                            store.retryStagedAttachmentUpload(
                                                attachmentId: att.id,
                                                sessionId: nil,
                                                viewingProjId: nil,
                                                botScopeKey: currentKey
                                            )
                                        },
                                        onRemove: {
                                            let next = store.currentBotScopeAttachments(scopeKey: currentKey).filter { $0.id != att.id }
                                            attachments = next
                                            store.setBotScopeAttachments(next, scopeKey: currentKey)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    BotIsolatedComposerField(
                        placeholder: conv.kind == .GROUP
                            ? L("发消息，或 @ 成员…", "Message group, or @…")
                            : (conv.activeSideChatId != nil
                                ? L("在旁聊中提问…", "Ask in side chat…")
                                : L("给 \(store.conversationDisplayName(conv)) 发消息…", "Message \(store.conversationDisplayName(conv))…")),
                        text: $draftText,
                        fontSize: MiloTypography.chat(state.chatFontScale),
                        focusTrigger: externalFocusTrigger &+ localFocusTrigger,
                        onFocusChanged: { isFocused in
                            isBotComposerFocusedState = isFocused
                            refreshBotPasteCoordinator(scopeKey: currentKey)
                        },
                        onSubmit: {
                            let shouldSteer = conv.runState == .RUNNING
                                && conv.kind != .GROUP
                                && state.midTurnSendMode == .STEER
                            sendBotMsg(asSteer: shouldSteer)
                        }
                    )
                    .onAppear {
                        syncedScopeKey = currentKey
                        draftText = store.currentBotDraft(conv)
                        refreshBotPasteCoordinator(scopeKey: currentKey)
                    }
                    .onChange(of: draftText) { _, newValue in
                        if syncedScopeKey == currentKey {
                            scheduleDraftSync(conv.id, text: newValue)
                        }
                    }
                    .onChange(of: currentKey) { oldScope, nextScope in
                        flushDraft(forScope: oldScope)
                        syncedScopeKey = nextScope
                        draftText = store.currentBotDraft(conv)
                        showModelPopover = false
                        showPlusPopover = false
                        showMentionTray = false
                        refreshBotPasteCoordinator(scopeKey: nextScope)
                    }
                    .onChange(of: controlActiveState) { _, _ in
                        refreshBotPasteCoordinator(scopeKey: currentKey)
                    }
                    .onChange(of: quickPromptInjectSeq) { _, _ in
                        guard !quickPromptInjectText.isEmpty else { return }
                        draftSyncTask?.cancel()
                        draftSyncTask = nil
                        draftText = quickPromptInjectText
                        store.updateBotConversationDraft(conv.id, draft: quickPromptInjectText)
                    }
                    .onDisappear {
                        flushDraft(forScope: syncedScopeKey)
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
                        .help(L("添加附件或快捷指令", "Add attachments or shortcuts"))
                        .popover(isPresented: $showPlusPopover, arrowEdge: .top) {
                            VStack(spacing: 2) {
                                MiloPopoverMenuRow(title: L("添加图片或文件…", "Add Images or Files…"), leading: {
                                    MiloIconView(.IMAGE, size: 15).foregroundStyle(palette.textSecondary)
                                }) {
                                    let targetScope = currentKey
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
                                    title: conv.kind == .GROUP ? L("新建群话题…", "New Group Topic…") : L("开启独立旁聊…", "Start Side Chat…"),
                                    leading: {
                                        MiloIconView(.PLUS, size: 15).foregroundStyle(palette.textSecondary)
                                    }
                                ) {
                                    showPlusPopover = false
                                    onRequestNewTopic()
                                }

                                if conv.kind == .GROUP {
                                    MiloPopoverMenuRow(title: L("@ 点名群成员", "@ Mention Member"), leading: {
                                        MiloIconView(.USERS, size: 15).foregroundStyle(palette.textSecondary)
                                    }) {
                                        showPlusPopover = false
                                        showMentionTray.toggle()
                                        localFocusTrigger += 1
                                    }
                                }

                                if state.miniProgramScheme != .SCHEME_2_PANEL_FIXED, let firstMp = state.miniPrograms.first {
                                    MiloPopoverMenuRow(title: L("小程序：\(MiloL10n.localize(firstMp.name))…", "Mini App: \(MiloL10n.localize(firstMp.name))…"), leading: {
                                        MiloIconView(.MINI_PROGRAM, size: 15).foregroundStyle(palette.accent)
                                    }) {
                                        showPlusPopover = false
                                        onRequestShowMiniProgram()
                                    }
                                }

                                Rectangle().fill(palette.border).frame(height: 1).padding(.vertical, 3)

                                MiloPopoverMenuRow(
                                    title: L("重置引擎上下文", "Reset Engine Context"),
                                    subtitle: "/reset",
                                    leading: {
                                        MiloIconView(.REFRESH, size: 15).foregroundStyle(palette.textSecondary)
                                    }
                                ) {
                                    showPlusPopover = false
                                    store.resetBotConversationContext(conv.id)
                                    store.showToast(L("已重置引擎上下文", "Engine context reset"))
                                }
                            }
                            .padding(6)
                            .frame(width: 232)
                            .miloPopoverChrome()
                        }

                        if conv.kind == .GROUP && !members.isEmpty {
                            Button {
                                showMentionTray.toggle()
                                localFocusTrigger += 1
                            } label: {
                                Text(L("@ 成员", "@ Mention"))
                                    .font(.system(size: MiloTypography.xs, weight: showMentionTray ? .semibold : .medium))
                                    .foregroundStyle(showMentionTray ? palette.accent : palette.textSecondary)
                                    .padding(.horizontal, 10)
                                    .frame(height: 28)
                                    .background(showMentionTray ? palette.accentSoft : palette.bgElevated, in: Capsule(style: .circular))
                            }
                            .buttonStyle(.miloPlain)
                        }

                        Spacer(minLength: 8)

                        if conv.kind != .GROUP {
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
                                .environment(\.miloPalette, palette)
                                .environment(\.miloLanguage, store.effectiveLanguage)
                            }
                        }

                        MiloIconButton(icon: .MIC, size: 15, helpText: L("语音输入（系统听写）", "Voice Input (Dictation)")) {
                            localFocusTrigger += 1
                            startSystemDictation(store: store)
                        }

                        if conv.runState == .RUNNING || conv.runState == .APPROVAL_PAUSED {
                            if conv.kind != .GROUP && canSend {
                                Button(L("引导", "Steer")) {
                                    sendBotMsg(asSteer: true)
                                }
                                .buttonStyle(.miloPlain)
                                .font(.system(size: MiloTypography.sm, weight: .semibold))
                                .foregroundStyle(palette.accent)
                                .padding(.horizontal, 12)
                                .frame(height: 32)
                                .background(palette.accentSoft, in: Capsule(style: .circular))

                                Button(L("排队", "Queue")) {
                                    sendBotMsg(asSteer: false)
                                }
                                .buttonStyle(.miloPlain)
                                .font(.system(size: MiloTypography.sm, weight: .semibold))
                                .foregroundStyle(palette.onAccent)
                                .padding(.horizontal, 12)
                                .frame(height: 32)
                                .background(palette.accent, in: Capsule(style: .circular))
                            } else if conv.kind == .GROUP && canSend {
                                Button {
                                    sendBotMsg(asSteer: false)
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
                                store.showToast(L("已停止当前运行", "Stopped current run"))
                            } label: {
                                MiloIconView(.STOP, size: 13)
                                    .foregroundStyle(palette.onDanger)
                                    .frame(width: 32, height: 32)
                                    .background(palette.danger, in: Circle())
                            }
                            .buttonStyle(.miloPlain)
                            .help(L("停止当前生成", "Stop generation"))
                        } else {
                            Button {
                                sendBotMsg(asSteer: false)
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
                    .animation(MiloMotion.quick, value: conv.runState)
                }
                .padding(.horizontal, 14)
                .padding(.top, 12)
                .padding(.bottom, 10)
                .background(palette.composerBg)
            }
            .background(palette.isDark ? Color.white.opacity(0.035) : palette.bgPrimary)
            .clipShape(RoundedRectangle(cornerRadius: MiloRadius.xl, style: .circular))
            .overlay(RoundedRectangle(cornerRadius: MiloRadius.xl, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
            .miloShadow(.floating, isDark: palette.isDark)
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
                localFocusTrigger += 1
            }
        }
    }

    @ViewBuilder
    private func mentionCandidateStrip(draft: String, query: String?) -> some View {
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
                                Text(L("@全体成员", "@All Members"))
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                            }
                            .padding(.horizontal, 10)
                            .frame(height: 28)
                            .background(palette.bgSurface, in: Capsule(style: .circular))
                            .overlay(Capsule(style: .circular).stroke(palette.borderStrong, lineWidth: 1))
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
                                Text(MiloL10n.localize(m.roleTag))
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                            }
                            .padding(.horizontal, 9)
                            .frame(height: 28)
                            .background(palette.bgSurface, in: Capsule(style: .circular))
                            .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
                .padding(.horizontal, 2)
            }
        }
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
    let onDismissTakeover: () -> Void
    let onOpenBrowserTakeover: (BotTakeoverCard) -> Void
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
                Text(MiloL10n.localize(bubble.text))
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
                        onDismissTakeover: onDismissTakeover,
                        onOpenBrowserTakeover: onOpenBrowserTakeover,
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
                                        Text(L("重新生成", "Regenerate"))
                                            .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    }
                                    .foregroundStyle(palette.warning)
                                    .padding(.horizontal, 10)
                                    .frame(height: 26)
                                    .background(palette.warningSoft, in: Capsule(style: .circular))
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
                Menu(L("表情表态", "React")) {
                    ForEach(["👍", "❤️", "🔥", "🤔", "👀"], id: \.self) { emoji in
                        Button(emoji) { onToggleReaction(emoji) }
                    }
                }
                Divider()
                Button(L("复制文本", "Copy Text"), action: onCopyText)
                Button(L("引用回复", "Quote & Reply"), action: onReplyQuote)
                Button(L("转发消息", "Forward"), action: onForwardSingle)
                if activeSideChatId != nil && !bubble.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    Button(L("记入 MEMORY.md", "Save to MEMORY.md"), action: onDistillToMemory)
                }
                Button(L("多选管理", "Select Multiple"), action: onEnterMultiSelect)
                Divider()
                Button(L("删除消息", "Delete Message"), role: .destructive, action: onDeleteBubble)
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
                                    in: RoundedRectangle(cornerRadius: 6, style: .circular)
                                )
                        }
                        .buttonStyle(.miloPlain)
                        .help(L("表情回应 \(emoji)", "React with \(emoji)"))
                    }
                }
                .padding(.trailing, 3)

                Rectangle().fill(palette.border).frame(width: 1, height: 14).padding(.trailing, 2)

                BotGhostActionBtn(icon: .COPY, helpText: L("复制文本", "Copy Text"), action: onCopyText)
                BotGhostActionBtn(icon: .REPLY, helpText: L("引用回复", "Quote & Reply"), action: onReplyQuote)
                BotGhostActionBtn(icon: .FORWARD, helpText: L("转发消息", "Forward"), action: onForwardSingle)
                if isBot && activeSideChatId != nil && !bubble.text.isEmpty {
                    BotGhostActionBtn(icon: .FILE, helpText: L("提炼到 MEMORY.md", "Distill to MEMORY.md"), action: onDistillToMemory)
                }
                BotGhostActionBtn(icon: .MULTI_SELECT, helpText: L("多选管理", "Select Multiple"), action: onEnterMultiSelect)
                BotGhostActionBtn(icon: .TRASH, helpText: L("删除消息", "Delete Message"), action: onDeleteBubble)
            }
        } else {
            Color.clear.frame(width: 26, height: 26)
        }
    }
}

private struct BotBubbleDisplayView: View, Equatable {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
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
    let onDismissTakeover: () -> Void
    let onOpenBrowserTakeover: (BotTakeoverCard) -> Void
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
                        Text(L("小程序 · \(mpTag)", "Mini App · \(matchedMp.map { localizedMiniProgramName($0) } ?? MiloL10n.localize(mpTag))"))
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.accent)
                    }
                    .padding(.horizontal, 8)
                    .frame(height: 21)
                    .background(palette.accentSoft, in: Capsule(style: .circular))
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
                            .clipShape(Capsule(style: .circular))
                        Text(L("\(rq.senderName)：\(rq.excerpt)", "\(rq.senderName): \(rq.excerpt)"))
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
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
            } else if !stripMiloRefContext(bubble.text).isEmpty {
                let cleanUserText = stripMiloRefContext(bubble.text)
                let needsOutline = MiloColorMath.bubbleNeedsContrastOutline(
                    bubbleHex: palette.userBubbleHex,
                    canvasHex: palette.bgChatHex
                )
                MarkdownContentView(
                    text: cleanUserText,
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
                .background(palette.wechatBubbleOut, in: RoundedRectangle(cornerRadius: 18, style: .circular))
                .overlay(
                    RoundedRectangle(cornerRadius: 18, style: .circular)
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
                .padding(.top, bubble.reactions.isEmpty ? 0 : 12)
                .frame(maxWidth: 600, alignment: .trailing)
            } else if !bubble.reactions.isEmpty {
                BotReactionCornerBadgeView(reactions: bubble.reactions, onToggle: onToggleReaction)
            }

            if bubble.deliveryStatus == .QUEUED || bubble.deliveryStatus == .FAILED {
                HStack(spacing: 8) {
                    if bubble.deliveryStatus == .QUEUED {
                        HStack(spacing: 4) {
                            MiloIconView(.CLOCK, size: 13)
                            Text(L("已记下，处理完这步马上看", "Noted — will handle right after this step"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                        }
                        .foregroundStyle(palette.textSecondary)
                    } else if bubble.deliveryStatus == .FAILED {
                        Button(action: onResendFailed) {
                            HStack(spacing: 4) {
                                MiloIconView(.REFRESH, size: 13)
                                Text(L("发送失败 · 点击重发", "Failed · Tap to resend"))
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                            }
                            .foregroundStyle(palette.danger)
                            .padding(.horizontal, 9)
                            .frame(height: 24)
                            .background(palette.dangerSoft, in: Capsule(style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
            } else if isLatestUserBubble {
                let receiptText: String = switch bubble.deliveryStatus {
                case .SENDING: L("发送中…", "Sending…")
                case .SENT: L("✓ 已送达", "✓ Sent")
                case .READ, .REPLIED: L("✓✓ 已读", "✓✓ Read")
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
        let visibleSteps = MiloProcessTraceHelper.visibleSteps(bubble.processSteps)
        let hasTrace = !trimmedThinking.isEmpty || !visibleSteps.isEmpty
        let bubbleAvatarMood: BotAvatarMood = BotAvatarMotionEngine.resolveMood(
            isRunning: isReplying,
            isWaiting: false,
            liveStatusText: nil,
            activityLabel: bubble.activityLabel,
            hasThinking: !trimmedThinking.isEmpty,
            hasStreamingText: isReplying && !trimmedText.isEmpty,
            hasProcessSteps: !visibleSteps.isEmpty
        )

        if let speaker {
            Button {
                onOpenProfile(speaker.id)
            } label: {
                BotAvatarView(style: speaker.avatarStyle, color: speaker.avatarColor, size: 32, mood: bubbleAvatarMood)
            }
            .buttonStyle(.miloPlain)
            .help(L("查看 \(speaker.name) 资料", "View \(speaker.name) profile"))
        }

        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 7) {
                Text(speaker?.name ?? L("助手", "Bot"))
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)

                if isReplying {
                    let bubbleEmoji = BotPresenceEmoji.resolve(
                        runState: .RUNNING,
                        liveStatusText: nil,
                        activityLabel: bubble.activityLabel,
                        hasThinking: !trimmedThinking.isEmpty,
                        hasStreamingText: !trimmedText.isEmpty,
                        hasProcessSteps: !visibleSteps.isEmpty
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

                if let proactiveBadge = localizedProactiveKindBadge(bubble.proactiveKind) {
                    HStack(spacing: 4) {
                        MiloIconView(.SPARKLE, size: 12)
                            .foregroundStyle(palette.accent)
                        Text(proactiveBadge)
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.accent)
                    }
                    .padding(.horizontal, 8)
                    .frame(height: 21)
                    .background(palette.accentSoft, in: Capsule(style: .circular))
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
                            Text(L("小程序 · \(mpTag)", "Mini App · \(matchedMp.map { localizedMiniProgramName($0) } ?? MiloL10n.localize(mpTag))"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.accent)
                        }
                        .padding(.horizontal, 8)
                        .frame(height: 21)
                        .background(palette.accentSoft, in: Capsule(style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                }

                Spacer(minLength: 8)

                Text(BotTimeFormat.formatBubbleDisplayTime(bubble))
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
                            .clipShape(Capsule(style: .circular))
                        Text(L("\(rq.senderName)：\(rq.excerpt)", "\(rq.senderName): \(rq.excerpt)"))
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textSecondary)
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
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
                    processStepsCount: visibleSteps.count,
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
                        selectionEnabled: selectionEnabled,
                        isStreaming: isReplying,
                        streamId: "bot:\(bubble.id)"
                    ) { code in
                        onCopyCode(code)
                    }
                    .equatable()

                    if isReplying {
                        HStack(spacing: 6) {
                            BotTypingDotsView(dotSize: 5, tint: palette.textMuted)
                            Text(L("正在输入…", "Typing…"))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                        }
                        .padding(.top, 2)
                    }
                }
                .padding(.horizontal, 15)
                .padding(.vertical, 12)
                .background(
                    RoundedRectangle(cornerRadius: 18, style: .circular)
                        .fill(palette.botBubbleIn)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 18, style: .circular)
                        .stroke(isJumpHighlighted ? palette.accent : Color.clear, lineWidth: isJumpHighlighted ? 1.5 : 0)
                )
                .overlay(alignment: .topTrailing) {
                    if !bubble.reactions.isEmpty {
                        BotReactionCornerBadgeView(reactions: bubble.reactions, onToggle: onToggleReaction)
                            .offset(x: 6, y: -11)
                    }
                }
                .padding(.top, bubble.reactions.isEmpty ? 0 : 12)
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
        let visibleSteps = MiloProcessTraceHelper.visibleSteps(bubble.processSteps)
        let hasThinking = !trimmedThinking.isEmpty
        let hasSteps = !visibleSteps.isEmpty
        let totalLabel = MiloL10n.localize(visibleSteps.last?.durationLabel ?? "")
        let summaryLabel: String = {
            if hasSteps && hasThinking {
                return L(
                    "已思考并执行 \(visibleSteps.count) 步\(totalLabel.isEmpty ? "" : " · \(totalLabel)")",
                    "Thought & ran \(visibleSteps.count) step\(visibleSteps.count == 1 ? "" : "s")\(totalLabel.isEmpty ? "" : " · \(totalLabel)")"
                )
            }
            if hasSteps {
                return L(
                    "已执行 \(visibleSteps.count) 步\(totalLabel.isEmpty ? "" : " · \(totalLabel)")",
                    "Ran \(visibleSteps.count) step\(visibleSteps.count == 1 ? "" : "s")\(totalLabel.isEmpty ? "" : " · \(totalLabel)")"
                )
            }
            return L("已思考过程", "Thought Process")
        }()

        VStack(alignment: .leading, spacing: 0) {
            Button(action: onToggleProcess) {
                HStack(spacing: 8) {
                    ActivityDotView(activity: visibleSteps.contains(where: { $0.isWarning }) ? .FAILED : .COMPLETED_DOT)
                    Text(summaryLabel)
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                        .foregroundStyle(bubble.isProcessExpanded ? palette.textPrimary : palette.textSecondary)
                        .lineLimit(1)
                    Spacer(minLength: 8)
                    MiloIconView(.CHEVRON_DOWN, size: 12)
                        .foregroundStyle(palette.textMuted)
                        .rotationEffect(.degrees(bubble.isProcessExpanded ? 180 : 0))
                        .animation(reduceMotion ? nil : MiloMotion.accordionSpring, value: bubble.isProcessExpanded)
                }
                .padding(.horizontal, 12)
                .frame(maxWidth: .infinity, minHeight: 34, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.miloPlain)

            let botTraceRev = MiloProcessTraceHelper.accordionContentRevision(
                steps: visibleSteps,
                thinkingCharCount: trimmedThinking.utf8.count,
                isLive: bubble.deliveryStatus == .REPLYING
            )
            MiloAccordionReveal(isExpanded: bubble.isProcessExpanded, contentRevision: botTraceRev) {
                VStack(alignment: .leading, spacing: 0) {
                    Rectangle()
                        .fill(palette.border)
                        .frame(height: 1)
                        .padding(.horizontal, 12)

                    VStack(alignment: .leading, spacing: 10) {
                        if hasThinking {
                            VStack(alignment: .leading, spacing: 4) {
                                if hasSteps {
                                    Text(L("思考过程", "Thinking Process"))
                                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                                        .foregroundStyle(palette.textMuted)
                                }
                                let isReplying = bubble.deliveryStatus == .REPLYING
                                let botThinkKey = "bot-think:\(bubble.id)"
                                let useBotThinkInk = isReplying || MiloStreamingInkRegistry.shared.hasActiveWaves(for: botThinkKey)
                                Group {
                                    if useBotThinkInk {
                                        let thinkAttr: AttributedString = {
                                            var a = AttributedString(trimmedThinking)
                                            a.font = .system(size: MiloTypography.xs)
                                            a.foregroundColor = palette.textSecondary
                                            return a
                                        }()
                                        MiloStreamingInkTextView(
                                            attributed: thinkAttr,
                                            plainText: trimmedThinking,
                                            baseColor: palette.textSecondary,
                                            lineSpacing: 4,
                                            lineLimit: 16,
                                            fillMaxWidth: true,
                                            selectionEnabled: !isReplying && selectionEnabled,
                                            streamKey: botThinkKey
                                        )
                                    } else {
                                        Text(trimmedThinking)
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textSecondary)
                                            .lineSpacing(4)
                                            .lineLimit(16)
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                    }
                                }
                                .padding(.leading, 10.5)
                                .overlay(alignment: .leading) {
                                    RoundedRectangle(cornerRadius: 1.5, style: .circular)
                                        .fill(palette.borderStrong)
                                        .frame(width: 2.5)
                                }
                            }
                        }
                        if hasSteps {
                            VStack(alignment: .leading, spacing: 6) {
                                ForEach(Array(visibleSteps.enumerated()), id: \.element.id) { idx, st in
                                    MiloToolTimelineStepRow(
                                        step: st,
                                        isLast: idx == visibleSteps.count - 1,
                                        isLiveGroup: false,
                                        parentIsStreaming: false,
                                        isFatalError: false,
                                        nowMs: 0,
                                        selectionEnabled: selectionEnabled
                                    )
                                }
                            }
                        }
                        if hasSteps || hasThinking {
                            MiloExecutionLogPopoverButton(steps: visibleSteps, thinkingText: trimmedThinking)
                                .padding(.leading, hasSteps ? 22 : 11)
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                }
            }
        }
        .frame(maxWidth: 620, alignment: .leading)
        .background(
            palette.isDark ? palette.bgElevated.opacity(0.65) : palette.bgPrimary,
            in: RoundedRectangle(cornerRadius: 12, style: .circular)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .circular)
                .stroke(palette.border, lineWidth: 1)
        )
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
                Text(L("查看全部 \(fw.lines.count) 条聊天记录 ▸", "View all \(fw.lines.count) messages ▸"))
                    .font(.system(size: MiloTypography.xs, weight: .medium))
                    .foregroundStyle(palette.textMuted)
                    .padding(.top, 2)
            }
            .padding(14)
            .frame(maxWidth: 460, alignment: .leading)
            .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 14, style: .circular))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .circular).stroke(palette.border, lineWidth: 1))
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
                Text("\(MiloL10n.localize(app.riskLabel)) · \(app.hostName)")
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(app.decision == .PENDING ? palette.warning : (app.decision == .APPROVED ? palette.accent : palette.danger))
                Spacer()
            }

            Text(MiloL10n.localize(app.title))
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            Text(app.commandPreview)
                .font(.system(size: MiloTypography.sm, design: .monospaced))
                .foregroundStyle(palette.codeText)
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(palette.codeBg, in: RoundedRectangle(cornerRadius: 9, style: .circular))

            if app.decision == .PENDING {
                HStack(spacing: 8) {
                    Button(L("批准执行", "Approve")) { onResolveApproval(true) }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.bgSurface)
                        .padding(.horizontal, 14)
                        .frame(height: 32)
                        .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 8, style: .circular))

                    Button(L("驳回", "Reject")) { onResolveApproval(false) }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.danger)
                        .padding(.horizontal, 14)
                        .frame(height: 32)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
                }
            } else {
                Text(app.decision == .APPROVED ? L("已批准执行", "Approved") : L("已驳回", "Rejected"))
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .foregroundStyle(app.decision == .APPROVED ? palette.accent : palette.danger)
            }
        }
        .padding(15)
        .frame(maxWidth: 580, alignment: .leading)
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 15, style: .circular))
        .overlay(RoundedRectangle(cornerRadius: 15, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
    }

    @ViewBuilder
    private func questionCardView(_ qc: BotQuestionCard) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 7) {
                Circle().fill(palette.accent).frame(width: 8, height: 8)
                Text(L("需要你的确认", "Needs Your Input"))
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
                        .background(chosen ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 9, style: .circular).stroke(chosen ? palette.accent : palette.border, lineWidth: 1))
                        .opacity(locked && !chosen ? 0.55 : 1)
                    }
                    .buttonStyle(.miloPlain)
                    .disabled(locked)
                }
            }
        }
        .padding(15)
        .frame(maxWidth: 540, alignment: .leading)
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 15, style: .circular))
        .overlay(RoundedRectangle(cornerRadius: 15, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
    }

    @ViewBuilder
    private func takeoverCardView(_ tk: BotTakeoverCard) -> some View {
        let isBrowser = (tk.kind?.uppercased() == "BROWSER")
            || !(tk.sessionId ?? "").isEmpty
            || !(tk.pageUrl ?? "").isEmpty
            || !(tk.previewBase64 ?? "").isEmpty
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 7) {
                Circle().fill(tk.isResolved ? palette.accent : (isBrowser ? palette.accent : palette.danger)).frame(width: 8, height: 8)
                Text(tk.isResolved ? L("人工接管已完成 · \(tk.hostName)", "Takeover Complete · \(tk.hostName)") : L("需要人工接管 · \(tk.hostName)", "Manual Takeover Required · \(tk.hostName)"))
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(tk.isResolved ? palette.accent : (isBrowser ? palette.accent : palette.danger))
                Spacer()
                if !tk.isResolved {
                    Button(action: onDismissTakeover) {
                        MiloIconView(.CLOSE, size: 13)
                            .foregroundStyle(palette.textMuted)
                            .frame(width: 24, height: 24)
                    }
                    .buttonStyle(.miloPlain)
                    .help(L("关闭卡片", "Dismiss card"))
                }
            }
            Text(MiloL10n.localize(tk.title))
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.textPrimary)
            if let pageUrl = tk.pageUrl, !pageUrl.isEmpty {
                Text(tk.pageTitle.flatMap { $0.isEmpty ? nil : "\($0) · \(pageUrl)" } ?? pageUrl)
                    .font(.system(size: MiloTypography.xs, design: .monospaced))
                    .foregroundStyle(palette.textMuted)
                    .lineLimit(1)
            }
            Text(MiloL10n.localize(tk.detail))
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textSecondary)
            if let b64 = tk.previewBase64, !b64.isEmpty,
               let raw = Data(base64Encoded: b64, options: .ignoreUnknownCharacters),
               let nsImg = NSImage(data: raw) {
                if isBrowser && !tk.isResolved {
                    Button {
                        onOpenBrowserTakeover(tk)
                    } label: {
                        ZStack(alignment: .bottomTrailing) {
                            Image(nsImage: nsImg)
                                .resizable()
                                .scaledToFit()
                                .frame(maxWidth: 520, maxHeight: 280)
                                .clipShape(RoundedRectangle(cornerRadius: 10, style: .circular))
                                .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
                            HStack(spacing: 5) {
                                MiloIconView(.GLOBE, size: 13)
                                Text(L("点击实时操控 ↗", "Open Live Browser ↗"))
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                            }
                            .foregroundStyle(.white)
                            .padding(.horizontal, 11)
                            .padding(.vertical, 6)
                            .background(Color.black.opacity(0.75), in: Capsule(style: .circular))
                            .padding(10)
                        }
                    }
                    .buttonStyle(.miloPlain)
                } else {
                    Image(nsImage: nsImg)
                        .resizable()
                        .scaledToFit()
                        .frame(maxWidth: 520, maxHeight: 280)
                        .clipShape(RoundedRectangle(cornerRadius: 10, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
                }
            }

            if !tk.isResolved {
                HStack(spacing: 10) {
                    if isBrowser {
                        Button {
                            onOpenBrowserTakeover(tk)
                        } label: {
                            HStack(spacing: 6) {
                                MiloIconView(.GLOBE, size: 14)
                                Text(L("接管实时网页", "Take Over Live Page"))
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                            }
                            .foregroundStyle(palette.onAccent)
                            .padding(.horizontal, 14)
                            .frame(height: 34)
                            .background(palette.accent, in: RoundedRectangle(cornerRadius: 9, style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                    }

                    Button(action: onResolveTakeover) {
                        Text(L("已完成，交回 Bot", "Done, hand back to Bot"))
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                            .foregroundStyle(isBrowser ? palette.textPrimary : palette.onDanger)
                            .padding(.horizontal, 14)
                            .frame(height: 34)
                            .background(isBrowser ? palette.bgElevated : palette.danger, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                            .overlay(
                                RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                                    .stroke(isBrowser ? palette.borderStrong : Color.clear, lineWidth: 1)
                            )
                    }
                    .buttonStyle(.miloPlain)
                }
            }
        }
        .padding(15)
        .frame(maxWidth: 560, alignment: .leading)
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 15, style: .circular))
        .overlay(RoundedRectangle(cornerRadius: 15, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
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
                            .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
                            .foregroundStyle(palette.success)
                        Text("-\(f.deletions)")
                            .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
                            .foregroundStyle(palette.danger)
                        Button {
                            onQuoteDiffFile(f)
                        } label: {
                            Text(L("引用此文件", "Quote File"))
                                .font(.system(size: MiloTypography.xs, weight: .medium))
                                .foregroundStyle(palette.textSecondary)
                                .padding(.horizontal, 8)
                                .frame(height: 22)
                                .background(palette.bgElevated, in: Capsule(style: .circular))
                                .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
                        }
                        .buttonStyle(.miloPlain)
                    }

                    VStack(alignment: .leading, spacing: 2) {
                        let snippetLines = f.diffSnippet.components(separatedBy: "\n")
                        ForEach(Array(snippetLines.enumerated()), id: \.offset) { _, rawLine in
                            let lineColor: Color = if rawLine.hasPrefix("@@") {
                                palette.diffHunk
                            } else if rawLine.hasPrefix("+") {
                                palette.diffAdded
                            } else if rawLine.hasPrefix("-") {
                                palette.diffRemoved
                            } else {
                                palette.codeText
                            }
                            let lineBg: Color = if rawLine.hasPrefix("+") {
                                palette.successSoft
                            } else if rawLine.hasPrefix("-") {
                                palette.dangerSoft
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
                    .background(palette.codeBg, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                }
            }

            Button {
                onQuoteDiffFollowUp(diff)
            } label: {
                HStack(spacing: 5) {
                    MiloIconView(.REPLY, size: 13)
                    Text(L("引用此改动追问", "Quote & Ask About Diff"))
                        .font(.system(size: MiloTypography.xs, weight: .medium))
                }
                .foregroundStyle(palette.textSecondary)
                .padding(.horizontal, 10)
                .frame(height: 28)
                .background(palette.bgElevated, in: Capsule(style: .circular))
                .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
            }
            .buttonStyle(.miloPlain)
        }
        .padding(15)
        .frame(maxWidth: 620, alignment: .leading)
        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 15, style: .circular))
        .overlay(RoundedRectangle(cornerRadius: 15, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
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
                .background(hovering ? palette.bgHover : Color.clear, in: RoundedRectangle(cornerRadius: 6, style: .circular))
                .contentShape(RoundedRectangle(cornerRadius: 6, style: .circular))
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
    @Environment(\.controlActiveState) private var controlActiveState
    let color: Color

    var body: some View {
        let isPaused = reduceMotion || controlActiveState == .inactive
        TimelineView(.animation(minimumInterval: nil, paused: isPaused)) { context in
            let t = isPaused ? 0.0 : context.date.timeIntervalSinceReferenceDate
            let alpha = isPaused ? 0.9 : (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 3.4)))
            Circle()
                .fill(color.opacity(alpha))
                .frame(width: 6, height: 6)
        }
    }
}

private struct BotTypingDotsView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.controlActiveState) private var controlActiveState
    var dotSize: CGFloat = 6
    var tint: Color

    var body: some View {
        let isPaused = reduceMotion || controlActiveState == .inactive
        TimelineView(.animation(minimumInterval: nil, paused: isPaused)) { context in
            let t = isPaused ? 0.0 : context.date.timeIntervalSinceReferenceDate
            HStack(spacing: max(4, dotSize * 0.65)) {
                ForEach(0..<3, id: \.self) { idx in
                    let phase = t * 5.2 - Double(idx) * 0.72
                    let wave = isPaused ? 0.5 : max(0.0, sin(phase))
                    let opacity = 0.34 + 0.62 * wave
                    let offsetY = isPaused ? 0.0 : -wave * 3.0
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
                    RoundedRectangle(cornerRadius: 18, style: .circular)
                        .fill(palette.botBubbleIn)
                )
                .opacity(elapsedSec < 0.22 && !reduceMotion ? 0.65 : 1.0)
            } else {
                // Stage C: Humanized single-line live activity capsule (tappable when trace exists)
                let primaryLabel: String = {
                    if !cleanAct.isEmpty { return MiloL10n.localize(cleanAct) }
                    if !snippet.isEmpty { return L("正在想 · \(snippet)", "Thinking · \(snippet)") }
                    if processStepsCount > 0 { return L("正在处理第 \(processStepsCount) 步…", "Working on step \(processStepsCount)…") }
                    return L("正在梳理思路…", "Organizing thoughts…")
                }()
                let timerText = elapsedSec >= 1.5 ? String(format: "%.1fs", elapsedSec) : ""

                Button {
                    if canExpandTrace { onToggleTrace() }
                } label: {
                    HStack(spacing: 9) {
                        BotTypingDotsView(dotSize: 5.5, tint: palette.accent)
                        MiloShimmerTitle(
                            text: primaryLabel,
                            isShimmering: true,
                            fontSize: MiloTypography.sm,
                            fontWeight: .medium
                        )
                        if !timerText.isEmpty {
                            Text(timerText)
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(palette.textMuted)
                                .monospacedDigit()
                        }
                        if canExpandTrace {
                            MiloIconView(.CHEVRON_DOWN, size: 13)
                                .foregroundStyle(palette.textMuted)
                                .rotationEffect(.degrees(isExpanded ? 180 : 0))
                                .animation(reduceMotion ? nil : MiloMotion.accordionSpring, value: isExpanded)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(
                        RoundedRectangle(cornerRadius: 18, style: .circular)
                            .fill(palette.botBubbleIn)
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
        if s.contains("正在输入") || s.contains("回复") || s.contains("typing") || s.contains("reply") { return "⌨️" }
        if s == "已读" || s.contains("已读") || s == "seen" { return "👀" }
        if s.contains("长期记忆") || s.contains("画像") || s.contains("memory") { return "🗂️" }
        if s.contains("技能") || s.contains("扩展工具") || s.contains("mcp") || s.contains("skill") { return "🧩" }
        if s.contains("盲审") || s.contains("辩论") || s.contains("blind") || s.contains("debate") { return "⚖️" }
        if s.contains("协作") || s.contains("队友") || s.contains("协同") || s.contains("collab") { return "🤝" }
        if s.contains("浏览器") || s.contains("browser") { return "🖥️" }
        if s.contains("配图") || s.contains("生成图") || s.contains("image") { return "🎨" }
        if s.contains("回滚") || s.contains("快照") || s.contains("rollback") || s.contains("snapshot") { return "⏪" }
        if s.contains("定时") || s.contains("例程") || s.contains("schedule") { return "⏰" }
        if s.contains("本机") || s.contains("日历") || s.contains("备忘") || s.contains("calendar") { return "📅" }
        if s.contains("查资料") || s.contains("联网") || s.contains("网页") || s.contains("web") || s.contains("brows") { return "🌐" }
        if s.contains("测试") || s.contains("test") { return "🧪" }
        if s.contains("构建") || s.contains("编译") || s.contains("打包") || s.contains("build") { return "⚙️" }
        if s.contains("变更") || s.contains("git") || s.contains("diff") { return "🔀" }
        if s.contains("修改") || s.contains("编辑") || s.contains("写入") || s.contains("edit") || s.contains("write") { return "✍️" }
        if s.contains("翻看") || s.contains("读取") || s.contains("查看") || s.contains("read") { return "📖" }
        if s.contains("检索") || s.contains("搜索") || s.contains("查找") || s.contains("search") { return "🔍" }
        if s.contains("执行命令") || s.contains("终端") || s.contains("shell") || s.contains("命令") || s.contains("command") { return "⚡" }
        if s.contains("拆解") || s.contains("派单") || s.contains("工单") || s.contains("协调") || s.contains("汇总") || s.contains("dispatch") { return "🤝" }
        if s.contains("等待") || s.contains("确认") || s.contains("await") || s.contains("wait") { return "✋" }
        if s.contains("思考") || s.contains("梳理") || s.contains("分析") || s.contains("规划") || s.contains("think") || s.contains("analyz") || s.contains("plan") { return "🤔" }
        if s.contains("推进") || s.contains("处理") || s.contains("working") { return "⚡" }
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
                        Capsule(style: .circular)
                            .fill(g.hasUser ? palette.accentSoft : palette.bgSurface)
                            .miloShadow(.subtle, isDark: palette.isDark)
                    )
                    .overlay(
                        Capsule(style: .circular).stroke(g.hasUser ? palette.accent.opacity(0.65) : palette.borderStrong, lineWidth: 1)
                    )
                }
                .buttonStyle(.miloPlain)
                .help(L("点按切换 \(g.emoji) 回应", "Tap to toggle \(g.emoji) reaction"))
            }
        }
        .scaleEffect(appeared || reduceMotion ? 1.0 : 0.55)
        .opacity(appeared || reduceMotion ? 1.0 : 0.0)
        .onAppear {
            if !reduceMotion {
                withAnimation(MiloMotion.reactionPop) {
                    appeared = true
                }
            } else {
                appeared = true
            }
        }
    }
}

private struct BotIsolatedComposerField: View {
    @Environment(\.miloPalette) private var palette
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
            .foregroundStyle(palette.textPrimary)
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

private struct DesktopBrowserTakeoverContext: Identifiable, Equatable {
    let id: String
    let conversationId: String
    let bubbleId: String
    let sessionId: String
    let botName: String
    let title: String
    let initialUrl: String
    let previewBase64: String?
}

private final class DesktopBrowserFrameDecodePipeline: @unchecked Sendable {
    struct UncheckedCGImage: @unchecked Sendable {
        let image: CGImage?
    }

    private let lock = NSLock()
    private var latestEvent: WireBrowserFrameEvent? = nil
    private var workerRunning = false
    private let queue = DispatchQueue(label: "com.milo.desktop.browser.decode", qos: .userInteractive)

    func enqueue(_ ev: WireBrowserFrameEvent, onDecoded: @escaping @Sendable (WireBrowserFrameEvent, CGImage?) -> Void) {
        let shouldStart: Bool = lock.withLock {
            var merged = ev
            if let prev = latestEvent {
                if merged.pageUrl.isEmpty && !prev.pageUrl.isEmpty {
                    merged.pageUrl = prev.pageUrl
                }
                if merged.pageTitle.isEmpty && !prev.pageTitle.isEmpty {
                    merged.pageTitle = prev.pageTitle
                }
                if merged.rawJpegData == nil && merged.data == nil {
                    merged.rawJpegData = prev.rawJpegData
                    merged.data = prev.data
                }
            }
            latestEvent = merged
            if workerRunning { return false }
            workerRunning = true
            return true
        }
        guard shouldStart else { return }
        queue.async { [weak self] in
            while true {
                guard let self else { return }
                let nextOpt: WireBrowserFrameEvent? = self.lock.withLock {
                    if let item = self.latestEvent {
                        self.latestEvent = nil
                        return item
                    }
                    self.workerRunning = false
                    return nil
                }
                guard let item = nextOpt else { break }
                let rawData: Data?
                if let bin = item.rawJpegData, !bin.isEmpty {
                    rawData = bin
                } else if let b64 = item.data, !b64.isEmpty {
                    rawData = Data(base64Encoded: b64, options: .ignoreUnknownCharacters)
                } else {
                    rawData = nil
                }
                let cg = rawData.flatMap(Self.decodeEagerCGImage(from:))
                let box = UncheckedCGImage(image: cg)
                onDecoded(item, box.image)
            }
        }
    }

    nonisolated static func decodeEagerCGImage(from data: Data) -> CGImage? {
        guard !data.isEmpty,
              let src = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let opts: [CFString: Any] = [
            kCGImageSourceShouldCache: true,
            kCGImageSourceShouldCacheImmediately: true
        ]
        guard let img = CGImageSourceCreateImageAtIndex(src, 0, opts as CFDictionary) else { return nil }
        let w = img.width
        let h = img.height
        guard w > 0, h > 0, w <= 2560, h <= 2560 else { return img }
        let info = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue
        guard let ctx = CGContext(
            data: nil,
            width: w,
            height: h,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: info
        ) else { return img }
        ctx.interpolationQuality = .none
        ctx.draw(img, in: CGRect(x: 0, y: 0, width: w, height: h))
        return ctx.makeImage() ?? img
    }
}

private final class DesktopBrowserScrollCoalescer {
    private var pendingDx: Double = 0
    private var pendingDy: Double = 0
    private var lastX: Double = 0.5
    private var lastY: Double = 0.5
    private var lastFlushNs: UInt64 = 0
    private var flushTask: Task<Void, Never>? = nil

    @MainActor
    func push(sessionId: String, nx: Double, ny: Double, dxCss: Double, dyCss: Double) {
        guard abs(dxCss) > 0.05 || abs(dyCss) > 0.05 else { return }
        let minCadenceNs: UInt64 = 8_000_000 // 120Hz ProMotion frame cadence
        let nowNs = DispatchTime.now().uptimeNanoseconds
        if flushTask == nil && pendingDx == 0 && pendingDy == 0 && (lastFlushNs == 0 || nowNs &- lastFlushNs >= minCadenceNs) {
            lastFlushNs = nowNs
            Task {
                _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(
                    sessionId: sessionId,
                    action: "scroll",
                    x: nx,
                    y: ny,
                    deltaX: dxCss,
                    deltaY: dyCss,
                    fireAndForget: true
                )
            }
            return
        }
        lastX = nx
        lastY = ny
        pendingDx += dxCss
        pendingDy += dyCss
        guard flushTask == nil else { return }
        let elapsed = nowNs >= lastFlushNs ? (nowNs &- lastFlushNs) : minCadenceNs
        let waitNs = elapsed >= minCadenceNs ? 1_000_000 : (minCadenceNs &- elapsed)
        flushTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: waitNs)
            guard let self, !Task.isCancelled else { return }
            self.flushTask = nil
            let dx = self.pendingDx
            let dy = self.pendingDy
            let fx = self.lastX
            let fy = self.lastY
            self.pendingDx = 0
            self.pendingDy = 0
            guard abs(dx) > 0.05 || abs(dy) > 0.05 else { return }
            self.lastFlushNs = DispatchTime.now().uptimeNanoseconds
            Task {
                _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(
                    sessionId: sessionId,
                    action: "scroll",
                    x: fx,
                    y: fy,
                    deltaX: dx,
                    deltaY: dy,
                    fireAndForget: true
                )
            }
        }
    }

    func cancel() {
        flushTask?.cancel()
        flushTask = nil
    }
}

private struct DesktopBrowserWheelOverlay: NSViewRepresentable {
    let viewportWidth: Double
    let viewportHeight: Double
    let onScroll: (Double, Double, Double, Double) -> Void

    final class WheelNSView: NSView {
        var viewportWidth: Double = 390
        var viewportHeight: Double = 780
        var onScroll: ((Double, Double, Double, Double) -> Void)?

        override func hitTest(_ point: NSPoint) -> NSView? {
            // Pass left-clicks/drags down to SwiftUI gesture layer while still receiving scrollWheel via responder chain
            return nil
        }
    }

    final class Coordinator {
        var monitor: Any?
        weak var hostView: WheelNSView?
        deinit {
            if let monitor {
                NSEvent.removeMonitor(monitor)
            }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeNSView(context: Context) -> WheelNSView {
        let v = WheelNSView()
        v.viewportWidth = viewportWidth
        v.viewportHeight = viewportHeight
        v.onScroll = onScroll
        context.coordinator.hostView = v
        context.coordinator.monitor = NSEvent.addLocalMonitorForEvents(matching: .scrollWheel) { [weak v] event in
            guard let v, let win = v.window, event.window === win else { return event }
            let localPt = v.convert(event.locationInWindow, from: nil)
            guard v.bounds.width > 1, v.bounds.height > 1, v.bounds.contains(localPt) else { return event }
            let nx = Double(min(max(localPt.x / v.bounds.width, 0), 1))
            let ny = Double(min(max((v.isFlipped ? localPt.y : (v.bounds.height - localPt.y)) / v.bounds.height, 0), 1))
            let mult: Double = event.hasPreciseScrollingDeltas ? 1.0 : 32.0
            let scaleX = v.viewportWidth / Double(max(v.bounds.width, 1))
            let scaleY = v.viewportHeight / Double(max(v.bounds.height, 1))
            let dxCss = -Double(event.scrollingDeltaX) * mult * scaleX
            let dyCss = -Double(event.scrollingDeltaY) * mult * scaleY
            v.onScroll?(nx, ny, dxCss, dyCss)
            return nil
        }
        return v
    }

    func updateNSView(_ nsView: WheelNSView, context: Context) {
        nsView.viewportWidth = viewportWidth
        nsView.viewportHeight = viewportHeight
        nsView.onScroll = onScroll
    }
}

private struct DesktopBrowserTakeoverSheet: View {
    @Environment(\.miloPalette) private var palette
    let store: AppStore
    let context: DesktopBrowserTakeoverContext
    let onClose: () -> Void
    let onResolve: (String?) -> Void

    @State private var frameImage: NSImage? = nil
    @State private var decodePipeline = DesktopBrowserFrameDecodePipeline()
    @State private var scrollCoalescer = DesktopBrowserScrollCoalescer()
    @State private var viewportWidth: Double = 390
    @State private var viewportHeight: Double = 780
    @State private var pageUrl: String = ""
    @State private var addressInput: String = ""
    @State private var textInput: String = ""
    @State private var canGoBack: Bool = false
    @State private var canGoForward: Bool = false
    @State private var isLoading: Bool = false
    @State private var hasPasswordField: Bool = false
    @State private var statusBanner: String? = nil
    @State private var listenerToken: String? = nil
    @State private var isDraggingOnCanvas: Bool = false
    @State private var dragStartNorm: CGPoint = .zero
    @State private var lastDragSendMs: Int64 = 0
    @State private var showCredentialPopover: Bool = false
    @State private var credUsername: String = ""
    @State private var credPassword: String = ""
    @State private var credOtp: String = ""
    @State private var keyMonitorToken: Any? = nil
    @State private var attachWatchdogTask: Task<Void, Never>? = nil

    private static func normalizeAddress(_ raw: String) -> String {
        let t = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return "" }
        if t.lowercased().hasPrefix("http://") || t.lowercased().hasPrefix("https://") {
            return t
        }
        if !t.contains(" "), t.contains("."), !t.hasPrefix("."), !t.hasSuffix(".") {
            return "https://\(t)"
        }
        let q = t.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? t
        return "https://www.google.com/search?q=\(q)"
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                MiloIconView(.GLOBE, size: 16)
                    .foregroundStyle(palette.accent)
                VStack(alignment: .leading, spacing: 2) {
                    Text(MiloL10n.localize(context.title).isEmpty ? L("应用内实时浏览器", "In-App Live Browser") : MiloL10n.localize(context.title))
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                    Text(pageUrl.isEmpty || pageUrl == "about:blank" ? L("输入网址或直接操作页面", "Enter a URL or interact directly") : pageUrl)
                        .font(.system(size: MiloTypography.xs, design: .monospaced))
                        .foregroundStyle(palette.textMuted)
                        .lineLimit(1)
                }
                Spacer()

                if MiloSafeExternalURL.validatedWebURL(pageUrl) != nil {
                    Button {
                        MiloSafeExternalURL.open(pageUrl)
                    } label: {
                        HStack(spacing: 5) {
                            MiloIconView(.GLOBE, size: 13)
                            Text(L("本机打开", "Open Locally"))
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                        }
                        .foregroundStyle(palette.textPrimary)
                        .padding(.horizontal, 11)
                        .frame(height: 30)
                        .background(palette.bgElevated, in: Capsule(style: .circular))
                        .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
                    }
                    .buttonStyle(.miloPlain)
                    .help(L("在本机默认浏览器打开", "Open in local system browser"))
                }

                if !context.bubbleId.isEmpty {
                    Button {
                        let clip = (NSPasteboard.general.string(forType: .string) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !clip.isEmpty else {
                            store.showToast(L("剪贴板为空，请先复制密钥或回调链接", "Clipboard is empty; copy key or callback link first"))
                            return
                        }
                        store.showToast(L("已加密回传凭证并交回给 Bot", "Sent token via E2EE & handed back"))
                        onResolve(clip)
                    } label: {
                        HStack(spacing: 5) {
                            MiloIconView(.KEY, size: 13)
                            Text(L("粘贴凭证交回", "Paste Token"))
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                        }
                        .foregroundStyle(palette.textPrimary)
                        .padding(.horizontal, 11)
                        .frame(height: 30)
                        .background(palette.bgElevated, in: Capsule(style: .circular))
                        .overlay(Capsule(style: .circular).stroke(palette.border, lineWidth: 1))
                    }
                    .buttonStyle(.miloPlain)
                    .help(L("经端到端加密将剪贴板密钥回传给 Bot", "Send clipboard token to Bot via E2EE"))
                }

                if hasPasswordField {
                    Button {
                        showCredentialPopover.toggle()
                    } label: {
                        HStack(spacing: 5) {
                            MiloIconView(.LOCK, size: 13)
                            Text(L("加密填密码", "Encrypted Autofill"))
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                        }
                        .foregroundStyle(palette.accent)
                        .padding(.horizontal, 11)
                        .frame(height: 30)
                        .background(palette.accentSoft, in: Capsule(style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                    .popover(isPresented: $showCredentialPopover, arrowEdge: .bottom) {
                        credentialPopoverView
                    }
                }

                Button {
                    onResolve(nil)
                } label: {
                    Text(L("已完成，交回 Bot", "Done, hand back to Bot"))
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .padding(.horizontal, 14)
                        .frame(height: 32)
                        .background(palette.accent, in: Capsule(style: .circular))
                }
                .buttonStyle(.miloPlain)

                Button(action: onClose) {
                    MiloIconView(.CLOSE, size: 15)
                        .foregroundStyle(palette.textSecondary)
                        .frame(width: 30, height: 30)
                        .background(palette.bgElevated, in: Circle())
                }
                .buttonStyle(.miloPlain)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 12)
            .background(palette.bgSurface)

            MiloDivider()

            HStack(spacing: 8) {
                Button {
                    Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: context.sessionId, action: "back") }
                } label: {
                    MiloIconView(.ARROW_LEFT, size: 14)
                        .foregroundStyle(canGoBack ? palette.textPrimary : palette.textMuted.opacity(0.4))
                        .frame(width: 30, height: 30)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .disabled(!canGoBack)

                Button {
                    Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: context.sessionId, action: "forward") }
                } label: {
                    MiloIconView(.CHEVRON_RIGHT, size: 14)
                        .foregroundStyle(canGoForward ? palette.textPrimary : palette.textMuted.opacity(0.4))
                        .frame(width: 30, height: 30)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .disabled(!canGoForward)

                Button {
                    Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: context.sessionId, action: "reload") }
                } label: {
                    MiloIconView(.REFRESH, size: 14)
                        .foregroundStyle(palette.textSecondary)
                        .frame(width: 30, height: 30)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                }
                .buttonStyle(.miloPlain)

                TextField(L("输入网址或搜索词，回车打开…", "Enter URL or search query…"), text: $addressInput)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 11)
                    .frame(height: 32)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
                    .onSubmit {
                        navigateToAddress()
                    }

                Button {
                    navigateToAddress()
                } label: {
                    Text(L("前往", "Go"))
                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .padding(.horizontal, 12)
                        .frame(height: 32)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
                }
                .buttonStyle(.miloPlain)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 9)
            .background(palette.bgSurface)

            Divider().overlay(palette.border)

            GeometryReader { geo in
                ZStack {
                    palette.bgChat

                    if let img = frameImage {
                        let actualW = img.size.width > 1 ? Double(img.size.width) : max(viewportWidth, 320)
                        let actualH = img.size.height > 1 ? Double(img.size.height) : max(viewportHeight, 480)
                        let canvasSize = fittedRect(in: geo.size, imgW: actualW, imgH: actualH)
                        Image(nsImage: img)
                            .resizable()
                            .interpolation(.high)
                            .frame(width: canvasSize.width, height: canvasSize.height)
                            .clipShape(RoundedRectangle(cornerRadius: 10, style: .circular))
                            .overlay(
                                DesktopBrowserWheelOverlay(
                                    viewportWidth: viewportWidth,
                                    viewportHeight: viewportHeight,
                                    onScroll: { nx, ny, dxCss, dyCss in
                                        scrollCoalescer.push(
                                            sessionId: context.sessionId,
                                            nx: nx,
                                            ny: ny,
                                            dxCss: dxCss,
                                            dyCss: dyCss
                                        )
                                    }
                                )
                            )
                            .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.borderStrong, lineWidth: 1))
                            .gesture(
                                DragGesture(minimumDistance: 0)
                                    .onChanged { val in
                                        let nx = Double(min(max(val.location.x / max(canvasSize.width, 1), 0), 1))
                                        let ny = Double(min(max(val.location.y / max(canvasSize.height, 1), 0), 1))
                                        let startNx = Double(min(max(val.startLocation.x / max(canvasSize.width, 1), 0), 1))
                                        let startNy = Double(min(max(val.startLocation.y / max(canvasSize.height, 1), 0), 1))
                                        let dist = hypot(val.location.x - val.startLocation.x, val.location.y - val.startLocation.y)
                                        if !isDraggingOnCanvas && dist >= 8 {
                                            isDraggingOnCanvas = true
                                            dragStartNorm = CGPoint(x: startNx, y: startNy)
                                            MiloDaemonClient.shared.sendBrowserTakeoverInputTransient(
                                                sessionId: context.sessionId, action: "touchStart", x: startNx, y: startNy
                                            )
                                        }
                                        if isDraggingOnCanvas {
                                            let now = Int64(Date().timeIntervalSince1970 * 1000)
                                            if now - lastDragSendMs >= 8 {
                                                lastDragSendMs = now
                                                MiloDaemonClient.shared.sendBrowserTakeoverInputTransient(
                                                    sessionId: context.sessionId, action: "touchMove", x: nx, y: ny
                                                )
                                            }
                                        }
                                    }
                                    .onEnded { val in
                                        let nx = Double(min(max(val.location.x / max(canvasSize.width, 1), 0), 1))
                                        let ny = Double(min(max(val.location.y / max(canvasSize.height, 1), 0), 1))
                                        if isDraggingOnCanvas {
                                            isDraggingOnCanvas = false
                                            MiloDaemonClient.shared.sendBrowserTakeoverInputTransient(
                                                sessionId: context.sessionId, action: "touchEnd", x: nx, y: ny
                                            )
                                        } else {
                                            if NSApp.keyWindow?.firstResponder is NSTextView {
                                                NSApp.keyWindow?.makeFirstResponder(nil)
                                            }
                                            MiloDaemonClient.shared.sendBrowserTakeoverInputTransient(
                                                sessionId: context.sessionId, action: "tap", x: nx, y: ny
                                            )
                                        }
                                    }
                            )
                    } else {
                        VStack(spacing: 10) {
                            MiloIconView(.GLOBE, size: 28)
                                .foregroundStyle(palette.textMuted)
                            Text(statusBanner ?? (isLoading ? L("正在加载网页画面…", "Loading live page…") : L("正在连接宿主机浏览器…", "Connecting to host browser…")))
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textSecondary)
                        }
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }

            MiloDivider()

            HStack(spacing: 8) {
                Button {
                    MiloDaemonClient.shared.sendBrowserTakeoverInputTransient(sessionId: context.sessionId, action: "scroll", x: 0.5, y: 0.5, deltaX: 0, deltaY: -360)
                } label: {
                    MiloIconView(.CHEVRON_UP, size: 14)
                        .foregroundStyle(palette.textSecondary)
                        .frame(width: 30, height: 30)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .help(L("向上滚动页面", "Scroll Up"))

                Button {
                    MiloDaemonClient.shared.sendBrowserTakeoverInputTransient(sessionId: context.sessionId, action: "scroll", x: 0.5, y: 0.5, deltaX: 0, deltaY: 360)
                } label: {
                    MiloIconView(.CHEVRON_DOWN, size: 14)
                        .foregroundStyle(palette.textSecondary)
                        .frame(width: 30, height: 30)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .help(L("向下滚动页面", "Scroll Down"))

                TextField(L("点击页面输入框后在此输入并回车…", "Click a field on the page, then type & Return…"), text: $textInput)
                    .textFieldStyle(.plain)
                    .font(.system(size: MiloTypography.sm))
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 11)
                    .frame(height: 32)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
                    .onSubmit {
                        sendTypedTextAndEnter()
                    }

                Button {
                    sendTypedTextOnly()
                } label: {
                    Text(L("填入", "Type"))
                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .padding(.horizontal, 10)
                        .frame(height: 32)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
                }
                .buttonStyle(.miloPlain)

                Button {
                    Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: context.sessionId, action: "key", key: "Backspace") }
                } label: {
                    Text("⌫")
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .frame(width: 32, height: 32)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .help(L("退格键", "Backspace"))

                Button {
                    sendTypedTextAndEnter()
                } label: {
                    Text("↵")
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .frame(width: 34, height: 32)
                        .background(palette.accent, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                }
                .buttonStyle(.miloPlain)
                .help(L("回车提交", "Enter"))
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 10)
            .background(palette.bgSurface)
        }
        .frame(minWidth: 580, idealWidth: 620, minHeight: 540, idealHeight: 660, maxHeight: 720)
        .onAppear {
            if let b64 = context.previewBase64, !b64.isEmpty,
               let raw = Data(base64Encoded: b64, options: .ignoreUnknownCharacters),
               let img = NSImage(data: raw) {
                frameImage = img
            }
            pageUrl = context.initialUrl
            addressInput = context.initialUrl
            installDirectCanvasKeyMonitor()
            startStream()
        }
        .onDisappear {
            attachWatchdogTask?.cancel()
            attachWatchdogTask = nil
            if isDraggingOnCanvas {
                isDraggingOnCanvas = false
                MiloDaemonClient.shared.sendBrowserTakeoverInputTransient(
                    sessionId: context.sessionId,
                    action: "touchCancel",
                    x: Double(dragStartNorm.x),
                    y: Double(dragStartNorm.y)
                )
            }
            if let tok = keyMonitorToken {
                NSEvent.removeMonitor(tok)
                keyMonitorToken = nil
            }
            scrollCoalescer.cancel()
            MiloDaemonClient.shared.removeBrowserFrameListener(listenerToken)
            listenerToken = nil
            MiloDaemonClient.shared.detachBrowserTakeover(sessionId: context.sessionId)
        }
    }

    @ViewBuilder
    private var credentialPopoverView: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(L("端到端加密自动填充（不经过大模型）", "E2EE Private Autofill (Zero LLM Exposure)"))
                .font(.system(size: MiloTypography.sm, weight: .semibold))
                .foregroundStyle(palette.textPrimary)

            TextField(L("账号 / 邮箱 / 手机号", "Username / Email / Phone"), text: $credUsername)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm))
                .padding(.horizontal, 10)
                .frame(height: 32)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))

            SecureField(L("密码", "Password"), text: $credPassword)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm))
                .padding(.horizontal, 10)
                .frame(height: 32)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))

            TextField(L("验证码（选填）", "OTP / Code (Optional)"), text: $credOtp)
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm))
                .padding(.horizontal, 10)
                .frame(height: 32)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))

            HStack {
                Spacer()
                Button {
                    let u = credUsername
                    let pw = credPassword
                    let otp = credOtp
                    credPassword = ""
                    credOtp = ""
                    showCredentialPopover = false
                    Task {
                        let res = await MiloDaemonClient.shared.fillBrowserTakeoverCredentials(
                            sessionId: context.sessionId,
                            username: u,
                            password: pw,
                            otp: otp,
                            autoSubmit: true
                        )
                        await MainActor.run {
                            store.showToast(res.summary)
                        }
                    }
                } label: {
                    Text(L("加密填入并登录", "Autofill & Submit"))
                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .padding(.horizontal, 14)
                        .frame(height: 32)
                        .background(palette.accent, in: Capsule(style: .circular))
                }
                .buttonStyle(.miloPlain)
            }
        }
        .padding(14)
        .frame(width: 310)
        .miloPopoverChrome()
    }

    private func fittedRect(in container: CGSize, imgW: Double, imgH: Double) -> CGSize {
        let padW = max(container.width - 28, 120)
        let padH = max(container.height - 20, 160)
        let ratio = CGFloat(imgW / max(imgH, 1))
        var w = padH * ratio
        var h = padH
        if w > padW {
            w = padW
            h = padW / max(ratio, 0.1)
        }
        return CGSize(width: w, height: h)
    }

    private func navigateToAddress() {
        let norm = Self.normalizeAddress(addressInput)
        guard !norm.isEmpty else { return }
        pageUrl = norm
        addressInput = norm
        isLoading = true
        Task {
            _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: context.sessionId, action: "navigate", url: norm)
        }
    }

    private func sendTypedTextOnly() {
        let t = textInput
        guard !t.isEmpty else { return }
        textInput = ""
        Task {
            _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: context.sessionId, action: "text", text: t, fireAndForget: true)
        }
    }

    private func sendTypedTextAndEnter() {
        let t = textInput
        textInput = ""
        Task {
            if !t.isEmpty {
                _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: context.sessionId, action: "text", text: t)
            }
            _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: context.sessionId, action: "key", key: "Enter")
        }
    }

    private func installDirectCanvasKeyMonitor() {
        if let tok = keyMonitorToken {
            NSEvent.removeMonitor(tok)
            keyMonitorToken = nil
        }
        let sid = context.sessionId
        keyMonitorToken = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { ev in
            // Let native TextFields (address bar, bottom input box, credential popover) handle keys normally when focused.
            if showCredentialPopover || (NSApp.keyWindow?.firstResponder is NSTextView) {
                return ev
            }
            let flags = ev.modifierFlags.intersection(.deviceIndependentFlagsMask)
            if flags.contains(.command) {
                if ev.charactersIgnoringModifiers?.lowercased() == "v" {
                    let clip = NSPasteboard.general.string(forType: .string) ?? ""
                    if !clip.isEmpty {
                        Task {
                            _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "paste", text: clip, fireAndForget: true)
                        }
                        return nil
                    }
                }
                return ev
            }
            switch ev.keyCode {
            case 51: // Backspace
                Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "key", key: "Backspace", fireAndForget: true) }
                return nil
            case 117: // Forward Delete
                Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "key", key: "Delete", fireAndForget: true) }
                return nil
            case 36, 76: // Return / Keypad Enter
                Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "key", key: "Enter", fireAndForget: true) }
                return nil
            case 48: // Tab
                Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "key", key: "Tab", fireAndForget: true) }
                return nil
            case 123:
                Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "key", key: "ArrowLeft", fireAndForget: true) }
                return nil
            case 124:
                Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "key", key: "ArrowRight", fireAndForget: true) }
                return nil
            case 125:
                Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "key", key: "ArrowDown", fireAndForget: true) }
                return nil
            case 126:
                Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "key", key: "ArrowUp", fireAndForget: true) }
                return nil
            default:
                break
            }
            if !flags.contains(.control), let chars = ev.characters, !chars.isEmpty {
                let filtered = String(chars.unicodeScalars.filter { $0.value >= 0x20 && $0.value != 0x7F })
                if !filtered.isEmpty {
                    Task { _ = await MiloDaemonClient.shared.sendBrowserTakeoverInput(sessionId: sid, action: "text", text: filtered, fireAndForget: true) }
                    return nil
                }
            }
            return ev
        }
    }

    private func sendAttachOnce() {
        let sid = context.sessionId
        let targetUrl = pageUrl.isEmpty ? context.initialUrl : pageUrl
        Task {
            switch await MiloDaemonClient.shared.attachBrowserTakeover(
                sessionId: sid,
                mode: "fullscreen",
                url: targetUrl,
                viewportMode: "MOBILE",
                width: 390,
                height: 780,
                controlMode: "USER"
            ) {
            case .success(let st):
                let rawFrameData: Data? = {
                    guard let b64 = st.frameBase64, !b64.isEmpty else { return nil }
                    return Data(base64Encoded: b64, options: .ignoreUnknownCharacters)
                }()
                await MainActor.run {
                    statusBanner = nil
                    if let rawFrameData, let initialImg = NSImage(data: rawFrameData) {
                        frameImage = initialImg
                    }
                    viewportWidth = Double(max(st.viewportWidth, 320))
                    viewportHeight = Double(max(st.viewportHeight, 460))
                    if !st.pageUrl.isEmpty && st.pageUrl != "about:blank" && !st.pageUrl.lowercased().hasPrefix("data:text/html,") {
                        pageUrl = st.pageUrl
                        addressInput = st.pageUrl
                    }
                    canGoBack = st.canGoBack
                    canGoForward = st.canGoForward
                    isLoading = st.isLoading
                    hasPasswordField = st.hasPasswordField
                }
            case .rpcError(let err, _):
                await MainActor.run { statusBanner = err }
            case .disconnected(let err):
                await MainActor.run { statusBanner = err }
            }
        }
    }

    private func startStream() {
        let sid = context.sessionId
        let pipeline = decodePipeline
        listenerToken = MiloDaemonClient.shared.addBrowserFrameListener { ev in
            guard ev.sessionId == sid else { return }
            // Pipeline ACK immediately on the WS reader queue before JPEG decode!
            if ev.seq > 0 {
                MiloDaemonClient.shared.ackBrowserTakeoverFrame(sessionId: sid, seq: ev.seq)
            }
            pipeline.enqueue(ev) { item, cg in
                let box = DesktopBrowserFrameDecodePipeline.UncheckedCGImage(image: cg)
                Task { @MainActor in
                    if let cgImg = box.image {
                        frameImage = NSImage(cgImage: cgImg, size: NSSize(width: cgImg.width, height: cgImg.height))
                    }
                    viewportWidth = Double(max(item.viewportWidth, 320))
                    viewportHeight = Double(max(item.viewportHeight, 460))
                    if !item.pageUrl.isEmpty && item.pageUrl != "about:blank" && !item.pageUrl.lowercased().hasPrefix("data:text/html,") {
                        pageUrl = item.pageUrl
                        if addressInput.isEmpty || addressInput == "about:blank" || addressInput.lowercased().hasPrefix("data:text/html,") {
                            addressInput = item.pageUrl
                        }
                    }
                    canGoBack = item.canGoBack
                    canGoForward = item.canGoForward
                    isLoading = item.isLoading
                    hasPasswordField = item.hasPasswordField
                }
            }
        }
        sendAttachOnce()
        attachWatchdogTask?.cancel()
        attachWatchdogTask = Task { @MainActor in
            for delayMs in [1400, 2200] {
                try? await Task.sleep(for: .milliseconds(delayMs))
                if Task.isCancelled || frameImage != nil { return }
                sendAttachOnce()
            }
        }
    }
}
