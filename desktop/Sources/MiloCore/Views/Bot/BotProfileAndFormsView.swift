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

private func isCronTokenField(_ tok: String) -> Bool {
    !tok.isEmpty && tok.allSatisfy { ch in
        (ch >= "0" && ch <= "9") || ch == "*" || ch == "/" || ch == "-" || ch == ","
    }
}

private func isFiveFieldCronExpr(_ expr: String) -> Bool {
    let parts = expr.split(whereSeparator: { $0.isWhitespace }).map(String.init)
    return parts.count == 5 && parts.allSatisfy(isCronTokenField)
}

private func humanizeFiveFieldCron(_ expr: String, isEnglish: Bool) -> String {
    let parts = expr.split(whereSeparator: { $0.isWhitespace }).map(String.init)
    guard parts.count == 5, parts.allSatisfy(isCronTokenField) else { return expr }
    let (minF, hourF, domF, monF, dowF) = (parts[0], parts[1], parts[2], parts[3], parts[4])

    if minF.hasPrefix("*/"), hourF == "*", domF == "*", monF == "*", dowF == "*",
       let n = Int(minF.dropFirst(2)), n > 0 {
        return isEnglish ? "Every \(n)m" : "每 \(n) 分钟"
    }
    let minVal = Int(minF)
    if hourF.hasPrefix("*/"), domF == "*", monF == "*", dowF == "*",
       let n = Int(hourF.dropFirst(2)), n > 0 {
        if let m = minVal, m > 0, m < 60 {
            let mm = String(format: "%02d", m)
            return isEnglish ? "Every \(n)h (:\(mm))" : "每 \(n) 小时 (:\(mm))"
        }
        return isEnglish ? "Every \(n)h" : "每 \(n) 小时"
    }
    if hourF == "*", domF == "*", monF == "*", dowF == "*" {
        if minVal == 0 { return isEnglish ? "Hourly" : "每小时整点" }
        if let m = minVal, m > 0, m < 60 {
            let mm = String(format: "%02d", m)
            return isEnglish ? "Hourly (:\(mm))" : "每小时 :\(mm)"
        }
        return isEnglish ? "Hourly" : "每小时"
    }
    if let m = minVal, let h = Int(hourF), (0..<60).contains(m), (0..<24).contains(h) {
        let hm = String(format: "%02d:%02d", h, m)
        if domF == "*", monF == "*" {
            if dowF == "*" { return isEnglish ? "Daily \(hm)" : "每天 \(hm)" }
            if dowF == "1-5" { return isEnglish ? "Weekdays \(hm)" : "工作日 \(hm)" }
            if ["0,6", "6,0", "6,7", "7,6", "6-7"].contains(dowF) {
                return isEnglish ? "Weekends \(hm)" : "周末 \(hm)"
            }
            let dowZh: [Int: String] = [0: "日", 7: "日", 1: "一", 2: "二", 3: "三", 4: "四", 5: "五", 6: "六"]
            let dowEn: [Int: String] = [0: "Sun", 7: "Sun", 1: "Mon", 2: "Tue", 3: "Wed", 4: "Thu", 5: "Fri", 6: "Sat"]
            let rawList = dowF.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            let nums = rawList.compactMap(Int.init)
            if !nums.isEmpty, nums.count == rawList.count {
                if isEnglish {
                    let joined = nums.compactMap { dowEn[$0] }.joined(separator: "/")
                    if !joined.isEmpty { return "\(joined) \(hm)" }
                } else {
                    let joined = nums.compactMap { dowZh[$0] }.joined(separator: "、")
                    if !joined.isEmpty { return "每周\(joined) \(hm)" }
                }
            }
        }
        if let domVal = Int(domF), (1...31).contains(domVal), dowF == "*" {
            if monF == "*" {
                return isEnglish ? "Monthly Day \(domVal) \(hm)" : "每月 \(domVal) 日 \(hm)"
            }
            if let monVal = Int(monF), (1...12).contains(monVal) {
                return isEnglish ? "Yearly \(monVal)/\(domVal) \(hm)" : "每年 \(monVal) 月 \(domVal) 日 \(hm)"
            }
        }
        return isEnglish ? "Scheduled \(hm)" : "定时 \(hm)"
    }
    return isEnglish ? "Scheduled" : "定时计划"
}

