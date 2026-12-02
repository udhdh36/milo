import AppKit
import SwiftUI

private let curatedBotAvatarColors: [String] = [
    "#7357FF", "#E8652B", "#D97757", "#3B82F6", "#0E8A72",
    "#D9468F", "#8B5CF6", "#0284C7", "#EAB308", "#171922"
]

private let botCronPresets: [String] = [
    "每天 09:30 晨间简报",
    "每天 18:00 日终总结",
    "每 4 小时健康巡检",
    "工作日 09:30 晨间拆解"
]

// MARK: - Bot Profile & Long-Term Memory View

public struct BotProfileView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public let bot: BotContact

    @State private var nameDraft: String
    @State private var roleTagDraft: String
    @State private var soulDraft: String
    @State private var memoryDraft: String
    @State private var newMemoryDraft = ""
    @State private var workspaceDraft: String
    @State private var editingMemory = false
    @State private var showAvatarPicker = false
    @State private var showModelPopover = false
    @State private var showHostPopover = false
    @State private var showProjectPathPopover = false
    @State private var showNewSideChatSheet = false
    @State private var newSideChatTitle = ""
    @State private var newSideChatSoul = ""
    @State private var confirmClearHistory = false
    @State private var confirmDeleteBot = false
    @State private var deletingSideChat: (convId: String, sideChatId: String, title: String)? = nil
    @State private var historyQuery = ""
    @State private var historyFilter: BotHistoryFilter = .ALL
    @State private var historyResults: [BotChatHistoryItem] = []
    @State private var historyLimit = 40
    @State private var lastPokeActionLabel: String? = nil
    @State private var pokeClearTask: Task<Void, Never>? = nil

    public init(store: AppStore, bot: BotContact) {
        self.store = store
        self.bot = bot
        _nameDraft = State(initialValue: bot.name)
        _roleTagDraft = State(initialValue: bot.roleTag)
        _soulDraft = State(initialValue: bot.soulPrompt)
        _memoryDraft = State(initialValue: bot.memoryMarkdown)
        _workspaceDraft = State(initialValue: bot.workspacePath)
    }

    private var currentModelConfig: SessionModelConfig {
        SessionModelConfig(
            providerName: bot.providerName,
            modelName: bot.model,
            reasoningEffort: bot.effort,
            permission: bot.permission,
            fastMode: bot.fastMode,
            planMode: false,
            multiAgentMode: false
        )
    }

    public var body: some View {
        let relatedConvs = store.conversationsForBot(bot.id)
        let primaryConv = relatedConvs.first { $0.kind != .GROUP && $0.botId == bot.id }
        let joinedGroups = relatedConvs.filter { $0.kind == .GROUP }
        let host = store.hostById(bot.hostId)
        let historyMessageSignature = relatedConvs.reduce(0) { acc, c in
            acc + c.messages.count + c.topics.reduce(0) { $0 + $1.messages.count } + c.sideChats.reduce(0) { $0 + $1.messages.count }
        }

        VStack(spacing: 0) {
            // Top Bar (52pt, Quiet Luxury)
            HStack(spacing: 10) {
                MiloPillButton(title: "返回", icon: .BACK) {
                    store.backToBotChat()
                }
                Text("助手资料与记忆")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)

                Spacer()

                MiloIconButton(
                    icon: .PIN,
                    size: 15,
                    isActive: bot.isStarred,
                    helpText: bot.isStarred ? "取消星标助手" : "设为星标助手"
                ) {
                    let starred = store.toggleBotStarred(bot.id)
                    store.showToast(starred ? "已设为星标助手" : "已取消星标")
                }

                MiloPillButton(title: "新建旁聊", icon: .PLUS) {
                    newSideChatTitle = ""
                    newSideChatSoul = ""
                    showNewSideChatSheet = true
                }

                MiloPillButton(title: "开启新会话", icon: .PLUS) {
                    if let created = store.startNewConversationWithBot(bot.id) {
                        store.showToast("已开启「\(created.title)」")
                    }
                }

                MiloPillButton(title: "发消息", icon: .CHAT, isActive: true) {
                    store.openBotChat(bot.id)
                }
            }
            .padding(.horizontal, 20)
            .frame(height: 52)
            .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    // 1. Hero Identity Card
                    MiloSurfaceCard(padding: 20) {
                        HStack(spacing: 18) {
                            ZStack(alignment: .bottomTrailing) {
                                BotAvatarView(
                                    style: bot.avatarStyle,
                                    color: bot.avatarColor,
                                    size: 72,
                                    mood: .aliveIdle,
                                    onPokeAction: { action in
                                        lastPokeActionLabel = action.labelZh
                                        pokeClearTask?.cancel()
                                        pokeClearTask = Task { @MainActor in
                                            try? await Task.sleep(nanoseconds: 2_200_000_000)
                                            guard !Task.isCancelled else { return }
                                            lastPokeActionLabel = nil
                                        }
                                    }
                                )
                                .help("点按戳一戳 \(bot.name) 表演随机动作")

                                Button {
                                    showAvatarPicker = true
                                } label: {
                                    HStack(spacing: 3) {
                                        MiloIconView(.EDIT, size: 13)
                                    }
                                    .foregroundStyle(palette.textPrimary)
                                    .frame(width: 24, height: 24)
                                    .background(palette.bgSurface, in: Circle())
                                    .overlay(Circle().stroke(palette.borderStrong, lineWidth: 1))
                                    .shadow(color: Color.black.opacity(0.15), radius: 3, y: 1)
                                }
                                .buttonStyle(.miloPlain)
                                .offset(x: 2, y: 2)
                                .help("更换萌宠头像与配色")
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                HStack(spacing: 8) {
                                    TextField("助手名称", text: $nameDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                                        .padding(.horizontal, 10)
                                        .frame(height: 36)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                                        .onSubmit {
                                            commitRename()
                                        }

                                    if nameDraft.trimmingCharacters(in: .whitespacesAndNewlines) != bot.name {
                                        Button("保存名称") {
                                            commitRename()
                                        }
                                        .buttonStyle(.miloPlain)
                                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                                        .foregroundStyle(palette.bgSurface)
                                        .padding(.horizontal, 12)
                                        .frame(height: 36)
                                        .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    }

                                    if bot.roleKind == .DISPATCHER {
                                        Text("幕僚长总控")
                                            .font(.system(size: MiloTypography.xs, weight: .semibold))
                                            .foregroundStyle(palette.accent)
                                            .padding(.horizontal, 9)
                                            .frame(height: 26)
                                            .background(palette.accentSoft, in: Capsule())
                                    }
                                }

                                HStack(spacing: 8) {
                                    Text(bot.handle)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .foregroundStyle(palette.textMuted)
                                    Text("·")
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textMuted)
                                    TextField("职能定位", text: $roleTagDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, weight: .medium))
                                        .foregroundStyle(palette.textPrimary)
                                        .padding(.horizontal, 8)
                                        .frame(width: 150, height: 26)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: 7, style: .continuous).stroke(palette.border, lineWidth: 1))
                                        .onSubmit {
                                            if store.updateBotRoleTag(bot.id, roleTag: roleTagDraft) {
                                                store.showToast("已更新职能定位")
                                            }
                                        }
                                    if roleTagDraft.trimmingCharacters(in: .whitespacesAndNewlines) != bot.roleTag {
                                        Button("保存职能") {
                                            if store.updateBotRoleTag(bot.id, roleTag: roleTagDraft) {
                                                store.showToast("已更新职能定位")
                                            }
                                        }
                                        .buttonStyle(.miloPlain)
                                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                                        .foregroundStyle(palette.accent)
                                    }
                                    Text("·")
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textMuted)
                                    Text(lastPokeActionLabel.map { "「\($0)」 · 再戳换一个" } ?? bot.statusText)
                                        .font(.system(size: MiloTypography.sm, weight: lastPokeActionLabel != nil ? .medium : .regular))
                                        .foregroundStyle(lastPokeActionLabel != nil ? palette.accent : palette.textSecondary)
                                }
                            }
                        }
                    }

                    // 2. SOUL.md Card
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Text("这个助手要帮你做什么？（SOUL.md）")
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                Spacer()
                                if soulDraft.trimmingCharacters(in: .whitespacesAndNewlines) != bot.soulPrompt.trimmingCharacters(in: .whitespacesAndNewlines) {
                                    Button("保存人设") {
                                        store.updateBotSoulPrompt(bot.id, soulPrompt: soulDraft)
                                        store.showToast("已保存 SOUL.md")
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.bgSurface)
                                    .padding(.horizontal, 12)
                                    .frame(height: 28)
                                    .background(palette.textPrimary, in: Capsule())
                                } else {
                                    Button("保存") {
                                        store.updateBotSoulPrompt(bot.id, soulPrompt: soulDraft)
                                        store.showToast("已保存 SOUL.md")
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.accent)
                                }
                            }

                            TextEditor(text: $soulDraft)
                                .scrollContentBackground(.hidden)
                                .font(.system(size: MiloTypography.base))
                                .foregroundStyle(palette.textPrimary)
                                .frame(minHeight: 88, maxHeight: 160)
                                .padding(10)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                        }
                    }

                    // 3. Engine, Host, Workspace & Schedule Card
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 14) {
                            Text("助手配置")
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)

                            // Model & Permission (Custom Popover, Zero Raw Picker)
                            profileConfigRow("主模型与权限") {
                                MiloModelTriggerPill(config: currentModelConfig, showPermission: true) {
                                    showModelPopover.toggle()
                                }
                                .popover(isPresented: $showModelPopover, arrowEdge: .bottom) {
                                    ModelSelectorPopoverView(config: currentModelConfig, store: store) { prov, mod, eff, perm, fast in
                                        store.updateBotProfileConfig(
                                            bot.id,
                                            model: mod,
                                            effort: eff,
                                            permission: perm,
                                            providerName: prov,
                                            fastMode: fast
                                        )
                                    } onClose: {
                                        showModelPopover = false
                                    }
                                    .miloPopoverChrome()
                                }
                            }

                            if let primaryConv,
                               primaryConv.sessionModelOverride != nil || primaryConv.sessionProviderOverride != nil {
                                HStack(spacing: 8) {
                                    MiloIconView(.SPARKLE, size: 13)
                                        .foregroundStyle(palette.accent)
                                    Text("当前主会话已单独覆盖模型为「\(primaryConv.sessionModelOverride ?? primaryConv.sessionProviderOverride ?? "")」")
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textSecondary)
                                    Spacer()
                                    Button("清除会话覆盖") {
                                        if store.clearBotConversationModelOverride(primaryConv.id) {
                                            store.showToast("已恢复使用助手默认模型")
                                        }
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                                    .foregroundStyle(palette.accent)
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                                .background(palette.accentSoft, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                            }

                            Rectangle().fill(palette.border).frame(height: 1)

                            // Reply Rhythm (Efficient vs Natural Teammate Cadence)
                            VStack(alignment: .leading, spacing: 8) {
                                profileConfigRow("回复节奏") {
                                    HStack(spacing: 6) {
                                        ForEach(BotReplyRhythm.allCases, id: \.self) { rhythm in
                                            let active = bot.replyRhythm == rhythm
                                            Button {
                                                if store.setBotReplyRhythm(bot.id, rhythm: rhythm) {
                                                    store.showToast("已切换为「\(rhythm.label)」")
                                                }
                                            } label: {
                                                Text(rhythm.label)
                                                    .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                                                    .foregroundStyle(active ? palette.bgSurface : palette.textSecondary)
                                                    .padding(.horizontal, 12)
                                                    .frame(height: 28)
                                                    .background(active ? palette.textPrimary : palette.bgElevated, in: Capsule())
                                            }
                                            .buttonStyle(.miloPlain)
                                        }
                                    }
                                }
                                Text(bot.replyRhythm.hint)
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                            }

                            Rectangle().fill(palette.border).frame(height: 1)

                            // Host Node (Custom Popover with HostOsIconView)
                            profileConfigRow("执行宿主机") {
                                Button {
                                    showHostPopover.toggle()
                                } label: {
                                    HStack(spacing: 7) {
                                        if let host {
                                            HostOsIconView(os: host.osKind, size: 14)
                                                .foregroundStyle(palette.textPrimary)
                                            Text("\(host.name) · \(host.platform)")
                                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                                .foregroundStyle(palette.textPrimary)
                                            Text(host.statusLabel)
                                                .font(.system(size: MiloTypography.xs))
                                                .foregroundStyle(palette.textMuted)
                                        }
                                        MiloIconView(.CHEVRON_DOWN, size: 13)
                                            .foregroundStyle(palette.textMuted)
                                    }
                                    .padding(.horizontal, 12)
                                    .frame(height: 32)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                                }
                                .buttonStyle(.miloPlain)
                                .popover(isPresented: $showHostPopover, arrowEdge: .bottom) {
                                    VStack(spacing: 2) {
                                        ForEach(store.state.connectedDevices) { d in
                                            MiloPopoverMenuRow(
                                                title: d.name,
                                                subtitle: "\(d.platform) · \(d.statusLabel)",
                                                isSelected: bot.hostId == d.id,
                                                leading: {
                                                    HostOsIconView(os: d.osKind, size: 15)
                                                        .foregroundStyle(bot.hostId == d.id ? palette.accent : palette.textSecondary)
                                                }
                                            ) {
                                                store.updateBotProfileConfig(bot.id, hostId: d.id)
                                                showHostPopover = false
                                                store.showToast("已切换宿主机至「\(d.name)」")
                                            }
                                        }
                                    }
                                    .padding(6)
                                    .frame(width: 264)
                                    .miloPopoverChrome()
                                }
                            }

                            Rectangle().fill(palette.border).frame(height: 1)

                            // Workspace Path
                            VStack(alignment: .leading, spacing: 8) {
                                HStack {
                                    HStack(spacing: 6) {
                                        MiloIconView(.FOLDER, size: 15)
                                            .foregroundStyle(palette.textSecondary)
                                        Text("绑定工作区目录")
                                            .font(.system(size: MiloTypography.sm, weight: .medium))
                                            .foregroundStyle(palette.textSecondary)
                                    }
                                    Spacer()
                                    if !store.state.projects.isEmpty {
                                        Button {
                                            showProjectPathPopover.toggle()
                                        } label: {
                                            HStack(spacing: 4) {
                                                Text("从项目选择")
                                                    .font(.system(size: MiloTypography.xs, weight: .medium))
                                                MiloIconView(.CHEVRON_DOWN, size: 13)
                                            }
                                            .foregroundStyle(palette.accent)
                                        }
                                        .buttonStyle(.miloPlain)
                                        .popover(isPresented: $showProjectPathPopover, arrowEdge: .bottom) {
                                            VStack(spacing: 2) {
                                                ForEach(store.state.projects) { p in
                                                    MiloPopoverMenuRow(
                                                        title: p.name,
                                                        subtitle: p.workspacePath,
                                                        isSelected: workspaceDraft == p.workspacePath,
                                                        leading: {
                                                            MiloIconView(.FOLDER, size: 15).foregroundStyle(palette.textSecondary)
                                                        }
                                                    ) {
                                                        workspaceDraft = p.workspacePath
                                                        store.updateBotWorkspacePath(bot.id, workspacePath: p.workspacePath)
                                                        showProjectPathPopover = false
                                                        store.showToast("已绑定项目路径「\(p.name)」")
                                                    }
                                                }
                                            }
                                            .padding(6)
                                            .frame(width: 320)
                                            .miloPopoverChrome()
                                        }
                                    }
                                }

                                HStack(spacing: 8) {
                                    TextField("工作区目录路径…", text: $workspaceDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .padding(.horizontal, 10)
                                        .frame(height: 34)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                                        .onSubmit {
                                            store.updateBotWorkspacePath(bot.id, workspacePath: workspaceDraft)
                                            store.showToast("已更新工作区路径")
                                        }

                                    Button("保存路径") {
                                        store.updateBotWorkspacePath(bot.id, workspacePath: workspaceDraft)
                                        store.showToast("已更新工作区路径")
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                                    .padding(.horizontal, 12)
                                    .frame(height: 34)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                                }
                            }

                            Rectangle().fill(palette.border).frame(height: 1)

                            // Scheduled Reporting Toggle & Presets
                            VStack(alignment: .leading, spacing: 10) {
                                HStack {
                                    HStack(spacing: 6) {
                                        MiloIconView(.CLOCK, size: 15)
                                            .foregroundStyle(palette.textSecondary)
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text("定时主动汇报")
                                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                                .foregroundStyle(palette.textPrimary)
                                            Text(bot.cronLabel ?? "未启用定时主动汇报，仅按需触发")
                                                .font(.system(size: MiloTypography.xs))
                                                .foregroundStyle(palette.textMuted)
                                        }
                                    }
                                    Spacer()
                                    MiloSwitch(isOn: bot.cronLabel != nil) {
                                        if bot.cronLabel == nil {
                                            store.updateBotProfileConfig(bot.id, cronLabel: .some(botCronPresets[0]))
                                        } else {
                                            store.updateBotProfileConfig(bot.id, cronLabel: .some(nil))
                                        }
                                    }
                                }

                                if let currentCron = bot.cronLabel {
                                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 168), spacing: 6)], alignment: .leading, spacing: 6) {
                                        ForEach(botCronPresets, id: \.self) { preset in
                                            MiloPillButton(title: preset, isActive: currentCron == preset) {
                                                store.updateBotProfileConfig(bot.id, cronLabel: .some(preset))
                                            }
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                        }
                                    }
                                }
                            }

                            Rectangle().fill(palette.border).frame(height: 1)

                            profileConfigRow("星标置顶（优先展示在联系人顶部）") {
                                MiloSwitch(isOn: bot.isStarred) {
                                    store.toggleBotStarred(bot.id)
                                }
                            }
                        }
                    }

                    // 4. MEMORY.md Card
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack(spacing: 8) {
                                Text("MEMORY.md · 长期记忆")
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                Text(bot.memoryUpdatedAt)
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                                Spacer()
                                Text("自动沉淀")
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(palette.textSecondary)
                                MiloSwitch(isOn: bot.autoUpdateMemory) {
                                    store.setBotAutoUpdateMemory(bot.id, enabled: !bot.autoUpdateMemory)
                                }

                                MiloPillButton(title: editingMemory ? "预览" : "编辑", icon: editingMemory ? .EYE : .EDIT, isActive: editingMemory) {
                                    editingMemory.toggle()
                                }

                                if memoryDraft != bot.memoryMarkdown || editingMemory {
                                    Button("保存记忆") {
                                        store.updateBotMemoryMarkdown(bot.id, markdown: memoryDraft)
                                        store.showToast("已保存 MEMORY.md")
                                        editingMemory = false
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.bgSurface)
                                    .padding(.horizontal, 12)
                                    .frame(height: 30)
                                    .background(palette.textPrimary, in: Capsule())
                                }
                            }

                            if editingMemory {
                                TextEditor(text: $memoryDraft)
                                    .scrollContentBackground(.hidden)
                                    .font(.system(size: MiloTypography.mono, design: .monospaced))
                                    .foregroundStyle(palette.textPrimary)
                                    .frame(minHeight: 150, maxHeight: 260)
                                    .padding(10)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                            } else {
                                MarkdownContentView(
                                    text: memoryDraft,
                                    codeWordWrap: store.state.codeWordWrap,
                                    fontScale: store.state.chatFontScale
                                )
                                .padding(12)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                            }

                            if !bot.memories.isEmpty {
                                VStack(alignment: .leading, spacing: 6) {
                                    ForEach(bot.memories, id: \.self) { bullet in
                                        HStack(spacing: 8) {
                                            Circle().fill(palette.accent).frame(width: 5, height: 5)
                                            Text(bullet)
                                                .font(.system(size: MiloTypography.sm))
                                                .foregroundStyle(palette.textPrimary)
                                            Spacer()
                                            MiloIconButton(icon: .CLOSE, size: 12, helpText: "移除该记忆条目") {
                                                if store.removeBotMemory(bot.id, bullet: bullet) {
                                                    store.showToast("已移除记忆要点")
                                                }
                                            }
                                        }
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 6)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                                    }
                                }
                            }

                            HStack(spacing: 8) {
                                TextField("快速写入一条长期记忆要点…", text: $newMemoryDraft)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.sm))
                                    .padding(.horizontal, 10)
                                    .frame(height: 32)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(palette.border, lineWidth: 1))
                                    .onSubmit {
                                        if store.addBotMemory(bot.id, bullet: newMemoryDraft) {
                                            newMemoryDraft = ""
                                            store.showToast("已添加到 MEMORY.md")
                                        }
                                    }

                                MiloPillButton(title: "添加", icon: .PLUS) {
                                    if store.addBotMemory(bot.id, bullet: newMemoryDraft) {
                                        newMemoryDraft = ""
                                        store.showToast("已添加到 MEMORY.md")
                                    }
                                }
                                .disabled(newMemoryDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                            }
                        }
                    }

                    // 5. Sessions, Side-Chats & Participating Groups
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 12) {
                            HStack {
                                Text("会话、旁聊与参与群聊")
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                Spacer()
                                MiloPillButton(title: "开启旁聊", icon: .PLUS) {
                                    newSideChatTitle = ""
                                    newSideChatSoul = ""
                                    showNewSideChatSheet = true
                                }
                            }

                            Button {
                                store.openBotMainOrSideChat(bot.id, sideChatId: nil)
                            } label: {
                                HStack(spacing: 10) {
                                    MiloIconView(.CHAT, size: 15).foregroundStyle(palette.accent)
                                    Text("主对话")
                                        .font(.system(size: MiloTypography.base, weight: .medium))
                                        .foregroundStyle(palette.textPrimary)
                                    Spacer()
                                    Text("\(primaryConv?.messages.count ?? 0) 条消息")
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textMuted)
                                    MiloIconView(.CHEVRON_RIGHT, size: 13).foregroundStyle(palette.textMuted)
                                }
                                .padding(.horizontal, 12)
                                .frame(height: 38)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                            }
                            .buttonStyle(.miloPlain)

                            if let primaryConv, !primaryConv.sideChats.isEmpty {
                                ForEach(Array(primaryConv.sideChats.enumerated()), id: \.element.id) { idx, sc in
                                    HStack(spacing: 6) {
                                        Button {
                                            store.openBotMainOrSideChat(bot.id, sideChatId: sc.id)
                                        } label: {
                                            HStack(spacing: 8) {
                                                Text("#\(sc.title)")
                                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                                    .foregroundStyle(palette.textPrimary)
                                                Spacer()
                                                Text("\(sc.messages.count) 条消息")
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.textMuted)
                                            }
                                            .frame(maxWidth: .infinity, minHeight: 36, alignment: .leading)
                                        }
                                        .buttonStyle(.miloPlain)

                                        MiloIconButton(icon: .CHEVRON_UP, size: 13, helpText: "上移旁聊") {
                                            _ = store.moveBotSideChat(primaryConv.id, sideChatId: sc.id, delta: -1)
                                        }
                                        .disabled(idx == 0)
                                        .opacity(idx == 0 ? 0.35 : 1)

                                        MiloIconButton(icon: .CHEVRON_DOWN, size: 13, helpText: "下移旁聊") {
                                            _ = store.moveBotSideChat(primaryConv.id, sideChatId: sc.id, delta: 1)
                                        }
                                        .disabled(idx == primaryConv.sideChats.count - 1)
                                        .opacity(idx == primaryConv.sideChats.count - 1 ? 0.35 : 1)

                                        MiloIconButton(icon: .TRASH, size: 13, helpText: "删除该旁聊") {
                                            deletingSideChat = (primaryConv.id, sc.id, sc.title)
                                        }
                                    }
                                    .padding(.horizontal, 12)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                }
                            }

                            if !joinedGroups.isEmpty {
                                Text("所在团队群 (\(joinedGroups.count))")
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)
                                    .padding(.top, 4)

                                ForEach(joinedGroups) { grp in
                                    let grpMembers = grp.memberBotIds.compactMap { store.botById($0) }
                                    Button {
                                        store.openBotConversation(grp.id)
                                    } label: {
                                        HStack(spacing: 10) {
                                            GroupMosaicAvatarView(members: grpMembers, size: 28)
                                            Text(store.conversationDisplayName(grp))
                                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                                .foregroundStyle(palette.textPrimary)
                                            Spacer()
                                            Text("\(grpMembers.count) 位成员")
                                                .font(.system(size: MiloTypography.xs))
                                                .foregroundStyle(palette.textMuted)
                                            MiloIconView(.CHEVRON_RIGHT, size: 13).foregroundStyle(palette.textMuted)
                                        }
                                        .padding(.horizontal, 12)
                                        .frame(height: 42)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    }
                                    .buttonStyle(.miloPlain)
                                }
                            }
                        }
                    }

                    // 6. Chat History Search Card
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 12) {
                            Text("查找聊天记录 (\(historyResults.count))")
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)

                            HStack(spacing: 8) {
                                HStack(spacing: 7) {
                                    MiloIconView(.SEARCH, size: 14)
                                        .foregroundStyle(palette.textMuted)
                                    TextField("搜索历史内容、代码或文件名…", text: $historyQuery)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.base))
                                    if !historyQuery.isEmpty {
                                        Button {
                                            historyQuery = ""
                                        } label: {
                                            MiloIconView(.CLOSE, size: 13).foregroundStyle(palette.textMuted)
                                        }
                                        .buttonStyle(.miloPlain)
                                    }
                                }
                                .padding(.horizontal, 10)
                                .frame(height: 34)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))

                                ForEach([
                                    (BotHistoryFilter.ALL, "全部"),
                                    (.MEDIA, "媒体"),
                                    (.FILES, "文件"),
                                    (.CODE, "代码")
                                ], id: \.0) { f, label in
                                    MiloPillButton(title: label, isActive: historyFilter == f) {
                                        historyFilter = f
                                    }
                                }
                            }

                            if historyResults.isEmpty {
                                Text("暂无匹配的聊天记录")
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(palette.textMuted)
                                    .padding(.vertical, 8)
                            } else {
                                ForEach(historyResults.prefix(historyLimit)) { item in
                                    Button {
                                        store.openBotConversation(item.conversationId, targetTopicId: item.topicId, highlightBubbleId: item.bubble.id)
                                    } label: {
                                        HStack(spacing: 10) {
                                            if let sp = item.speakerBot {
                                                BotAvatarView(style: sp.avatarStyle, color: sp.avatarColor, size: 26)
                                            } else {
                                                MiloIconView(.CHAT, size: 15)
                                                    .foregroundStyle(palette.textSecondary)
                                                    .frame(width: 26, height: 26)
                                            }
                                            VStack(alignment: .leading, spacing: 2) {
                                                HStack(spacing: 6) {
                                                    Text(item.senderName)
                                                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                                                        .foregroundStyle(palette.textPrimary)
                                                    if let tTitle = item.topicTitle {
                                                        Text("#\(tTitle)")
                                                            .font(.system(size: MiloTypography.xs))
                                                            .foregroundStyle(palette.accent)
                                                    }
                                                }
                                                Text(item.previewText)
                                                    .font(.system(size: MiloTypography.sm))
                                                    .foregroundStyle(palette.textSecondary)
                                                    .lineLimit(1)
                                            }
                                            Spacer()
                                            VStack(alignment: .trailing, spacing: 2) {
                                                Text(item.bubble.timestamp)
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.textMuted)
                                                Text(item.conversationTitle)
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.textMuted)
                                            }
                                        }
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    }
                                    .buttonStyle(.miloPlain)
                                }

                                if historyResults.count > historyLimit {
                                    Button("加载更多（剩余 \(historyResults.count - historyLimit) 条）") {
                                        historyLimit += 40
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.accent)
                                    .frame(maxWidth: .infinity)
                                    .frame(height: 32)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                }
                            }
                        }
                    }

                    // 7. Destructive Actions Footer
                    HStack {
                        Button("清空聊天记录") {
                            confirmClearHistory = true
                        }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .padding(.horizontal, 14)
                        .frame(height: 36)
                        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))

                        Spacer()

                        if store.canDeleteBot(bot.id) {
                            Button("删除助手") {
                                confirmDeleteBot = true
                            }
                            .buttonStyle(.miloPlain)
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.danger)
                            .padding(.horizontal, 14)
                            .frame(height: 36)
                            .background(palette.dangerSoft, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        }
                    }
                }
                .frame(maxWidth: 820)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgChat)
        .onAppear {
            syncDrafts()
            refreshHistory()
        }
        .onChange(of: bot.id) { _, _ in
            syncDrafts()
            historyLimit = 40
            refreshHistory()
        }
        .onChange(of: bot.memoryMarkdown) { _, next in
            if !editingMemory {
                memoryDraft = next
            }
        }
        .onChange(of: historyQuery) { _, _ in
            historyLimit = 40
            refreshHistory()
        }
        .onChange(of: historyFilter) { _, _ in
            historyLimit = 40
            refreshHistory()
        }
        .onChange(of: historyMessageSignature) { _, _ in
            refreshHistory()
        }
        .sheet(isPresented: $showAvatarPicker) {
            ZStack {
                AvatarPickerSheet(selectedStyle: bot.avatarStyle, selectedColor: bot.avatarColor) { style, hex in
                    store.updateBotAvatar(bot.id, avatarStyle: style, avatarColor: hex)
                    showAvatarPicker = false
                    store.showToast("已更换头像")
                } onClose: {
                    showAvatarPicker = false
                }
                ToastOverlayView(store: store)
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .sheet(isPresented: $showNewSideChatSheet) {
            ZStack {
                VStack(alignment: .leading, spacing: 14) {
                    HStack {
                        Text("为「\(bot.name)」新建独立旁聊")
                            .font(.system(size: MiloTypography.lg, weight: .semibold))
                        Spacer()
                        MiloIconButton(icon: .CLOSE, size: 14) { showNewSideChatSheet = false }
                    }
                    TextField("旁聊标题…", text: $newSideChatTitle)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.base))
                        .padding(10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                    TextField("旁聊临时人设提示词（可选）…", text: $newSideChatSoul, axis: .vertical)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.base))
                        .lineLimit(2...4)
                        .padding(10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                    HStack {
                        Spacer()
                        Button("取消") { showNewSideChatSheet = false }
                            .buttonStyle(.miloPlain)
                            .foregroundStyle(palette.textPrimary)
                            .padding(.horizontal, 14)
                            .frame(height: 34)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                        Button("创建并进入") {
                            let cleanTitle = newSideChatTitle.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !cleanTitle.isEmpty else { return }
                            store.createBotSideChatForBot(bot.id, title: cleanTitle, soulPrompt: newSideChatSoul)
                            showNewSideChatSheet = false
                        }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.bgSurface)
                        .padding(.horizontal, 16)
                        .frame(height: 34)
                        .background(
                            palette.textPrimary.opacity(newSideChatTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.35 : 1),
                            in: RoundedRectangle(cornerRadius: 9, style: .continuous)
                        )
                        .disabled(newSideChatTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
                .padding(20)
                .frame(width: 440)
                .foregroundStyle(palette.textPrimary)
                .onKeyPress(.escape) {
                    showNewSideChatSheet = false
                    return .handled
                }
                ToastOverlayView(store: store)
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
        .alert("清空「\(bot.name)」的所有聊天记录？", isPresented: $confirmClearHistory) {
            Button("确认清空", role: .destructive) {
                store.clearBotChatHistory(bot.id)
                store.showToast("已清空「\(bot.name)」聊天记录")
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("主聊与全部旁聊中的消息将被清空，但 SOUL.md 人设与 MEMORY.md 长期记忆会保留。")
        }
        .alert("删除助手「\(bot.name)」？", isPresented: $confirmDeleteBot) {
            Button("确认删除", role: .destructive) {
                store.deleteBot(bot.id)
                store.showToast("已移除「\(bot.name)」")
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("删除后其单聊对话与历史记忆将被清除，关联团队群也会移除该成员。")
        }
        .alert(
            deletingSideChat.map { "删除旁聊「#\($0.title)」？" } ?? "删除旁聊",
            isPresented: Binding(
                get: { deletingSideChat != nil },
                set: { if !$0 { deletingSideChat = nil } }
            ),
            presenting: deletingSideChat
        ) { target in
            Button("确认删除", role: .destructive) {
                store.deleteBotSideChat(target.convId, sideChatId: target.sideChatId)
                store.showToast("已删除旁聊「#\(target.title)」")
                deletingSideChat = nil
            }
            Button("取消", role: .cancel) {
                deletingSideChat = nil
            }
        } message: { _ in
            Text("该旁聊内的历史消息将被永久删除，不影响主聊与长期记忆。")
        }
        .onChange(of: bot.name) { _, newVal in nameDraft = newVal }
        .onChange(of: bot.roleTag) { _, newVal in roleTagDraft = newVal }
        .onChange(of: bot.soulPrompt) { _, newVal in soulDraft = newVal }
        .onChange(of: bot.workspacePath) { _, newVal in workspaceDraft = newVal }
    }

    @ViewBuilder
    private func profileConfigRow<Control: View>(_ label: String, @ViewBuilder control: () -> Control) -> some View {
        HStack {
            Text(label)
                .font(.system(size: MiloTypography.sm, weight: .medium))
                .foregroundStyle(palette.textSecondary)
            Spacer()
            control()
        }
    }

    private func syncDrafts() {
        nameDraft = bot.name
        roleTagDraft = bot.roleTag
        soulDraft = bot.soulPrompt
        memoryDraft = bot.memoryMarkdown
        workspaceDraft = bot.workspacePath
    }

    private func refreshHistory() {
        historyResults = store.queryBotChatHistory(botId: bot.id, query: historyQuery, filter: historyFilter)
    }

    private func commitRename() {
        if store.renameBot(bot.id, newName: nameDraft) {
            store.showToast("已更新名称")
        }
    }
}

// MARK: - 50-Mascot Avatar Picker Sheet (Full Color Swatches + 全部 50 + Live Preview)

public struct AvatarPickerSheet: View {
    @Environment(\.miloPalette) private var palette
    public let selectedStyle: BotAvatarStyle
    public let selectedColor: String
    public let onSelect: (BotAvatarStyle, String) -> Void
    public let onClose: () -> Void

    @State private var pickedStyle: BotAvatarStyle
    @State private var pickedColor: String
    @State private var hasCustomColor: Bool
    @State private var categoryFilter: BotAvatarCategory? = nil

    public init(
        selectedStyle: BotAvatarStyle,
        selectedColor: String,
        onSelect: @escaping (BotAvatarStyle, String) -> Void,
        onClose: @escaping () -> Void
    ) {
        self.selectedStyle = selectedStyle
        self.selectedColor = selectedColor
        self.onSelect = onSelect
        self.onClose = onClose

        let meta = SeedData.botAvatarStyles.first { $0.style == selectedStyle } ?? SeedData.botAvatarStyles[0]
        _pickedStyle = State(initialValue: selectedStyle)
        _pickedColor = State(initialValue: selectedColor)
        _hasCustomColor = State(initialValue: selectedColor.uppercased() != meta.defaultColor.uppercased())
    }

    private var pickedMeta: BotAvatarMeta {
        SeedData.botAvatarStyles.first { $0.style == pickedStyle } ?? SeedData.botAvatarStyles[0]
    }

    private var filteredStyles: [BotAvatarMeta] {
        if let cat = categoryFilter {
            return SeedData.botAvatarStyles.filter { $0.category == cat }
        }
        return SeedData.botAvatarStyles
    }

    public var body: some View {
        let meta = pickedMeta
        let categoryLabel = SeedData.botAvatarCategories.first { $0.key == meta.category }?.label ?? ""

        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("选择萌宠矢量头像（50 款）")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloIconButton(icon: .CLOSE, size: 14, action: onClose)
            }

            // Live Hero Preview Card
            HStack(spacing: 16) {
                BotAvatarView(style: pickedStyle, color: pickedColor, size: 64)
                VStack(alignment: .leading, spacing: 4) {
                    Text(meta.label)
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    HStack(spacing: 8) {
                        Text(categoryLabel)
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.textSecondary)
                        Text(pickedColor.uppercased())
                            .font(.system(size: MiloTypography.xs, design: .monospaced))
                            .foregroundStyle(palette.textMuted)
                            .padding(.horizontal, 7)
                            .frame(height: 20)
                            .background(palette.bgSurface, in: Capsule())
                    }
                }
                Spacer()
            }
            .padding(14)
            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(palette.border, lineWidth: 1))

            // 10 Curated Swatches + Reset to Default Color
            HStack(spacing: 8) {
                ForEach(curatedBotAvatarColors, id: \.self) { hex in
                    let isSel = pickedColor.uppercased() == hex.uppercased()
                    Button {
                        pickedColor = hex
                        hasCustomColor = true
                    } label: {
                        ZStack {
                            Circle()
                                .fill(Color(hex: hex))
                                .frame(width: 24, height: 24)
                                .overlay(
                                    Circle()
                                        .stroke(isSel ? palette.textPrimary : palette.border, lineWidth: isSel ? 2.2 : 1)
                                        .padding(-2)
                                )
                            if isSel {
                                MiloIconView(.CHECK, size: 13, lineWidth: 2.2)
                                    .foregroundStyle(.white)
                            }
                        }
                        .frame(width: 28, height: 28)
                    }
                    .buttonStyle(.miloPlain)
                }

                Spacer()

                Button("默认色") {
                    pickedColor = meta.defaultColor
                    hasCustomColor = false
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.xs, weight: .medium))
                .foregroundStyle(hasCustomColor ? palette.accent : palette.textMuted)
                .padding(.horizontal, 10)
                .frame(height: 26)
                .background(palette.bgElevated, in: Capsule())
            }

            // Category Filter Tabs (全部 50 + 5 Categories)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    MiloPillButton(title: "全部 50", isActive: categoryFilter == nil) {
                        categoryFilter = nil
                    }
                    ForEach(SeedData.botAvatarCategories, id: \.key) { cat in
                        MiloPillButton(title: cat.label, isActive: categoryFilter == cat.key) {
                            categoryFilter = cat.key
                        }
                    }
                }
            }

            // 5-Column Borderless Mascot Grid
            ScrollView {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 10), count: 5), spacing: 10) {
                    ForEach(filteredStyles) { item in
                        let active = item.style == pickedStyle
                        let previewHex = (active || hasCustomColor) ? pickedColor : item.defaultColor
                        Button {
                            pickedStyle = item.style
                            if !hasCustomColor {
                                pickedColor = item.defaultColor
                            }
                        } label: {
                            VStack(spacing: 6) {
                                BotAvatarView(style: item.style, color: previewHex, size: 48)
                                Text(item.label)
                                    .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .regular))
                                    .foregroundStyle(active ? palette.accent : palette.textPrimary)
                                    .lineLimit(1)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 8)
                            .padding(.horizontal, 4)
                            .background(active ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .stroke(active ? palette.accent : Color.clear, lineWidth: 1.5)
                            )
                        }
                        .buttonStyle(.miloPlain)
                    }
                }
                .padding(.vertical, 2)
            }
            .frame(height: 310)

            HStack {
                Spacer()
                Button("取消", action: onClose)
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.base))
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))

                Button("确认使用「\(meta.label)」") {
                    onSelect(pickedStyle, pickedColor)
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.bgSurface)
                .padding(.horizontal, 16)
                .frame(height: 36)
                .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }
        }
        .padding(20)
        .frame(width: 590)
        .foregroundStyle(palette.textPrimary)
        .miloSheetChrome()
    }
}

// MARK: - Group Profile & Topic/Member Management

public struct GroupProfileView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore
    public let conv: BotConversation

    @State private var titleDraft: String
    @State private var memberQuery = ""
    @State private var historyQuery = ""
    @State private var historyFilter: BotHistoryFilter = .ALL
    @State private var historyLimit = 40
    @State private var newTopicDraft = ""
    @State private var editingTopicId: String? = nil
    @State private var editingTopicTitle = ""
    @State private var confirmClearGroup = false
    @State private var confirmDeleteGroup = false
    @State private var deletingTopic: (convId: String, topicId: String, title: String)? = nil

    public init(store: AppStore, conv: BotConversation) {
        self.store = store
        self.conv = conv
        _titleDraft = State(initialValue: conv.title)
    }

    public var body: some View {
        let members = conv.memberBotIds.compactMap { store.botById($0) }
        let history = store.queryGroupChatHistory(conversationId: conv.id, query: historyQuery, filter: historyFilter)
        let filteredAllBots: [BotContact] = {
            let q = memberQuery.trimmingCharacters(in: .whitespacesAndNewlines)
            if q.isEmpty { return store.state.bots }
            return store.state.bots.filter {
                FuzzyMatcher.score(query: q, candidate: $0.name) > 0
                    || FuzzyMatcher.score(query: q, candidate: $0.roleTag) > 0
            }
        }()

        VStack(spacing: 0) {
            HStack(spacing: 10) {
                MiloPillButton(title: "返回群聊", icon: .BACK) { store.backToBotChat() }
                Text("团队群资料与协作模式")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloIconButton(
                    icon: .PIN,
                    size: 15,
                    isActive: conv.isPinned,
                    helpText: conv.isPinned ? "取消置顶" : "置顶群聊"
                ) {
                    store.toggleBotConversationPinned(conv.id)
                }
            }
            .padding(.horizontal, 20)
            .frame(height: 52)
            .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    // Group Header Card
                    MiloSurfaceCard(padding: 18) {
                        HStack(spacing: 16) {
                            GroupMosaicAvatarView(members: members, size: 58)
                            VStack(alignment: .leading, spacing: 8) {
                                HStack(spacing: 8) {
                                    TextField("群聊名称", text: $titleDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                                        .padding(.horizontal, 10)
                                        .frame(height: 36)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                                        .onSubmit { saveTitle() }

                                    if titleDraft.trimmingCharacters(in: .whitespacesAndNewlines) != conv.title {
                                        Button("保存名称") { saveTitle() }
                                            .buttonStyle(.miloPlain)
                                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                                            .foregroundStyle(palette.bgSurface)
                                            .padding(.horizontal, 12)
                                            .frame(height: 36)
                                            .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    }
                                }

                                HStack(spacing: 12) {
                                    Text("\(members.count) 位成员 · \(SeedData.groupDiscussionMeta(conv.discussionMode).label)")
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textSecondary)
                                    Spacer()
                                    HStack(spacing: 6) {
                                        Text("置顶")
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textSecondary)
                                        MiloSwitch(isOn: conv.isPinned) {
                                            store.toggleBotConversationPinned(conv.id)
                                        }
                                        Text("免打扰")
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textSecondary)
                                        MiloSwitch(isOn: conv.isMuted) {
                                            store.toggleBotConversationMuted(conv.id)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Discussion Modes Card
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("讨论协作模式")
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                            ForEach(GroupDiscussionMode.allCases, id: \.self) { mode in
                                let meta = SeedData.groupDiscussionMeta(mode)
                                let active = conv.discussionMode == mode
                                Button {
                                    store.setGroupDiscussionMode(conv.id, mode: mode)
                                } label: {
                                    HStack(spacing: 10) {
                                        MiloIconView(.SPARKLE, size: 15)
                                            .foregroundStyle(active ? palette.accent : palette.textMuted)
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(meta.label)
                                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                                .foregroundStyle(palette.textPrimary)
                                            Text(meta.description)
                                                .font(.system(size: MiloTypography.sm))
                                                .foregroundStyle(palette.textSecondary)
                                        }
                                        Spacer()
                                        MiloCheckCircle(checked: active)
                                    }
                                    .padding(11)
                                    .background(active ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(active ? palette.accent : Color.clear, lineWidth: 1))
                                }
                                .buttonStyle(.miloPlain)
                            }
                        }
                    }

                    // Topics Management Card
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("群内话题 (\(conv.topics.count))")
                                .font(.system(size: MiloTypography.base, weight: .semibold))

                            ForEach(conv.topics) { topic in
                                HStack(spacing: 8) {
                                    if editingTopicId == topic.id {
                                        TextField("话题标题", text: $editingTopicTitle)
                                            .textFieldStyle(.plain)
                                            .font(.system(size: MiloTypography.sm))
                                            .padding(.horizontal, 8)
                                            .frame(height: 30)
                                            .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 7))
                                        Button("保存") {
                                            _ = store.renameGroupTopic(conv.id, topicId: topic.id, newTitle: editingTopicTitle)
                                            editingTopicId = nil
                                        }
                                        .buttonStyle(.miloPlain)
                                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                                        .foregroundStyle(palette.accent)
                                        Button("取消") { editingTopicId = nil }
                                            .buttonStyle(.miloPlain)
                                            .font(.system(size: MiloTypography.xs))
                                    } else {
                                        Button {
                                            store.openBotConversation(conv.id, targetTopicId: topic.id)
                                        } label: {
                                            HStack(spacing: 8) {
                                                Text("#\(topic.title)")
                                                    .font(.system(size: MiloTypography.sm, weight: conv.activeTopicId == topic.id ? .semibold : .medium))
                                                    .foregroundStyle(conv.activeTopicId == topic.id ? palette.accent : palette.textPrimary)
                                                Spacer()
                                                Text("\(topic.messages.count) 条消息")
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.textMuted)
                                            }
                                            .frame(maxWidth: .infinity, minHeight: 34, alignment: .leading)
                                        }
                                        .buttonStyle(.miloPlain)

                                        MiloIconButton(icon: .EDIT, size: 13, helpText: "重命名话题") {
                                            editingTopicTitle = topic.title
                                            editingTopicId = topic.id
                                        }
                                        if conv.topics.count > 1 {
                                            MiloIconButton(icon: .TRASH, size: 13, helpText: "删除话题") {
                                                deletingTopic = (conv.id, topic.id, topic.title)
                                            }
                                        }
                                    }
                                }
                                .padding(.horizontal, 10)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                            }

                            HStack(spacing: 8) {
                                TextField("新建群话题标题…", text: $newTopicDraft)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.sm))
                                    .padding(.horizontal, 10)
                                    .frame(height: 34)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                                MiloPillButton(title: "新建话题", icon: .PLUS) {
                                    store.createGroupTopic(conv.id, title: newTopicDraft)
                                    newTopicDraft = ""
                                }
                            }
                        }
                    }

                    // Group Members Grid Card
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Text("群成员管理 (\(conv.memberBotIds.count))")
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                Spacer()
                                HStack(spacing: 6) {
                                    MiloIconView(.SEARCH, size: 13).foregroundStyle(palette.textMuted)
                                    TextField("筛选联系人…", text: $memberQuery)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm))
                                }
                                .padding(.horizontal, 9)
                                .frame(width: 190, height: 30)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                            }

                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 190), spacing: 8)], spacing: 8) {
                                ForEach(filteredAllBots) { bot in
                                    let joined = conv.memberBotIds.contains(bot.id)
                                    HStack(spacing: 8) {
                                        Button {
                                            store.openBotProfile(bot.id, pushHistory: true)
                                        } label: {
                                            HStack(spacing: 8) {
                                                BotAvatarView(style: bot.avatarStyle, color: bot.avatarColor, size: 28)
                                                VStack(alignment: .leading, spacing: 1) {
                                                    Text(bot.name)
                                                        .font(.system(size: MiloTypography.sm, weight: .medium))
                                                        .foregroundStyle(palette.textPrimary)
                                                        .lineLimit(1)
                                                    Text(bot.roleTag)
                                                        .font(.system(size: MiloTypography.xs))
                                                        .foregroundStyle(palette.textMuted)
                                                        .lineLimit(1)
                                                }
                                                Spacer(minLength: 4)
                                            }
                                            .contentShape(Rectangle())
                                        }
                                        .buttonStyle(.miloPlain)
                                        .help("查看 \(bot.name) 资料")

                                        Button {
                                            var next = conv.memberBotIds
                                            if joined {
                                                if next.count > 1 { next.removeAll { $0 == bot.id } }
                                            } else {
                                                next.append(bot.id)
                                            }
                                            store.updateGroupMembers(conv.id, memberBotIds: next)
                                        } label: {
                                            MiloCheckCircle(checked: joined)
                                                .frame(width: 24, height: 24)
                                                .contentShape(Rectangle())
                                        }
                                        .buttonStyle(.miloPlain)
                                        .help(joined ? "移出群聊" : "加入群聊")
                                    }
                                    .padding(9)
                                    .background(joined ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(joined ? palette.accent : Color.clear, lineWidth: 1))
                                }
                            }
                        }
                    }

                    // Group History Search Card
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("群聊天记录检索 (\(history.count))")
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                            HStack(spacing: 8) {
                                HStack(spacing: 7) {
                                    MiloIconView(.SEARCH, size: 14).foregroundStyle(palette.textMuted)
                                    TextField("搜索群内发言…", text: $historyQuery)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.base))
                                }
                                .padding(.horizontal, 10)
                                .frame(height: 34)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))

                                ForEach([
                                    (BotHistoryFilter.ALL, "全部"),
                                    (.MEDIA, "媒体"),
                                    (.FILES, "文件"),
                                    (.CODE, "代码")
                                ], id: \.0) { f, label in
                                    MiloPillButton(title: label, isActive: historyFilter == f) {
                                        historyFilter = f
                                    }
                                }
                            }

                            if history.isEmpty {
                                Text("暂无匹配的群聊记录")
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(palette.textMuted)
                                    .padding(.vertical, 6)
                            } else {
                                ForEach(history.prefix(historyLimit)) { item in
                                    Button {
                                        store.openBotConversation(item.conversationId, targetTopicId: item.topicId, highlightBubbleId: item.bubble.id)
                                    } label: {
                                        HStack(spacing: 9) {
                                            if let sp = item.speakerBot {
                                                BotAvatarView(style: sp.avatarStyle, color: sp.avatarColor, size: 24)
                                            }
                                            Text("\(item.senderName)：\(item.previewText)")
                                                .font(.system(size: MiloTypography.sm))
                                                .foregroundStyle(palette.textPrimary)
                                                .lineLimit(1)
                                            Spacer()
                                            if let tTitle = item.topicTitle {
                                                Text("#\(tTitle)")
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.accent)
                                            }
                                        }
                                        .padding(9)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    }
                                    .buttonStyle(.miloPlain)
                                }

                                if history.count > historyLimit {
                                    Button("加载更多（剩余 \(history.count - historyLimit) 条）") {
                                        historyLimit += 40
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.accent)
                                    .frame(maxWidth: .infinity)
                                    .frame(height: 32)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                }
                            }
                        }
                    }

                    HStack {
                        Button("清空群记录") {
                            confirmClearGroup = true
                        }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.base, weight: .medium))
                        .foregroundStyle(palette.textSecondary)
                        .padding(.horizontal, 14)
                        .frame(height: 36)
                        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))

                        Spacer()

                        Button("解散协同群") {
                            confirmDeleteGroup = true
                        }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.danger)
                        .padding(.horizontal, 14)
                        .frame(height: 36)
                        .background(palette.dangerSoft, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    }
                }
                .frame(maxWidth: 820)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgChat)
        .onChange(of: conv.id) { _, _ in
            titleDraft = conv.title
            historyLimit = 40
        }
        .onChange(of: conv.title) { _, next in
            titleDraft = next
        }
        .onChange(of: historyQuery) { _, _ in
            historyLimit = 40
        }
        .onChange(of: historyFilter) { _, _ in
            historyLimit = 40
        }
        .alert("清空全部话题消息？", isPresented: $confirmClearGroup) {
            Button("确认清空", role: .destructive) {
                store.clearGroupChatHistory(conv.id)
                store.showToast("已清空群聊记录")
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("该群所有话题下的历史发言都将被清空。")
        }
        .alert("解散协同群「\(store.conversationDisplayName(conv))」？", isPresented: $confirmDeleteGroup) {
            Button("解散并删除", role: .destructive) {
                store.deleteBotConversation(conv.id)
                store.showToast("已解散群聊")
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("群聊及其话题记录将被移除，但各成员助手仍会保留在联系人列表中。")
        }
        .alert(
            deletingTopic.map { "删除群话题「#\($0.title)」？" } ?? "删除群话题",
            isPresented: Binding(
                get: { deletingTopic != nil },
                set: { if !$0 { deletingTopic = nil } }
            ),
            presenting: deletingTopic
        ) { target in
            Button("确认删除", role: .destructive) {
                store.deleteGroupTopic(target.convId, topicId: target.topicId)
                store.showToast("已删除话题「#\(target.title)」")
                deletingTopic = nil
            }
            Button("取消", role: .cancel) {
                deletingTopic = nil
            }
        } message: { _ in
            Text("该话题下的群内讨论记录将被永久删除。")
        }
    }

    private func saveTitle() {
        if store.renameBotConversation(conv.id, newTitle: titleDraft) {
            store.showToast("已更新群名称")
        }
    }
}