public func localizedBotCronPreset(_ raw: String, isEnglish: Bool = MiloL10n.isEnglish) -> String {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    if trimmed.isEmpty { return "" }
    if isFiveFieldCronExpr(trimmed) {
        return humanizeFiveFieldCron(trimmed, isEnglish: isEnglish)
    }
    for sep in [" · ", "·", " - ", " — "] {
        if let range = trimmed.range(of: sep) {
            let left = trimmed[..<range.lowerBound].trimmingCharacters(in: .whitespaces)
            let right = trimmed[range.upperBound...].trimmingCharacters(in: .whitespaces)
            if isFiveFieldCronExpr(left) {
                let human = humanizeFiveFieldCron(left, isEnglish: isEnglish)
                if right.isEmpty { return human }
                return "\(human) · \(isEnglish ? MiloL10n.localize(right) : right)"
            }
        }
    }
    let tokens = trimmed.split(whereSeparator: { $0.isWhitespace }).map(String.init)
    if tokens.count > 5 {
        let prefix = tokens.prefix(5).joined(separator: " ")
        if isFiveFieldCronExpr(prefix) {
            let rest = tokens.dropFirst(5).joined(separator: " ").trimmingCharacters(in: CharacterSet(charactersIn: "·-— "))
            let human = humanizeFiveFieldCron(prefix, isEnglish: isEnglish)
            if rest.isEmpty { return human }
            return "\(human) · \(isEnglish ? MiloL10n.localize(rest) : rest)"
        }
    }
    if !isEnglish { return trimmed }
    switch trimmed {
    case "每天 09:30 晨间简报": return "Daily 09:30 Morning Brief"
    case "每天 18:00 日终总结": return "Daily 18:00 Daily Summary"
    case "每 4 小时健康巡检": return "Every 4h Health Check"
    case "工作日 09:30 晨间拆解": return "Weekdays 09:30 Task Breakdown"
    default: return MiloL10n.localize(trimmed)
    }
}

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
    @State private var showScoutModelPopover = false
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
                MiloPillButton(title: L("返回", "Back"), icon: .BACK) {
                    store.backToBotChat()
                }
                Text(L("助手资料与记忆", "Bot Profile & Memory"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)

                Spacer()

                MiloIconButton(
                    icon: .PIN,
                    size: 15,
                    isActive: bot.isStarred,
                    helpText: bot.isStarred ? L("取消星标助手", "Unstar bot") : L("设为星标助手", "Star bot")
                ) {
                    let starred = store.toggleBotStarred(bot.id)
                    store.showToast(starred ? L("已设为星标助手", "Starred bot") : L("已取消星标", "Removed star"))
                }

                MiloPillButton(title: L("新建旁聊", "New Side Chat"), icon: .PLUS) {
                    newSideChatTitle = ""
                    newSideChatSoul = ""
                    showNewSideChatSheet = true
                }

                MiloPillButton(title: L("开启新会话", "New Thread"), icon: .PLUS) {
                    if let created = store.startNewConversationWithBot(bot.id) {
                        store.showToast(L("已开启「\(created.title)」", "Opened \"\(created.title)\""))
                    }
                }

                MiloPillButton(title: L("发消息", "Message"), icon: .CHAT, isActive: true) {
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
                                .help(L("点按戳一戳 \(bot.name) 表演随机动作", "Click to poke \(bot.name) for a random animation"))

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
                                .help(L("更换萌宠头像与配色", "Change mascot avatar & color"))
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                HStack(spacing: 8) {
                                    TextField(L("助手名称", "Bot name"), text: $nameDraft)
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
                                        Button(L("保存名称", "Save Name")) {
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
                                        Text(L("幕僚长总控", "Chief Dispatcher"))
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
                                    TextField(L("职能定位", "Role tag"), text: $roleTagDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, weight: .medium))
                                        .foregroundStyle(palette.textPrimary)
                                        .padding(.horizontal, 8)
                                        .frame(width: 150, height: 26)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: 7, style: .continuous).stroke(palette.border, lineWidth: 1))
                                        .onSubmit {
                                            if store.updateBotRoleTag(bot.id, roleTag: roleTagDraft) {
                                                store.showToast(L("已更新职能定位", "Updated role tag"))
                                            }
                                        }
                                    if roleTagDraft.trimmingCharacters(in: .whitespacesAndNewlines) != bot.roleTag {
                                        Button(L("保存职能", "Save Role")) {
                                            if store.updateBotRoleTag(bot.id, roleTag: roleTagDraft) {
                                                store.showToast(L("已更新职能定位", "Updated role tag"))
                                            }
                                        }
                                        .buttonStyle(.miloPlain)
                                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                                        .foregroundStyle(palette.accent)
                                    }
                                    Text("·")
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textMuted)
                                    Text(lastPokeActionLabel.map { L("「\($0)」 · 再戳换一个", "\"\($0)\" · Tap again") } ?? MiloL10n.localize(bot.statusText))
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
                                Text(L("这个助手要帮你做什么？（SOUL.md）", "What should this bot help with? (SOUL.md)"))
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                Spacer()
                                if soulDraft.trimmingCharacters(in: .whitespacesAndNewlines) != bot.soulPrompt.trimmingCharacters(in: .whitespacesAndNewlines) {
                                    Button(L("保存人设", "Save Persona")) {
                                        store.updateBotSoulPrompt(bot.id, soulPrompt: soulDraft)
                                        store.showToast(L("已保存 SOUL.md", "Saved SOUL.md"))
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.bgSurface)
                                    .padding(.horizontal, 12)
                                    .frame(height: 28)
                                    .background(palette.textPrimary, in: Capsule())
                                } else {
                                    Button(L("保存", "Save")) {
                                        store.updateBotSoulPrompt(bot.id, soulPrompt: soulDraft)
                                        store.showToast(L("已保存 SOUL.md", "Saved SOUL.md"))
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
                            Text(L("助手配置", "Bot Configuration"))
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)

                            // Model & Permission (Custom Popover, Zero Raw Picker)
                            profileConfigRow(L("主模型与权限", "Model & Permissions")) {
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
                                    Text(L(
                                        "当前主会话已单独覆盖模型为「\(primaryConv.sessionModelOverride ?? primaryConv.sessionProviderOverride ?? "")」",
                                        "Main thread currently overrides model to \"\(primaryConv.sessionModelOverride ?? primaryConv.sessionProviderOverride ?? "")\""
                                    ))
                                        .font(.system(size: MiloTypography.xs))
                                        .foregroundStyle(palette.textSecondary)
                                    Spacer()
                                    Button(L("清除会话覆盖", "Clear Override")) {
                                        if store.clearBotConversationModelOverride(primaryConv.id) {
                                            store.showToast(L("已恢复使用助手默认模型", "Restored bot default model"))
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
                                profileConfigRow(L("回复节奏", "Reply Rhythm")) {
                                    HStack(spacing: 6) {
                                        ForEach(BotReplyRhythm.allCases, id: \.self) { rhythm in
                                            let active = bot.replyRhythm == rhythm
                                            Button {
                                                if store.setBotReplyRhythm(bot.id, rhythm: rhythm) {
                                                    store.showToast(L("已切换为「\(rhythm.label)」", "Switched to \"\(rhythm.label)\""))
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
                            profileConfigRow(L("执行宿主机", "Execution Host")) {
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
                                            Text(MiloL10n.localize(host.statusLabel))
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
                                                subtitle: "\(d.platform) · \(MiloL10n.localize(d.statusLabel))",
                                                isSelected: bot.hostId == d.id,
                                                leading: {
                                                    HostOsIconView(os: d.osKind, size: 15)
                                                        .foregroundStyle(bot.hostId == d.id ? palette.accent : palette.textSecondary)
                                                }
                                            ) {
                                                store.updateBotProfileConfig(bot.id, hostId: d.id)
                                                showHostPopover = false
                                                store.showToast(L("已切换宿主机至「\(d.name)」", "Switched host to \"\(d.name)\""))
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
                                        Text(L("绑定工作区目录", "Bound Workspace Directory"))
                                            .font(.system(size: MiloTypography.sm, weight: .medium))
                                            .foregroundStyle(palette.textSecondary)
                                    }
                                    Spacer()
                                    if !store.state.projects.isEmpty {
                                        Button {
                                            showProjectPathPopover.toggle()
                                        } label: {
                                            HStack(spacing: 4) {
                                                Text(L("从项目选择", "Choose Project"))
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
                                                        store.showToast(L("已绑定项目路径「\(p.name)」", "Bound workspace path for \"\(p.name)\""))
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
                                    TextField(L("工作区目录路径…", "Workspace directory path…"), text: $workspaceDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm, design: .monospaced))
                                        .padding(.horizontal, 10)
                                        .frame(height: 34)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                                        .onSubmit {
                                            store.updateBotWorkspacePath(bot.id, workspacePath: workspaceDraft)
                                            store.showToast(L("已更新工作区路径", "Updated workspace path"))
                                        }

                                    Button(L("保存路径", "Save Path")) {
                                        store.updateBotWorkspacePath(bot.id, workspacePath: workspaceDraft)
                                        store.showToast(L("已更新工作区路径", "Updated workspace path"))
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
                                            Text(L("定时主动汇报", "Scheduled Proactive Reports"))
                                                .font(.system(size: MiloTypography.sm, weight: .medium))
                                                .foregroundStyle(palette.textPrimary)
                                            Text(bot.cronLabel.map { localizedBotCronPreset($0) } ?? L("未启用定时主动汇报，仅按需触发", "Off — responds on demand only"))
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
                                            MiloPillButton(title: localizedBotCronPreset(preset), isActive: currentCron == preset) {
                                                store.updateBotProfileConfig(bot.id, cronLabel: .some(preset))
                                            }
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                        }
                                    }
                                }
                            }

                            Rectangle().fill(palette.border).frame(height: 1)

                            proactivePulseSection

                            Rectangle().fill(palette.border).frame(height: 1)

                            profileConfigRow(L("星标置顶（优先展示在联系人顶部）", "Starred (Pin to top of contacts)")) {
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
                                Text(L("MEMORY.md · 长期记忆", "MEMORY.md · Long-Term Memory"))
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                Text(MiloL10n.localize(bot.memoryUpdatedAt))
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                                Spacer()
                                Text(L("自动沉淀", "Auto-Save"))
                                    .font(.system(size: MiloTypography.sm))
                                    .foregroundStyle(palette.textSecondary)
                                MiloSwitch(isOn: bot.autoUpdateMemory) {
                                    store.setBotAutoUpdateMemory(bot.id, enabled: !bot.autoUpdateMemory)
                                }

                                MiloPillButton(title: editingMemory ? L("预览", "Preview") : L("编辑", "Edit"), icon: editingMemory ? .EYE : .EDIT, isActive: editingMemory) {
                                    editingMemory.toggle()
                                }

                                if memoryDraft != bot.memoryMarkdown || editingMemory {
                                    Button(L("保存记忆", "Save Memory")) {
                                        store.updateBotMemoryMarkdown(bot.id, markdown: memoryDraft)
                                        store.showToast(L("已保存 MEMORY.md", "Saved MEMORY.md"))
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
                                            MiloIconButton(icon: .CLOSE, size: 12, helpText: L("移除该记忆条目", "Remove memory item")) {
                                                if store.removeBotMemory(bot.id, bullet: bullet) {
                                                    store.showToast(L("已移除记忆要点", "Removed memory item"))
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
                                TextField(L("快速写入一条长期记忆要点…", "Add a long-term memory note…"), text: $newMemoryDraft)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.sm))
                                    .padding(.horizontal, 10)
                                    .frame(height: 32)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(palette.border, lineWidth: 1))
                                    .onSubmit {
                                        if store.addBotMemory(bot.id, bullet: newMemoryDraft) {
                                            newMemoryDraft = ""
                                            store.showToast(L("已添加到 MEMORY.md", "Added to MEMORY.md"))
                                        }
                                    }

                                MiloPillButton(title: L("添加", "Add"), icon: .PLUS) {
                                    if store.addBotMemory(bot.id, bullet: newMemoryDraft) {
                                        newMemoryDraft = ""
                                        store.showToast(L("已添加到 MEMORY.md", "Added to MEMORY.md"))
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
                                Text(L("会话、旁聊与参与群聊", "Chats, Side Chats & Groups"))
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                Spacer()
                                MiloPillButton(title: L("开启旁聊", "New Side Chat"), icon: .PLUS) {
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
                                    Text(L("主对话", "Main Chat"))
                                        .font(.system(size: MiloTypography.base, weight: .medium))
                                        .foregroundStyle(palette.textPrimary)
                                    Spacer()
                                    let mainCount = primaryConv?.messages.count ?? 0
                                    Text(L("\(mainCount) 条消息", mainCount == 1 ? "1 message" : "\(mainCount) messages"))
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
                                                Text(L("\(sc.messages.count) 条消息", sc.messages.count == 1 ? "1 message" : "\(sc.messages.count) messages"))
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.textMuted)
                                            }
                                            .frame(maxWidth: .infinity, minHeight: 36, alignment: .leading)
                                        }
                                        .buttonStyle(.miloPlain)

                                        MiloIconButton(icon: .CHEVRON_UP, size: 13, helpText: L("上移旁聊", "Move side chat up")) {
                                            _ = store.moveBotSideChat(primaryConv.id, sideChatId: sc.id, delta: -1)
                                        }
                                        .disabled(idx == 0)
                                        .opacity(idx == 0 ? 0.35 : 1)

                                        MiloIconButton(icon: .CHEVRON_DOWN, size: 13, helpText: L("下移旁聊", "Move side chat down")) {
                                            _ = store.moveBotSideChat(primaryConv.id, sideChatId: sc.id, delta: 1)
                                        }
                                        .disabled(idx == primaryConv.sideChats.count - 1)
                                        .opacity(idx == primaryConv.sideChats.count - 1 ? 0.35 : 1)

                                        MiloIconButton(icon: .TRASH, size: 13, helpText: L("删除该旁聊", "Delete side chat")) {
                                            deletingSideChat = (primaryConv.id, sc.id, sc.title)
                                        }
                                    }
                                    .padding(.horizontal, 12)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                }
                            }

                            if !joinedGroups.isEmpty {
                                Text(L("所在团队群 (\(joinedGroups.count))", "Team Groups (\(joinedGroups.count))"))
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
                                            Text(L("\(grpMembers.count) 位成员", "\(grpMembers.count) members"))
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
                            Text(L("查找聊天记录 (\(historyResults.count))", "Search Chat History (\(historyResults.count))"))
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .foregroundStyle(palette.textPrimary)

                            HStack(spacing: 8) {
                                HStack(spacing: 7) {
                                    MiloIconView(.SEARCH, size: 14)
                                        .foregroundStyle(palette.textMuted)
                                    TextField(L("搜索历史内容、代码或文件名…", "Search messages, code, or filenames…"), text: $historyQuery)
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
                                    (BotHistoryFilter.ALL, L("全部", "All")),
                                    (.MEDIA, L("媒体", "Media")),
                                    (.FILES, L("文件", "Files")),
                                    (.CODE, L("代码", "Code"))
                                ], id: \.0) { f, label in
                                    MiloPillButton(title: label, isActive: historyFilter == f) {
                                        historyFilter = f
                                    }
                                }
                            }

                            if historyResults.isEmpty {
                                Text(L("暂无匹配的聊天记录", "No matching messages"))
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
                                                Text(BotTimeFormat.formatBubbleDisplayTime(item.bubble))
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
                                    Button(L("加载更多（剩余 \(historyResults.count - historyLimit) 条）", "Load more (\(historyResults.count - historyLimit) remaining)")) {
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
                        Button(L("清空聊天记录", "Clear Chat History")) {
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
                            Button(L("删除助手", "Delete Bot")) {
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
                    store.showToast(L("已更换头像", "Avatar updated"))
                } onClose: {
                    showAvatarPicker = false
                }
                ToastOverlayView(store: store)
            }
            .environment(\.miloPalette, palette)
            .environment(\.miloLanguage, store.effectiveLanguage)
            .miloSheetChrome()
        }
        .sheet(isPresented: $showNewSideChatSheet) {
            ZStack {
                VStack(alignment: .leading, spacing: 14) {
                    HStack {
                        Text(L("为「\(bot.name)」新建独立旁聊", "New Side Chat for \"\(bot.name)\""))
                            .font(.system(size: MiloTypography.lg, weight: .semibold))
                        Spacer()
                        MiloIconButton(icon: .CLOSE, size: 14) { showNewSideChatSheet = false }
                    }
                    TextField(L("旁聊标题…", "Side chat title…"), text: $newSideChatTitle)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.base))
                        .padding(10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                    TextField(L("旁聊临时人设提示词（可选）…", "Temporary persona prompt (optional)…"), text: $newSideChatSoul, axis: .vertical)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.base))
                        .lineLimit(2...4)
                        .padding(10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                    HStack {
                        Spacer()
                        Button(L("取消", "Cancel")) { showNewSideChatSheet = false }
                            .buttonStyle(.miloPlain)
                            .foregroundStyle(palette.textPrimary)
                            .padding(.horizontal, 14)
                            .frame(height: 34)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                        Button(L("创建并进入", "Create & Open")) {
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
            .environment(\.miloLanguage, store.effectiveLanguage)
            .miloSheetChrome()
        }
        .alert(L("清空「\(bot.name)」的所有聊天记录？", "Clear all chat history for \"\(bot.name)\"?"), isPresented: $confirmClearHistory) {
            Button(L("确认清空", "Clear History"), role: .destructive) {
                store.clearBotChatHistory(bot.id)
                store.showToast(L("已清空「\(bot.name)」聊天记录", "Cleared chat history for \"\(bot.name)\""))
            }
            Button(L("取消", "Cancel"), role: .cancel) {}
        } message: {
            Text(L("主聊与全部旁聊中的消息将被清空，但 SOUL.md 人设与 MEMORY.md 长期记忆会保留。", "Messages in main and side chats will be cleared, while SOUL.md and MEMORY.md are preserved."))
        }
        .alert(L("删除助手「\(bot.name)」？", "Delete bot \"\(bot.name)\"?"), isPresented: $confirmDeleteBot) {
            Button(L("确认删除", "Delete Bot"), role: .destructive) {
                store.deleteBot(bot.id)
                store.showToast(L("已移除「\(bot.name)」", "Removed \"\(bot.name)\""))
            }
            Button(L("取消", "Cancel"), role: .cancel) {}
        } message: {
            Text(L("删除后其单聊对话与历史记忆将被清除，关联团队群也会移除该成员。", "Its direct chat and memory will be removed, and it will be removed from team groups."))
        }
        .alert(
            deletingSideChat.map { L("删除旁聊「#\($0.title)」？", "Delete side chat \"#\($0.title)\"?") } ?? L("删除旁聊", "Delete Side Chat"),
            isPresented: Binding(
                get: { deletingSideChat != nil },
                set: { if !$0 { deletingSideChat = nil } }
            ),
            presenting: deletingSideChat
        ) { target in
            Button(L("确认删除", "Delete"), role: .destructive) {
                store.deleteBotSideChat(target.convId, sideChatId: target.sideChatId)
                store.showToast(L("已删除旁聊「#\(target.title)」", "Deleted side chat \"#\(target.title)\""))
                deletingSideChat = nil
            }
            Button(L("取消", "Cancel"), role: .cancel) {
                deletingSideChat = nil
            }
        } message: { _ in
            Text(L("该旁聊内的历史消息将被永久删除，不影响主聊与长期记忆。", "Messages in this side chat will be permanently deleted without affecting main chat or long-term memory."))
        }
        .onChange(of: bot.name) { _, newVal in nameDraft = newVal }
        .onChange(of: bot.roleTag) { _, newVal in roleTagDraft = newVal }
        .onChange(of: bot.soulPrompt) { _, newVal in soulDraft = newVal }
        .onChange(of: bot.workspacePath) { _, newVal in workspaceDraft = newVal }
    }

    @ViewBuilder
    private var proactivePulseSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                HStack(spacing: 6) {
                    MiloIconView(.SPARKLE, size: 15)
                        .foregroundStyle(palette.accent)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(bot.roleKind == .DISPATCHER ? L("CEO 主动脉搏（有用 · 有趣）", "CEO Proactive Pulse (Useful & Fun)") : L("主动脉搏（有用 · 有趣）", "Proactive Pulse (Useful & Fun)"))
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .foregroundStyle(palette.textPrimary)
                        Text(bot.proactiveMode.hint)
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                    }
                }
                Spacer()
                if bot.proactiveMode != .OFF {
                    MiloPillButton(title: L("试发一条", "Preview Now"), icon: .SPARKLE) {
                        store.triggerBotProactivePulse(bot.id)
                    }
                }
            }

            HStack(spacing: 6) {
                ForEach(BotProactiveMode.allCases, id: \.self) { mode in
                    let active = bot.proactiveMode == mode
                    Button {
                        store.updateBotProactiveConfig(bot.id, mode: mode)
                        store.showToast(L("主动脉搏已切换为「\(mode.label)」", "Proactive Pulse: \(mode.label)"))
                    } label: {
                        Text(mode.label)
                            .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                            .foregroundStyle(active ? palette.bgSurface : palette.textSecondary)
                            .padding(.horizontal, 12)
                            .frame(height: 28)
                            .background(active ? palette.textPrimary : palette.bgElevated, in: Capsule())
                    }
                    .buttonStyle(.miloPlain)
                }
            }

            if bot.proactiveMode != .OFF {
                proactiveDailyLimitRow
                proactiveScoutModelRow
                proactiveQuietHoursRow
            }
        }
    }

    @ViewBuilder
    private var proactiveDailyLimitRow: some View {
        let presets: [Int] = [1, 2, 3, 5, 8]
        profileConfigRow(L("每日主动条数上限", "Daily Message Limit")) {
            HStack(spacing: 6) {
                ForEach(presets, id: \.self) { count in
                    let active = bot.proactiveDailyLimit == count
                    Button {
                        store.updateBotProactiveConfig(bot.id, dailyLimit: count)
                    } label: {
                        Text(L("\(count)条", "\(count)"))
                            .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                            .foregroundStyle(active ? palette.bgSurface : palette.textSecondary)
                            .padding(.horizontal, 10)
                            .frame(height: 26)
                            .background(active ? palette.textPrimary : palette.bgElevated, in: Capsule())
                    }
                    .buttonStyle(.miloPlain)
                }
                HStack(spacing: 2) {
                    Button {
                        store.updateBotProactiveConfig(bot.id, dailyLimit: max(1, bot.proactiveDailyLimit - 1))
                    } label: {
                        Text("−")
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                            .frame(width: 24, height: 24)
                    }
                    .buttonStyle(.miloPlain)
                    Text(L("\(bot.proactiveDailyLimit)条/天", "\(bot.proactiveDailyLimit)/day"))
                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .padding(.horizontal, 4)
                    Button {
                        store.updateBotProactiveConfig(bot.id, dailyLimit: min(12, bot.proactiveDailyLimit + 1))
                    } label: {
                        Text("+")
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                            .frame(width: 24, height: 24)
                    }
                    .buttonStyle(.miloPlain)
                }
                .padding(.horizontal, 4)
                .frame(height: 26)
                .background(palette.bgElevated, in: Capsule())
                .overlay(Capsule().stroke(palette.border, lineWidth: 1))
            }
        }
    }

    @ViewBuilder
    private var proactiveScoutModelRow: some View {
        let isAuto = bot.proactiveScoutModel.isEmpty
        let scoutProvider = bot.proactiveScoutProvider.isEmpty
            ? (store.modelCatalog.first(where: { $0.name == bot.proactiveScoutModel })?.provider ?? bot.providerName)
            : bot.proactiveScoutProvider
        let scoutLabel: String = isAuto
            ? L("自动轻量", "Auto Fast")
            : bot.proactiveScoutModel
        let effortText = SeedData.effortLabel(for: bot.proactiveScoutEffort, provider: scoutProvider)
        let permText = SeedData.permissionShortLabel(bot.proactiveScoutPermission)
        let permColor: Color = switch bot.proactiveScoutPermission {
        case .FULL_ACCESS:
            palette.isDark ? Color(hex: "#FB923C") : Color(hex: "#EA580C")
        case .AUTO_EDIT:
            palette.accent
        case .APPROVAL, .READ_ONLY:
            palette.textSecondary
        }
        profileConfigRow(L("侦察模型与权限（Scout）", "Scout Model & Permissions")) {
            Button {
                showScoutModelPopover.toggle()
            } label: {
                HStack(spacing: 6) {
                    if isAuto {
                        MiloIconView(.SPARKLE, size: 13)
                            .foregroundStyle(palette.accent)
                    } else {
                        ProviderLogoView(provider: scoutProvider, size: 14)
                    }
                    Text(scoutLabel)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                    if bot.proactiveScoutFastMode {
                        MiloIconView(.ZAP, size: 13)
                            .foregroundStyle(palette.warning)
                    }
                    Text("·")
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textMuted)
                    Text(effortText)
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textSecondary)
                    Text("·")
                        .font(.system(size: MiloTypography.sm))
                        .foregroundStyle(palette.textMuted)
                    Text(permText)
                        .font(.system(size: MiloTypography.sm, weight: bot.proactiveScoutPermission == .FULL_ACCESS ? .medium : .regular))
                        .foregroundStyle(permColor)
                    MiloIconView(.CHEVRON_DOWN, size: 13)
                        .foregroundStyle(palette.textMuted)
                }
                .padding(.horizontal, 10)
                .frame(height: 30)
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(palette.border, lineWidth: 1))
            }
            .buttonStyle(.miloPlain)
            .popover(isPresented: $showScoutModelPopover, arrowEdge: .bottom) {
                ScoutModelSelectorPopoverView(
                    store: store,
                    currentScoutProvider: bot.proactiveScoutProvider,
                    currentScoutModel: bot.proactiveScoutModel,
                    currentScoutEffort: bot.proactiveScoutEffort,
                    currentScoutPermission: bot.proactiveScoutPermission,
                    currentScoutFastMode: bot.proactiveScoutFastMode,
                    fallbackProvider: bot.providerName
                ) { prov, model, eff, perm, fast in
                    store.updateBotProactiveConfig(
                        bot.id,
                        scoutProvider: prov,
                        scoutModel: model,
                        scoutEffort: eff,
                        scoutPermission: perm,
                        scoutFastMode: fast
                    )
                } onClose: {
                    showScoutModelPopover = false
                }
            }
        }
    }

    @ViewBuilder
    private var proactiveQuietHoursRow: some View {
        let quietChoices: [(value: String, label: String)] = [
            ("22:30-08:30", "22:30–08:30"),
            ("23:00-08:00", "23:00–08:00"),
            ("00:00-07:00", "00:00–07:00"),
            ("OFF", L("不免打扰", "Off")),
        ]
        profileConfigRow(L("免打扰时段", "Quiet Hours")) {
            HStack(spacing: 6) {
                ForEach(quietChoices, id: \.value) { item in
                    let active = bot.proactiveQuietHours.caseInsensitiveCompare(item.value) == .orderedSame
                    Button {
                        store.updateBotProactiveConfig(bot.id, quietHours: item.value)
                    } label: {
                        Text(item.label)
                            .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                            .foregroundStyle(active ? palette.bgSurface : palette.textSecondary)
                            .padding(.horizontal, 9)
                            .frame(height: 26)
                            .background(active ? palette.textPrimary : palette.bgElevated, in: Capsule())
                    }
                    .buttonStyle(.miloPlain)
                }
            }
        }
    }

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
            store.showToast(L("已更新名称", "Updated name"))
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
                Text(L("选择萌宠矢量头像（50 款）", "Choose Mascot Avatar (50 Styles)"))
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

                Button(L("默认色", "Default")) {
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
                    MiloPillButton(title: L("全部 50", "All 50"), isActive: categoryFilter == nil) {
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
                Button(L("取消", "Cancel"), action: onClose)
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.base))
                    .foregroundStyle(palette.textPrimary)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))

                Button(L("确认使用「\(meta.label)」", "Use \"\(meta.label)\"")) {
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
                MiloPillButton(title: L("返回群聊", "Back to Group"), icon: .BACK) { store.backToBotChat() }
                Text(L("团队群资料与协作模式", "Group Profile & Collaboration"))
                    .font(.system(size: MiloTypography.lg, weight: .semibold))
                    .foregroundStyle(palette.textPrimary)
                Spacer()
                MiloIconButton(
                    icon: .PIN,
                    size: 15,
                    isActive: conv.isPinned,
                    helpText: conv.isPinned ? L("取消置顶", "Unpin group") : L("置顶群聊", "Pin group")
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
                                    TextField(L("群聊名称", "Group name"), text: $titleDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                                        .padding(.horizontal, 10)
                                        .frame(height: 36)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                        .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                                        .onSubmit { saveTitle() }

                                    if titleDraft.trimmingCharacters(in: .whitespacesAndNewlines) != conv.title {
                                        Button(L("保存名称", "Save Name")) { saveTitle() }
                                            .buttonStyle(.miloPlain)
                                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                                            .foregroundStyle(palette.bgSurface)
                                            .padding(.horizontal, 12)
                                            .frame(height: 36)
                                            .background(palette.textPrimary, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    }
                                }

                                HStack(spacing: 12) {
                                    Text(L("\(members.count) 位成员 · \(SeedData.groupDiscussionMeta(conv.discussionMode).label)", "\(members.count) members · \(SeedData.groupDiscussionMeta(conv.discussionMode).label)"))
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textSecondary)
                                    Spacer()
                                    HStack(spacing: 6) {
                                        Text(L("置顶", "Pin"))
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textSecondary)
                                        MiloSwitch(isOn: conv.isPinned) {
                                            store.toggleBotConversationPinned(conv.id)
                                        }
                                        Text(L("免打扰", "Mute"))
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
                            Text(L("讨论协作模式", "Discussion Mode"))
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
                            Text(L("群内话题 (\(conv.topics.count))", "Group Topics (\(conv.topics.count))"))
                                .font(.system(size: MiloTypography.base, weight: .semibold))

                            ForEach(conv.topics) { topic in
                                HStack(spacing: 8) {
                                    if editingTopicId == topic.id {
                                        TextField(L("话题标题", "Topic title"), text: $editingTopicTitle)
                                            .textFieldStyle(.plain)
                                            .font(.system(size: MiloTypography.sm))
                                            .padding(.horizontal, 8)
                                            .frame(height: 30)
                                            .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 7))
                                        Button(L("保存", "Save")) {
                                            _ = store.renameGroupTopic(conv.id, topicId: topic.id, newTitle: editingTopicTitle)
                                            editingTopicId = nil
                                        }
                                        .buttonStyle(.miloPlain)
                                        .font(.system(size: MiloTypography.xs, weight: .semibold))
                                        .foregroundStyle(palette.accent)
                                        Button(L("取消", "Cancel")) { editingTopicId = nil }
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
                                                Text(L("\(topic.messages.count) 条消息", topic.messages.count == 1 ? "1 message" : "\(topic.messages.count) messages"))
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.textMuted)
                                            }
                                            .frame(maxWidth: .infinity, minHeight: 34, alignment: .leading)
                                        }
                                        .buttonStyle(.miloPlain)

                                        MiloIconButton(icon: .EDIT, size: 13, helpText: L("重命名话题", "Rename topic")) {
                                            editingTopicTitle = topic.title
                                            editingTopicId = topic.id
                                        }
                                        if conv.topics.count > 1 {
                                            MiloIconButton(icon: .TRASH, size: 13, helpText: L("删除话题", "Delete topic")) {
                                                deletingTopic = (conv.id, topic.id, topic.title)
                                            }
                                        }
                                    }
                                }
                                .padding(.horizontal, 10)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                            }

                            HStack(spacing: 8) {
                                TextField(L("新建群话题标题…", "New topic title…"), text: $newTopicDraft)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.sm))
                                    .padding(.horizontal, 10)
                                    .frame(height: 34)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))
                                MiloPillButton(title: L("新建话题", "New Topic"), icon: .PLUS) {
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
                                Text(L("群成员管理 (\(conv.memberBotIds.count))", "Group Members (\(conv.memberBotIds.count))"))
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                Spacer()
                                HStack(spacing: 6) {
                                    MiloIconView(.SEARCH, size: 13).foregroundStyle(palette.textMuted)
                                    TextField(L("筛选联系人…", "Filter contacts…"), text: $memberQuery)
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
                                                    Text(MiloL10n.localize(bot.roleTag))
                                                        .font(.system(size: MiloTypography.xs))
                                                        .foregroundStyle(palette.textMuted)
                                                        .lineLimit(1)
                                                }
                                                Spacer(minLength: 4)
                                            }
                                            .contentShape(Rectangle())
                                        }
                                        .buttonStyle(.miloPlain)
                                        .help(L("查看 \(bot.name) 资料", "View \(bot.name) profile"))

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
                                        .help(joined ? L("移出群聊", "Remove from group") : L("加入群聊", "Add to group"))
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
                            Text(L("群聊天记录检索 (\(history.count))", "Search Group History (\(history.count))"))
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                            HStack(spacing: 8) {
                                HStack(spacing: 7) {
                                    MiloIconView(.SEARCH, size: 14).foregroundStyle(palette.textMuted)
                                    TextField(L("搜索群内发言…", "Search group messages…"), text: $historyQuery)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.base))
                                }
                                .padding(.horizontal, 10)
                                .frame(height: 34)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(palette.border, lineWidth: 1))

                                ForEach([
                                    (BotHistoryFilter.ALL, L("全部", "All")),
                                    (.MEDIA, L("媒体", "Media")),
                                    (.FILES, L("文件", "Files")),
                                    (.CODE, L("代码", "Code"))
                                ], id: \.0) { f, label in
                                    MiloPillButton(title: label, isActive: historyFilter == f) {
                                        historyFilter = f
                                    }
                                }
                            }

                            if history.isEmpty {
                                Text(L("暂无匹配的群聊记录", "No matching group messages"))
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
                                            Text(L("\(item.senderName)：\(item.previewText)", "\(item.senderName): \(item.previewText)"))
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
                                    Button(L("加载更多（剩余 \(history.count - historyLimit) 条）", "Load more (\(history.count - historyLimit) remaining)")) {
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
                        Button(L("清空群记录", "Clear Group History")) {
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

                        Button(L("解散协同群", "Disband Group")) {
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
        .alert(L("清空全部话题消息？", "Clear all topic messages?"), isPresented: $confirmClearGroup) {
            Button(L("确认清空", "Clear History"), role: .destructive) {
                store.clearGroupChatHistory(conv.id)
                store.showToast(L("已清空群聊记录", "Cleared group history"))
            }
            Button(L("取消", "Cancel"), role: .cancel) {}
        } message: {
            Text(L("该群所有话题下的历史发言都将被清空。", "All messages across every topic in this group will be cleared."))
        }
        .alert(L("解散协同群「\(store.conversationDisplayName(conv))」？", "Disband group \"\(store.conversationDisplayName(conv))\"?"), isPresented: $confirmDeleteGroup) {
            Button(L("解散并删除", "Disband & Delete"), role: .destructive) {
                store.deleteBotConversation(conv.id)
                store.showToast(L("已解散群聊", "Disbanded group"))
            }
            Button(L("取消", "Cancel"), role: .cancel) {}
        } message: {
            Text(L("群聊及其话题记录将被移除，但各成员助手仍会保留在联系人列表中。", "The group and its topic history will be removed, while member bots remain in your contacts."))
        }
        .alert(
            deletingTopic.map { L("删除群话题「#\($0.title)」？", "Delete topic \"#\($0.title)\"?") } ?? L("删除群话题", "Delete Topic"),
            isPresented: Binding(
                get: { deletingTopic != nil },
                set: { if !$0 { deletingTopic = nil } }
            ),
            presenting: deletingTopic
        ) { target in
            Button(L("确认删除", "Delete"), role: .destructive) {
                store.deleteGroupTopic(target.convId, topicId: target.topicId)
                store.showToast(L("已删除话题「#\(target.title)」", "Deleted topic \"#\(target.title)\""))
                deletingTopic = nil
            }
            Button(L("取消", "Cancel"), role: .cancel) {
                deletingTopic = nil
            }
        } message: { _ in
            Text(L("该话题下的群内讨论记录将被永久删除。", "Messages in this topic will be permanently deleted."))
        }
    }

    private func saveTitle() {
        if store.renameBotConversation(conv.id, newTitle: titleDraft) {
            store.showToast(L("已更新群名称", "Updated group name"))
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
                MiloPillButton(title: L("取消", "Cancel"), icon: .BACK) { store.backToBotChat() }
                Text(L("创建专属助手", "Create Custom Bot"))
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

                                Text("\(avatarMeta.label) · \(avatarColor.uppercased())")
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)

                                Spacer()

                                MiloPillButton(title: L("更换造型", "Change Avatar"), icon: .EDIT) {
                                    showPicker = true
                                }
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                Text(L("基本信息", "Basic Info"))
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)

                                TextField(L("助手名称（如 Rust 性能优化官）", "Bot name (e.g. Rust Perf Engineer)"), text: $name)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.base))
                                    .padding(11)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))

                                TextField(L("专业职能定位（如 内存安全审查）", "Specialty tag (e.g. Memory Safety Audit)"), text: $roleTag)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.base))
                                    .padding(11)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                Text(L("角色类型", "Role Type"))
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)

                                HStack(spacing: 10) {
                                    roleKindCard(
                                        kind: .SPECIALIST,
                                        title: L("专业执行者", "Specialist"),
                                        subtitle: L("聚焦特定技术栈与工作区任务", "Focused on specific stacks & workspace tasks"),
                                        icon: .BOT
                                    )
                                    roleKindCard(
                                        kind: .DISPATCHER,
                                        title: L("幕僚长总控", "Chief Dispatcher"),
                                        subtitle: L("拆解目标、并行派工单并追踪验收", "Breaks down goals, dispatches tickets & reviews"),
                                        icon: .SPARKLE
                                    )
                                }
                            }

                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text(L("默认模型与权限", "Default Model & Permissions"))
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
                                        Text(L("运行宿主机", "Execution Host"))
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
                                                        subtitle: "\(d.platform) · \(MiloL10n.localize(d.statusLabel))",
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
                                Text(L("SOUL.md 人设指令（可选）", "SOUL.md Persona Instructions (Optional)"))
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
                                Text(L("自动沉淀 MEMORY.md", "Auto-Save MEMORY.md"))
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                                Spacer()
                                MiloSwitch(isOn: autoUpdateMemory) { autoUpdateMemory.toggle() }
                            }

                            HStack {
                                Text(L("启用定时主动汇报", "Enable Scheduled Reports"))
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                                Spacer()
                                MiloSwitch(isOn: cronEnabled) { cronEnabled.toggle() }
                            }

                            if cronEnabled {
                                LazyVGrid(columns: [GridItem(.adaptive(minimum: 168), spacing: 6)], alignment: .leading, spacing: 6) {
                                    ForEach(botCronPresets, id: \.self) { preset in
                                        MiloPillButton(title: localizedBotCronPreset(preset), isActive: selectedCronPreset == preset) {
                                            selectedCronPreset = preset
                                        }
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                    }
                                }
                            }

                            HStack {
                                Spacer()
                                Button(L("创建并开始对话", "Create & Start Chat")) {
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
            .environment(\.miloLanguage, store.effectiveLanguage)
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
                MiloPillButton(title: L("取消", "Cancel"), icon: .BACK) { store.backToBotChat() }
                Text(L("组建多 Bot 团队群", "Create Multi-Bot Group"))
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
                            Text(L("群聊名称", "Group Name"))
                                .font(.system(size: MiloTypography.sm, weight: .semibold))
                                .foregroundStyle(palette.textSecondary)
                            TextField(L("输入群聊标题（可选）…", "Enter group title (optional)…"), text: $title)
                                .textFieldStyle(.plain)
                                .font(.system(size: MiloTypography.base))
                                .padding(11)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(palette.border, lineWidth: 1))
                        }

                        VStack(alignment: .leading, spacing: 8) {
                            Text(L("讨论协作模式", "Discussion Mode"))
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
                                Text(L("选择群成员 · 已选 \(selectedOrder.count) 位", "Select Members · \(selectedOrder.count) selected"))
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.textSecondary)
                                Spacer()
                                HStack(spacing: 6) {
                                    MiloIconView(.SEARCH, size: 13).foregroundStyle(palette.textMuted)
                                    TextField(L("筛选助手…", "Filter bots…"), text: $memberQuery)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm))
                                }
                                .padding(.horizontal, 9)
                                .frame(width: 170, height: 28)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))

                                let allSelected = !store.state.bots.isEmpty && selectedOrder.count == store.state.bots.count
                                Button(allSelected ? L("清空", "Clear") : L("全选", "Select All")) {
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
                                                Text(MiloL10n.localize(bot.roleTag))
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
                                Text(L("请至少选择 2 位助手组建团队群", "Select at least 2 bots to create a group"))
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.warning)
                            }
                            Spacer()
                            Button(L("创建并进入群聊", "Create & Open Group")) {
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