// MARK: - Create Bot Form View (Preserves Custom Avatar Swatch + Unified Popovers)

public struct CreateBotView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore

    @State private var name = ""
    @State private var roleTag = ""
    @State private var providerName: String
    @State private var modelName: String
    @State private var effort: ReasoningEffort = .HIGH
    @State private var permission: ModelPermission = .APPROVAL
    @State private var fastMode = false
    @State private var hostId = ""
    @State private var roleKind: BotRoleKind = .SPECIALIST
    @State private var soul = ""
    @State private var autoUpdateMemory = true
    @State private var cronEnabled = false
    @State private var selectedCronPreset = botCronPresets[0]
    @State private var avatarStyle: BotAvatarStyle = SeedData.botAvatarStyles[0].style
    @State private var avatarColor: String = SeedData.botAvatarStyles[0].defaultColor
    @State private var showPicker = false
    @State private var showModelPopover = false
    @State private var showHostPopover = false

    public init(store: AppStore) {
        self.store = store
        _providerName = State(initialValue: store.state.defaultProviderName)
        _modelName = State(initialValue: store.state.defaultModelName)
    }

    private var avatarMeta: BotAvatarMeta {
        SeedData.botAvatarStyles.first { $0.style == avatarStyle } ?? SeedData.botAvatarStyles[0]
    }

    private var modelConfig: SessionModelConfig {
        SessionModelConfig(
            providerName: providerName,
            modelName: modelName,
            reasoningEffort: effort,
            permission: permission,
            fastMode: fastMode,
            planMode: false,
            multiAgentMode: false
        )
    }

    public var body: some View {
        let resolvedHost = store.hostById(hostId.isEmpty ? store.currentHostId() : hostId)

        VStack(spacing: 0) {
            HStack(spacing: 10) {
                MiloPillButton(title: "取消", icon: .BACK) { store.backToBotChat() }
                Text("创建专属助手")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
            }
            .padding(.horizontal, 20)
            .frame(height: 52)
            .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    MiloSurfaceCard(padding: 20) {
                        VStack(alignment: .leading, spacing: 16) {
                            HStack(spacing: 16) {
                                Button { showPicker = true } label: {
                                    BotAvatarView(style: avatarStyle, color: avatarColor, size: 68)
                                }
                                .buttonStyle(.miloPlain)

                                VStack(alignment: .leading, spacing: 4) {
                                    Text("\(avatarMeta.label) · \(avatarColor.uppercased())")
                                        .font(.system(size: MiloTypography.base, weight: .semibold))
                                        .foregroundStyle(palette.textPrimary)
                                    Text("支持 50 款无边框萌宠造型与 10 种质感配色")
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textSecondary)
                                }

                                Spacer()

                                MiloPillButton(title: "更换造型", icon: .EDIT) {
                                    showPicker = true
                                }
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                Text("基本信息")
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)

                                TextField("助手名称（如 Rust 性能优化官）", text: $name)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.base))
                                    .padding(11)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))

                                TextField("专业职能定位（如 内存安全审查）", text: $roleTag)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.base))
                                    .padding(11)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                Text("角色类型")
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)

                                HStack(spacing: 10) {
                                    roleKindCard(
                                        kind: .SPECIALIST,
                                        title: "专业执行者",
                                        subtitle: "聚焦特定技术栈与工作区任务",
                                        icon: .BOT
                                    )
                                    roleKindCard(
                                        kind: .DISPATCHER,
                                        title: "幕僚长总控",
                                        subtitle: "拆解目标、并行派工单并追踪验收",
                                        icon: .SPARKLE
                                    )
                                }
                            }

                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text("默认模型与权限")
                                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                                        .foregroundStyle(palette.textSecondary)
                                    MiloModelTriggerPill(config: modelConfig, showPermission: true) {
                                        showModelPopover.toggle()
                                    }
                                    .popover(isPresented: $showModelPopover, arrowEdge: .bottom) {
                                        ModelSelectorPopoverView(config: modelConfig, store: store) { prov, mod, eff, perm, fast in
                                            providerName = prov
                                            modelName = mod
                                            effort = eff
                                            permission = perm
                                            fastMode = fast
                                        } onClose: {
                                            showModelPopover = false
                                        }
                                        .miloPopoverChrome()
                                    }
                                }

                                Spacer()

                                if let resolvedHost {
                                    VStack(alignment: .trailing, spacing: 6) {
                                        Text("运行宿主机")
                                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                                            .foregroundStyle(palette.textSecondary)
                                        Button {
                                            showHostPopover.toggle()
                                        } label: {
                                            HStack(spacing: 6) {
                                                HostOsIconView(os: resolvedHost.osKind, size: 14)
                                                Text(resolvedHost.name)
                                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                                MiloIconView(.CHEVRON_DOWN, size: 13).foregroundStyle(palette.textMuted)
                                            }
                                            .foregroundStyle(palette.textPrimary)
                                            .padding(.horizontal, 11)
                                            .frame(height: 30)
                                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                                            .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(palette.border, lineWidth: 1))
                                        }
                                        .buttonStyle(.miloPlain)
                                        .popover(isPresented: $showHostPopover, arrowEdge: .bottom) {
                                            VStack(spacing: 2) {
                                                ForEach(store.state.connectedDevices) { d in
                                                    MiloPopoverMenuRow(
                                                        title: d.name,
                                                        subtitle: "\(d.platform) · \(d.statusLabel)",
                                                        isSelected: resolvedHost.id == d.id,
                                                        leading: { HostOsIconView(os: d.osKind, size: 15) }
                                                    ) {
                                                        hostId = d.id
                                                        showHostPopover = false
                                                    }
                                                }
                                            }
                                            .padding(6)
                                            .frame(width: 248)
                                            .miloPopoverChrome()
                                        }
                                    }
                                }
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                Text("SOUL.md 人设指令（可选）")
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)
                                TextEditor(text: $soul)
                                    .scrollContentBackground(.hidden)
                                    .font(.system(size: MiloTypography.base))
                                    .foregroundStyle(palette.textPrimary)
                                    .frame(minHeight: 80, maxHeight: 140)
                                    .padding(10)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                            }

                            HStack {
                                Text("自动沉淀 MEMORY.md")
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                                Spacer()
                                MiloSwitch(isOn: autoUpdateMemory) { autoUpdateMemory.toggle() }
                            }

                            HStack {
                                Text("启用定时主动汇报")
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                                Spacer()
                                MiloSwitch(isOn: cronEnabled) { cronEnabled.toggle() }
                            }

                            if cronEnabled {
                                LazyVGrid(columns: [GridItem(.adaptive(minimum: 168), spacing: 6)], alignment: .leading, spacing: 6) {
                                    ForEach(botCronPresets, id: \.self) { preset in
                                        MiloPillButton(title: preset, isActive: selectedCronPreset == preset) {
                                            selectedCronPreset = preset
                                        }
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                    }
                                }
                            }

                            HStack {
                                Spacer()
                                Button("创建并开始对话") {
                                    store.createBot(
                                        name: name,
                                        roleTag: roleTag,
                                        model: modelName,
                                        roleKind: roleKind,
                                        hostId: resolvedHost?.id,
                                        providerName: providerName,
                                        permission: permission,
                                        cronLabel: cronEnabled ? selectedCronPreset : nil,
                                        soulPrompt: soul,
                                        avatarStyle: avatarStyle,
                                        avatarColor: avatarColor,
                                        effort: effort,
                                        fastMode: fastMode,
                                        autoUpdateMemory: autoUpdateMemory
                                    )
                                }
                                .buttonStyle(.miloPlain)
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.bgSurface)
                                .padding(.horizontal, 18)
                                .frame(height: 38)
                                .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                            }
                        }
                    }
                }
                .frame(maxWidth: 700)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgChat)
        .sheet(isPresented: $showPicker) {
            AvatarPickerSheet(selectedStyle: avatarStyle, selectedColor: avatarColor) { style, color in
                avatarStyle = style
                avatarColor = color
                showPicker = false
            } onClose: {
                showPicker = false
            }
            .environment(\.miloPalette, palette)
            .miloSheetChrome()
        }
    }

    @ViewBuilder
    private func roleKindCard(kind: BotRoleKind, title: String, subtitle: String, icon: MiloIcon) -> some View {
        let active = roleKind == kind
        Button {
            roleKind = kind
        } label: {
            HStack(spacing: 10) {
                MiloIconView(icon, size: 17)
                    .foregroundStyle(active ? palette.accent : palette.textSecondary)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                    Text(subtitle)
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textMuted)
                        .lineLimit(1)
                }
                Spacer(minLength: 4)
                if active { MiloCheckCircle(checked: true) }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(active ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 11, style: .continuous).stroke(active ? palette.accent : palette.border, lineWidth: 1))
        }
        .buttonStyle(.miloPlain)
    }
}

// MARK: - Create Group View

public struct CreateGroupView: View {
    @Environment(\.miloPalette) private var palette
    @Bindable public var store: AppStore

    @State private var title = ""
    @State private var memberQuery = ""
    @State private var mode: GroupDiscussionMode = .PARALLEL
    @State private var selectedOrder: [String]

    public init(store: AppStore) {
        self.store = store
        let validIds = Set(store.state.bots.map(\.id))
        let preferred = ["bot_arch", "bot_ui", "bot_git"].filter { validIds.contains($0) }
        let initialSelection = preferred.count >= 2
            ? preferred
            : Array(store.state.bots.prefix(3).map(\.id))
        _selectedOrder = State(initialValue: initialSelection)
    }

    public var body: some View {
        let filteredBots: [BotContact] = {
            let q = memberQuery.trimmingCharacters(in: .whitespacesAndNewlines)
            if q.isEmpty { return store.state.bots }
            return store.state.bots.filter {
                FuzzyMatcher.score(query: q, candidate: $0.name) > 0
                    || FuzzyMatcher.score(query: q, candidate: $0.roleTag) > 0
            }
        }()

        VStack(spacing: 0) {
            HStack(spacing: 10) {
                MiloPillButton(title: "取消", icon: .BACK) { store.backToBotChat() }
                Text("组建多 Bot 团队群")
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
            }
            .padding(.horizontal, 20)
            .frame(height: 52)
            .background(palette.bgChat.ignoresSafeArea(.container, edges: .top))
            .overlay(alignment: .bottom) { Rectangle().fill(palette.border).frame(height: 1) }

            ScrollView {
                MiloSurfaceCard(padding: 20) {
                    VStack(alignment: .leading, spacing: 16) {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("群聊名称")
                                .font(.system(size: MiloTypography.sm, weight: .semibold))
                                .foregroundStyle(palette.textSecondary)
                            TextField("输入群聊标题（可选）…", text: $title)
                                .textFieldStyle(.plain)
                                .font(.system(size: MiloTypography.base))
                                .padding(11)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                        }

                        VStack(alignment: .leading, spacing: 8) {
                            Text("讨论协作模式")
                                .font(.system(size: MiloTypography.sm, weight: .semibold))
                                .foregroundStyle(palette.textSecondary)
                            LazyVGrid(columns: [GridItem(.flexible(), spacing: 8), GridItem(.flexible(), spacing: 8)], spacing: 8) {
                                ForEach(GroupDiscussionMode.allCases, id: \.self) { m in
                                    let meta = SeedData.groupDiscussionMeta(m)
                                    let active = mode == m
                                    Button {
                                        mode = m
                                    } label: {
                                        HStack(spacing: 8) {
                                            MiloIconView(.SPARKLE, size: 14)
                                                .foregroundStyle(active ? palette.accent : palette.textMuted)
                                            VStack(alignment: .leading, spacing: 2) {
                                                Text(meta.label)
                                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                                    .foregroundStyle(palette.textPrimary)
                                                Text(meta.description)
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.textMuted)
                                                    .lineLimit(2)
                                            }
                                            Spacer(minLength: 4)
                                            if active { MiloCheckCircle(checked: true) }
                                        }
                                        .padding(10)
                                        .frame(maxWidth: .infinity, minHeight: 62, alignment: .leading)
                                        .background(active ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(active ? palette.accent : palette.border, lineWidth: 1))
                                    }
                                    .buttonStyle(.miloPlain)
                                }
                            }
                        }

                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Text("选择群成员 · 已选 \(selectedOrder.count) 位")
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)
                                Spacer()
                                HStack(spacing: 6) {
                                    MiloIconView(.SEARCH, size: 13).foregroundStyle(palette.textMuted)
                                    TextField("筛选助手…", text: $memberQuery)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm))
                                }
                                .padding(.horizontal, 9)
                                .frame(width: 170, height: 28)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))

                                let allSelected = !store.state.bots.isEmpty && selectedOrder.count == store.state.bots.count
                                Button(allSelected ? "清空" : "全选") {
                                    if allSelected {
                                        selectedOrder.removeAll()
                                    } else {
                                        selectedOrder = store.state.bots.map(\.id)
                                    }
                                }
                                .buttonStyle(.miloPlain)
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.accent)
                            }

                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 185), spacing: 8)], spacing: 8) {
                                ForEach(filteredBots) { bot in
                                    let chosenIndex = selectedOrder.firstIndex(of: bot.id)
                                    let chosen = chosenIndex != nil
                                    Button {
                                        if let idx = chosenIndex {
                                            selectedOrder.remove(at: idx)
                                        } else {
                                            selectedOrder.append(bot.id)
                                        }
                                    } label: {
                                        HStack(spacing: 9) {
                                            BotAvatarView(style: bot.avatarStyle, color: bot.avatarColor, size: 28)
                                            VStack(alignment: .leading, spacing: 1) {
                                                Text(bot.name)
                                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                                    .foregroundStyle(palette.textPrimary)
                                                    .lineLimit(1)
                                                Text(bot.roleTag)
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.textMuted)
                                                    .lineLimit(1)
                                            }
                                            Spacer()
                                            if let chosenIndex {
                                                Text("#\(chosenIndex + 1)")
                                                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                                                    .foregroundStyle(palette.accent)
                                            }
                                            MiloCheckCircle(checked: chosen)
                                        }
                                        .padding(9)
                                        .background(chosen ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(chosen ? palette.accent : Color.clear, lineWidth: 1))
                                    }
                                    .buttonStyle(.miloPlain)
                                }
                            }
                        }

                        HStack {
                            if selectedOrder.count < 2 {
                                Text("请至少选择 2 位助手组建团队群")
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.warning)
                            }
                            Spacer()
                            Button("创建并进入群聊") {
                                guard selectedOrder.count >= 2 else { return }
                                store.createBotGroup(title: title, memberBotIds: selectedOrder, mode: mode)
                            }
                            .buttonStyle(.miloPlain)
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.bgSurface)
                            .padding(.horizontal, 18)
                            .frame(height: 38)
                            .background(
                                palette.textPrimary.opacity(selectedOrder.count >= 2 ? 1 : 0.35),
                                in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                            )
                            .disabled(selectedOrder.count < 2)
                        }
                    }
                }
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgChat)
        .onChange(of: store.state.bots.map(\.id)) { _, validList in
            let validSet = Set(validList)
            selectedOrder.removeAll { !validSet.contains($0) }
        }
    }
}
