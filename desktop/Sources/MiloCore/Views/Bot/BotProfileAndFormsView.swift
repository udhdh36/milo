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
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Bindable public var store: AppStore
    public let bot: BotContact

    @State private var nameDraft: String
    @State private var roleTagDraft: String
    @State private var soulDraft: String
    @State private var memoryDraft: String
    @State private var newMemoryDraft = ""
    @State private var workspaceDraft: String
    @State private var proactiveFocusDraft: String
    @State private var editingMemory = false
    @State private var showAvatarPicker = false
    @State private var showModelPopover = false
    @State private var showScoutModelPopover = false
    @State private var showQuietHoursPopover = false
    @State private var showProactiveAdvanced = false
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
        _proactiveFocusDraft = State(initialValue: bot.proactiveFocus)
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
                Text(L("助手资料", "Bot Profile"))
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
            .frame(height: 50)
            .background {
                ZStack {
                    palette.bgChat.ignoresSafeArea(.container, edges: .top)
                    MiloWindowDragArea()
                }
            }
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
                                    .miloShadow(.subtle, isDark: palette.isDark)
                                }
                                .buttonStyle(.miloPlain)
                                .offset(x: 2, y: 2)
                                .help(L("更换头像", "Change avatar"))
                            }

                            VStack(alignment: .leading, spacing: 8) {
                                HStack(spacing: 8) {
                                    TextField(L("助手名称", "Bot name"), text: $nameDraft)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                                        .padding(.horizontal, 10)
                                        .frame(height: 36)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                        .overlay(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular).stroke(palette.border, lineWidth: 1))
                                        .onSubmit {
                                            commitRename()
                                        }

                                    if nameDraft.trimmingCharacters(in: .whitespacesAndNewlines) != bot.name {
                                        Button(L("保存", "Save")) {
                                            commitRename()
                                        }
                                        .buttonStyle(.miloPlain)
                                        .font(.system(size: MiloTypography.sm, weight: .semibold))
                                        .foregroundStyle(palette.onAccent)
                                        .padding(.horizontal, 12)
                                        .frame(height: 36)
                                        .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                    }

                                    if bot.roleKind == .DISPATCHER {
                                        Text(L("幕僚长", "Chief of Staff"))
                                            .font(.system(size: MiloTypography.xs, weight: .semibold))
                                            .foregroundStyle(palette.accent)
                                            .padding(.horizontal, 9)
                                            .frame(height: 26)
                                            .background(palette.accentSoft, in: Capsule(style: .circular))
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
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.xs, style: .circular))
                                        .overlay(RoundedRectangle(cornerRadius: MiloRadius.xs, style: .circular).stroke(palette.border, lineWidth: 1))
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
                                Text(L("人设与职责", "Persona & Role"))
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                Spacer()
                                if soulDraft.trimmingCharacters(in: .whitespacesAndNewlines) != bot.soulPrompt.trimmingCharacters(in: .whitespacesAndNewlines) {
                                    Button(L("保存", "Save")) {
                                        store.updateBotSoulPrompt(bot.id, soulPrompt: soulDraft)
                                        store.showToast(L("已保存 SOUL.md", "Saved SOUL.md"))
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.onAccent)
                                    .padding(.horizontal, 12)
                                    .frame(height: 28)
                                    .background(palette.accent, in: Capsule(style: .circular))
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
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                                .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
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
                                    .environment(\.miloPalette, palette)
                                    .environment(\.miloLanguage, store.effectiveLanguage)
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
                                .background(palette.accentSoft, in: RoundedRectangle(cornerRadius: 8, style: .circular))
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
                                                    .foregroundStyle(active ? palette.onAccent : palette.textSecondary)
                                                    .padding(.horizontal, 12)
                                                    .frame(height: 28)
                                                    .background(active ? palette.accent : palette.bgElevated, in: Capsule(style: .circular))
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
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular).stroke(palette.border, lineWidth: 1))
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
                                        Text(L("工作区目录", "Workspace Directory"))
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
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                        .overlay(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular).stroke(palette.border, lineWidth: 1))
                                        .onSubmit {
                                            store.updateBotWorkspacePath(bot.id, workspacePath: workspaceDraft)
                                            store.showToast(L("已更新工作区路径", "Updated workspace path"))
                                        }

                                    Button(L("保存", "Save")) {
                                        store.updateBotWorkspacePath(bot.id, workspacePath: workspaceDraft)
                                        store.showToast(L("已更新工作区路径", "Updated workspace path"))
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .medium))
                                    .foregroundStyle(palette.textPrimary)
                                    .padding(.horizontal, 12)
                                    .frame(height: 34)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular).stroke(palette.border, lineWidth: 1))
                                }
                            }

                            Rectangle().fill(palette.border).frame(height: 1)

                            proactivePulseSection

                            Rectangle().fill(palette.border).frame(height: 1)

                            profileConfigRow(L("星标置顶", "Starred")) {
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
                                    Button(L("保存", "Save")) {
                                        store.updateBotMemoryMarkdown(bot.id, markdown: memoryDraft)
                                        store.showToast(L("已保存 MEMORY.md", "Saved MEMORY.md"))
                                        editingMemory = false
                                    }
                                    .buttonStyle(.miloPlain)
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .foregroundStyle(palette.onAccent)
                                    .padding(.horizontal, 12)
                                    .frame(height: 30)
                                    .background(palette.accent, in: Capsule(style: .circular))
                                }
                            }

                            if editingMemory {
                                TextEditor(text: $memoryDraft)
                                    .scrollContentBackground(.hidden)
                                    .font(.system(size: MiloTypography.mono, design: .monospaced))
                                    .foregroundStyle(palette.textPrimary)
                                    .frame(minHeight: 150, maxHeight: 260)
                                    .padding(10)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
                            } else {
                                MarkdownContentView(
                                    text: memoryDraft,
                                    codeWordWrap: store.state.codeWordWrap,
                                    fontScale: store.state.chatFontScale
                                )
                                .padding(12)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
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
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                                    }
                                }
                            }

                            HStack(spacing: 8) {
                                TextField(L("快速写入一条长期记忆要点…", "Add a long-term memory note…"), text: $newMemoryDraft)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.sm))
                                    .padding(.horizontal, 10)
                                    .frame(height: 32)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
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
                                        .monospacedDigit()
                                        .foregroundStyle(palette.textMuted)
                                    MiloIconView(.CHEVRON_RIGHT, size: 13).foregroundStyle(palette.textMuted)
                                }
                                .padding(.horizontal, 12)
                                .frame(height: 38)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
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
                                                    .monospacedDigit()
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
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                                }
                            }

                            if !joinedGroups.isEmpty {
                                Text(L("所在团队群 (\(joinedGroups.count))", "Team Groups (\(joinedGroups.count))"))
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .monospacedDigit()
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
                                                .monospacedDigit()
                                                .foregroundStyle(palette.textMuted)
                                            MiloIconView(.CHEVRON_RIGHT, size: 13).foregroundStyle(palette.textMuted)
                                        }
                                        .padding(.horizontal, 12)
                                        .frame(height: 42)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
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
                                .monospacedDigit()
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
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                .overlay(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular).stroke(palette.border, lineWidth: 1))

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
                                                    .monospacedDigit()
                                                    .foregroundStyle(palette.textMuted)
                                                Text(item.conversationTitle)
                                                    .font(.system(size: MiloTypography.xs))
                                                    .foregroundStyle(palette.textMuted)
                                            }
                                        }
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 8)
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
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
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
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
                        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))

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
                            .background(palette.dangerSoft, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                        }
                    }
                }
                .frame(maxWidth: 820)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgPrimary)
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
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
                    TextField(L("旁聊临时人设提示词（可选）…", "Temporary persona prompt (optional)…"), text: $newSideChatSoul, axis: .vertical)
                        .textFieldStyle(.plain)
                        .font(.system(size: MiloTypography.base))
                        .lineLimit(2...4)
                        .padding(10)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
                    HStack {
                        Spacer()
                        Button(L("取消", "Cancel")) { showNewSideChatSheet = false }
                            .buttonStyle(.miloPlain)
                            .foregroundStyle(palette.textPrimary)
                            .padding(.horizontal, 14)
                            .frame(height: 34)
                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
                        Button(L("创建并进入", "Create & Open")) {
                            let cleanTitle = newSideChatTitle.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !cleanTitle.isEmpty else { return }
                            store.createBotSideChatForBot(bot.id, title: cleanTitle, soulPrompt: newSideChatSoul)
                            showNewSideChatSheet = false
                        }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.onAccent)
                        .padding(.horizontal, 16)
                        .frame(height: 34)
                        .background(
                            palette.accent.opacity(newSideChatTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.35 : 1),
                            in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular)
                        )
                        .disabled(newSideChatTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
                .padding(20)
                .frame(width: 440)
                .foregroundStyle(palette.textPrimary)
                .onKeyPress(.escape) {
                    if (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() == true {
                        return .ignored
                    }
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
        .onChange(of: bot.proactiveFocus) { _, newVal in proactiveFocusDraft = newVal }
    }

    @ViewBuilder
    private var proactivePulseSection: some View {
        let isProactiveOn = bot.proactiveMode != .OFF
        let todaySent = proactiveEffectiveTodaySent(count: bot.proactiveTodaySent, lastSentAtMs: bot.proactiveLastSentAtMs)
        let gapHint = proactiveEstimatedGapLabel(dailyLimit: bot.proactiveDailyLimit, quietHours: bot.proactiveQuietHours)
        let mutedPrimaryConv = store.state.botConversations.first {
            $0.botId == bot.id && $0.kind != .GROUP && $0.isMuted
        }
        let isPrimaryConvMuted = mutedPrimaryConv != nil
        let subtitleText: String = {
            if !isProactiveOn {
                return L("已关闭", "Off")
            }
            var parts = [
                L("今日 \(todaySent)/\(bot.proactiveDailyLimit) 次", "Today \(todaySent)/\(bot.proactiveDailyLimit)"),
                gapHint
            ]
            let statusClean = bot.proactiveLastStatus.trimmingCharacters(in: .whitespacesAndNewlines)
            if !statusClean.isEmpty && statusClean != "跳过：会话已静音" {
                parts.append(MiloL10n.localize(statusClean))
            }
            if isPrimaryConvMuted && !statusClean.contains("免打扰静默") {
                parts.append(L("免打扰静默送达", "Quiet in-chat delivery"))
            }
            return parts.joined(separator: " · ")
        }()

        VStack(alignment: .leading, spacing: 12) {
            // 1. Clean Master Row: Title + Live Status + Preview + Switch
            HStack(spacing: 10) {
                HStack(spacing: 8) {
                    MiloIconView(.SPARKLE, size: 15)
                        .foregroundStyle(isProactiveOn ? palette.accent : palette.textSecondary)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(L("主动消息", "Proactive Messages"))
                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                        Text(subtitleText)
                            .font(.system(size: MiloTypography.xs))
                            .monospacedDigit()
                            .foregroundStyle(palette.textMuted)
                            .lineLimit(2)
                            .truncationMode(.tail)
                    }
                }
                Spacer(minLength: 8)
                if isProactiveOn {
                    MiloPillButton(title: L("试发一条", "Preview"), icon: .SPARKLE) {
                        store.triggerBotProactivePulse(bot.id)
                    }
                }
                MiloSwitch(isOn: isProactiveOn) {
                    let nextMode: BotProactiveMode = isProactiveOn ? .OFF : .SMART
                    _ = withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                        store.updateBotProactiveConfig(bot.id, mode: nextMode)
                    }
                    store.showToast(nextMode == .OFF ? L("已关闭主动消息", "Proactive messages off") : L("已开启主动消息", "Proactive messages on"))
                }
            }

            if isProactiveOn, let mutedConv = mutedPrimaryConv {
                HStack(spacing: 10) {
                    MiloIconView(.BELL_OFF, size: 14)
                        .foregroundStyle(palette.warning)
                    Text(L("当前对话已开启免打扰，主动消息不会弹通知或红点", "Chat is muted — proactive messages won't trigger alerts or badges"))
                        .font(.system(size: MiloTypography.xs))
                        .foregroundStyle(palette.textPrimary)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 8)
                    Button(L("恢复提醒", "Unmute")) {
                        _ = store.toggleBotConversationMuted(mutedConv.id)
                        store.showToast(L("已恢复消息提醒", "Notifications restored"))
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.warning)
                    .padding(.horizontal, 10)
                    .frame(height: 28)
                    .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular).stroke(palette.warning.opacity(0.35), lineWidth: 1))
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 10)
                .background(palette.warningSoft, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.warning.opacity(0.28), lineWidth: 1))
                .transition(.opacity)
            }

            if isProactiveOn {
                // 2. Concise 3-row core controls + 1-line focus prompt
                VStack(alignment: .leading, spacing: 10) {
                    proactiveDailyLimitRow
                    proactiveStyleRow
                    proactiveQuietHoursRow
                    proactiveFocusRow
                }
                .padding(12)
                .background(palette.bgElevated.opacity(0.65), in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
                .transition(.opacity)
            }

            // 3. Collapsed Advanced Disclosure (Scout Model & Scheduled Reports)
            VStack(alignment: .leading, spacing: 10) {
                Button {
                    withAnimation(reduceMotion ? nil : MiloMotion.quick) {
                        showProactiveAdvanced.toggle()
                    }
                } label: {
                    HStack(spacing: 6) {
                        Text(L("高级选项", "Advanced"))
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(palette.textSecondary)
                        Text(proactiveAdvancedSummary)
                            .font(.system(size: MiloTypography.xs))
                            .foregroundStyle(palette.textMuted)
                            .lineLimit(1)
                            .truncationMode(.tail)
                        Spacer()
                        MiloIconView(.CHEVRON_RIGHT, size: 12)
                            .foregroundStyle(palette.textMuted)
                            .rotationEffect(.degrees(showProactiveAdvanced ? 90 : 0))
                            .animation(reduceMotion ? nil : MiloMotion.quick, value: showProactiveAdvanced)
                    }
                    .padding(.vertical, 4)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)

                if showProactiveAdvanced {
                    VStack(alignment: .leading, spacing: 10) {
                        if isProactiveOn {
                            proactiveScoutModelRow
                            Rectangle().fill(palette.border).frame(height: 1)
                        }
                        scheduledReportCompactRow
                    }
                    .padding(12)
                    .background(palette.bgElevated.opacity(0.45), in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                    .overlay(RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular).stroke(palette.border, lineWidth: 1))
                    .transition(.opacity)
                }
            }
        }
        .animation(reduceMotion ? nil : MiloMotion.quick, value: isProactiveOn)
        .animation(reduceMotion ? nil : MiloMotion.quick, value: showProactiveAdvanced)
    }

    private var proactiveAdvancedSummary: String {
        let modelPart = bot.proactiveScoutModel.isEmpty ? L("自动轻量", "Auto Fast") : bot.proactiveScoutModel
        let cronPart = bot.cronLabel.map { localizedBotCronPreset($0) } ?? L("定时关", "Schedule off")
        return "· \(modelPart) · \(cronPart)"
    }

    @ViewBuilder
    private var proactiveDailyLimitRow: some View {
        profileConfigRow(L("每日次数", "Daily Limit")) {
            HStack(spacing: 4) {
                Button {
                    store.updateBotProactiveConfig(bot.id, dailyLimit: max(1, bot.proactiveDailyLimit - 1))
                } label: {
                    Text("−")
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(bot.proactiveDailyLimit <= 1 ? palette.textMuted : palette.textPrimary)
                        .frame(width: 28, height: 26)
                }
                .buttonStyle(.miloPlain)
                .disabled(bot.proactiveDailyLimit <= 1)

                Text(L("\(bot.proactiveDailyLimit) 次/天", "\(bot.proactiveDailyLimit)/day"))
                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                    .monospacedDigit()
                    .foregroundStyle(palette.textPrimary)
                    .frame(minWidth: 58)

                Button {
                    store.updateBotProactiveConfig(bot.id, dailyLimit: min(12, bot.proactiveDailyLimit + 1))
                } label: {
                    Text("+")
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(bot.proactiveDailyLimit >= 12 ? palette.textMuted : palette.textPrimary)
                        .frame(width: 28, height: 26)
                }
                .buttonStyle(.miloPlain)
                .disabled(bot.proactiveDailyLimit >= 12)
            }
            .padding(.horizontal, 4)
            .frame(height: 30)
            .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 8, style: .circular))
            .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
        }
    }

    @ViewBuilder
    private var proactiveStyleRow: some View {
        profileConfigRow(L("内容范围", "Content")) {
            HStack(spacing: 2) {
                ForEach([BotProactiveMode.SMART, BotProactiveMode.IMPORTANT_ONLY], id: \.self) { mode in
                    let active = bot.proactiveMode == mode
                    Button {
                        store.updateBotProactiveConfig(bot.id, mode: mode)
                    } label: {
                        Text(mode.label)
                            .font(.system(size: MiloTypography.xs, weight: active ? .semibold : .medium))
                            .foregroundStyle(active ? palette.textPrimary : palette.textSecondary)
                            .padding(.horizontal, 11)
                            .frame(height: 26)
                            .background(active ? palette.segmentedActive : Color.clear, in: RoundedRectangle(cornerRadius: 6, style: .circular))
                    }
                    .buttonStyle(.miloPlain)
                }
            }
            .padding(2)
            .background(palette.segmentedTrack, in: RoundedRectangle(cornerRadius: 8, style: .circular))
        }
    }

    @ViewBuilder
    private var proactiveQuietHoursRow: some View {
        let quietChoices: [(value: String, label: String)] = [
            ("22:30-08:30", "22:30–08:30"),
            ("23:00-08:00", "23:00–08:00"),
            ("00:00-07:00", "00:00–07:00"),
            ("OFF", L("关闭", "Off")),
        ]
        let currentLabel = quietChoices.first(where: { $0.value.caseInsensitiveCompare(bot.proactiveQuietHours) == .orderedSame })?.label
            ?? (bot.proactiveQuietHours.caseInsensitiveCompare("OFF") == .orderedSame ? L("关闭", "Off") : bot.proactiveQuietHours)

        profileConfigRow(L("免打扰", "Quiet Hours")) {
            Button {
                showQuietHoursPopover.toggle()
            } label: {
                HStack(spacing: 6) {
                    Text(currentLabel)
                        .font(.system(size: MiloTypography.sm, weight: .medium))
                        .foregroundStyle(palette.textPrimary)
                    MiloIconView(.CHEVRON_DOWN, size: 12)
                        .foregroundStyle(palette.textMuted)
                }
                .padding(.horizontal, 10)
                .frame(height: 30)
                .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
            }
            .buttonStyle(.miloPlain)
            .popover(isPresented: $showQuietHoursPopover, arrowEdge: .bottom) {
                VStack(spacing: 2) {
                    ForEach(quietChoices, id: \.value) { item in
                        let selected = bot.proactiveQuietHours.caseInsensitiveCompare(item.value) == .orderedSame
                        MiloPopoverMenuRow(
                            title: item.label,
                            subtitle: nil,
                            isSelected: selected,
                            leading: {
                                MiloIconView(.CLOCK, size: 14)
                                    .foregroundStyle(selected ? palette.accent : palette.textSecondary)
                            }
                        ) {
                            store.updateBotProactiveConfig(bot.id, quietHours: item.value)
                            showQuietHoursPopover = false
                        }
                    }
                }
                .padding(6)
                .frame(width: 180)
                .miloPopoverChrome()
            }
        }
    }

    @ViewBuilder
    private var proactiveFocusRow: some View {
        let trimmedDraft = proactiveFocusDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        let isDirty = trimmedDraft != bot.proactiveFocus.trimmingCharacters(in: .whitespacesAndNewlines)
        VStack(alignment: .leading, spacing: 6) {
            Text(L("关注方向（选填）", "Topics to Watch (Optional)"))
                .font(.system(size: MiloTypography.xs, weight: .medium))
                .foregroundStyle(palette.textSecondary)
            HStack(spacing: 8) {
                TextField(
                    L("例如：仓库进展、AI 开源新品、未收尾待办…（留空自动判断）", "e.g. repo progress, AI releases, open tasks…"),
                    text: $proactiveFocusDraft
                )
                .textFieldStyle(.plain)
                .font(.system(size: MiloTypography.sm))
                .foregroundStyle(palette.textPrimary)
                .padding(.horizontal, 10)
                .frame(height: 32)
                .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
                .onSubmit {
                    store.updateBotProactiveConfig(bot.id, focus: proactiveFocusDraft)
                    store.showToast(L("已保存关注方向", "Saved focus topics"))
                }

                if isDirty {
                    Button(L("保存", "Save")) {
                        store.updateBotProactiveConfig(bot.id, focus: proactiveFocusDraft)
                        store.showToast(L("已保存关注方向", "Saved focus topics"))
                    }
                    .buttonStyle(.miloPlain)
                    .font(.system(size: MiloTypography.xs, weight: .semibold))
                    .foregroundStyle(palette.onAccent)
                    .padding(.horizontal, 12)
                    .frame(height: 32)
                    .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                }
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
            palette.caution
        case .AUTO_EDIT:
            palette.accent
        case .APPROVAL, .READ_ONLY:
            palette.textSecondary
        }
        profileConfigRow(L("侦察模型", "Scout Model")) {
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
                .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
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
                .environment(\.miloPalette, palette)
                .environment(\.miloLanguage, store.effectiveLanguage)
                .miloPopoverChrome()
            }
        }
    }

    @ViewBuilder
    private var scheduledReportCompactRow: some View {
        VStack(alignment: .leading, spacing: 8) {
            profileConfigRow(L("固定定时汇报", "Scheduled Reports")) {
                MiloSwitch(isOn: bot.cronLabel != nil) {
                    if bot.cronLabel == nil {
                        store.updateBotProfileConfig(bot.id, cronLabel: .some(botCronPresets[0]))
                    } else {
                        store.updateBotProfileConfig(bot.id, cronLabel: .some(nil))
                    }
                }
            }
            if let currentCron = bot.cronLabel {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 160), spacing: 6)], alignment: .leading, spacing: 6) {
                    ForEach(botCronPresets, id: \.self) { preset in
                        MiloPillButton(title: localizedBotCronPreset(preset), isActive: currentCron == preset) {
                            store.updateBotProfileConfig(bot.id, cronLabel: .some(preset))
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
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
        proactiveFocusDraft = bot.proactiveFocus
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
                Text(L("选择头像", "Choose Avatar"))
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
                            .background(palette.bgSurface, in: Capsule(style: .circular))
                    }
                }
                Spacer()
            }
            .padding(14)
            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 14, style: .circular))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .circular).stroke(palette.border, lineWidth: 1))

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
                                    .foregroundStyle(MiloColorMath.relativeLuminance(hex: hex) > 0.42 ? Color(hex: "#0D0D0D") : Color.white)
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
                .background(palette.bgElevated, in: Capsule(style: .circular))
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
                            .background(active ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .circular))
                            .overlay(
                                RoundedRectangle(cornerRadius: 12, style: .circular)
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
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))

                Button(L("使用「\(meta.label)」", "Use \"\(meta.label)\"")) {
                    onSelect(pickedStyle, pickedColor)
                }
                .buttonStyle(.miloPlain)
                .font(.system(size: MiloTypography.base, weight: .semibold))
                .foregroundStyle(palette.onAccent)
                .padding(.horizontal, 16)
                .frame(height: 36)
                .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
            }
        }
        .padding(20)
        .frame(width: 590)
        .foregroundStyle(palette.textPrimary)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            if (NSApp.keyWindow?.firstResponder as? NSTextView)?.hasMarkedText() == true {
                return .ignored
            }
            onClose()
            return .handled
        }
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
                MiloPillButton(title: L("返回", "Back"), icon: .BACK) { store.backToBotChat() }
                Text(L("群资料", "Group Profile"))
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
            .frame(height: 50)
            .background {
                ZStack {
                    palette.bgChat.ignoresSafeArea(.container, edges: .top)
                    MiloWindowDragArea()
                }
            }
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
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
                                        .overlay(RoundedRectangle(cornerRadius: 9, style: .circular).stroke(palette.border, lineWidth: 1))
                                        .onSubmit { saveTitle() }

                                    if titleDraft.trimmingCharacters(in: .whitespacesAndNewlines) != conv.title {
                                        Button(L("保存", "Save")) { saveTitle() }
                                            .buttonStyle(.miloPlain)
                                            .font(.system(size: MiloTypography.sm, weight: .semibold))
                                            .foregroundStyle(palette.onAccent)
                                            .padding(.horizontal, 12)
                                            .frame(height: 36)
                                            .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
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
                                    .background(active ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(active ? palette.accent : Color.clear, lineWidth: 1))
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
                                .monospacedDigit()

                            ForEach(conv.topics) { topic in
                                HStack(spacing: 8) {
                                    if editingTopicId == topic.id {
                                        TextField(L("话题标题", "Topic title"), text: $editingTopicTitle)
                                            .textFieldStyle(.plain)
                                            .font(.system(size: MiloTypography.sm))
                                            .padding(.horizontal, 8)
                                            .frame(height: 30)
                                            .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: MiloRadius.xs, style: .circular))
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
                                                    .monospacedDigit()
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
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
                            }

                            HStack(spacing: 8) {
                                TextField(L("新建群话题标题…", "New topic title…"), text: $newTopicDraft)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.sm))
                                    .padding(.horizontal, 10)
                                    .frame(height: 34)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: 9, style: .circular).stroke(palette.border, lineWidth: 1))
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
                                Text(L("群成员 (\(conv.memberBotIds.count))", "Members (\(conv.memberBotIds.count))"))
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .monospacedDigit()
                                Spacer()
                                HStack(spacing: 6) {
                                    MiloIconView(.SEARCH, size: 13).foregroundStyle(palette.textMuted)
                                    TextField(L("筛选联系人…", "Filter contacts…"), text: $memberQuery)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.sm))
                                }
                                .padding(.horizontal, 9)
                                .frame(width: 190, height: 30)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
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
                                    .background(joined ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(joined ? palette.accent : Color.clear, lineWidth: 1))
                                }
                            }
                        }
                    }

                    // Group History Search Card
                    MiloSurfaceCard(padding: 18) {
                        VStack(alignment: .leading, spacing: 10) {
                            Text(L("聊天记录 (\(history.count))", "Group History (\(history.count))"))
                                .font(.system(size: MiloTypography.base, weight: .semibold))
                                .monospacedDigit()
                            HStack(spacing: 8) {
                                HStack(spacing: 7) {
                                    MiloIconView(.SEARCH, size: 14).foregroundStyle(palette.textMuted)
                                    TextField(L("搜索群内发言…", "Search group messages…"), text: $historyQuery)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: MiloTypography.base))
                                }
                                .padding(.horizontal, 10)
                                .frame(height: 34)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                                .overlay(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular).stroke(palette.border, lineWidth: 1))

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
                                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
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
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 9, style: .circular))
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
                        .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))

                        Spacer()

                        Button(L("解散协同群", "Disband Group")) {
                            confirmDeleteGroup = true
                        }
                        .buttonStyle(.miloPlain)
                        .font(.system(size: MiloTypography.base, weight: .semibold))
                        .foregroundStyle(palette.danger)
                        .padding(.horizontal, 14)
                        .frame(height: 36)
                        .background(palette.dangerSoft, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                    }
                }
                .frame(maxWidth: 820)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgPrimary)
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
    @State private var avatarStyle: BotAvatarStyle
    @State private var avatarColor: String
    @State private var showPicker = false
    @State private var showModelPopover = false
    @State private var showHostPopover = false

    public init(store: AppStore) {
        self.store = store
        _providerName = State(initialValue: store.state.defaultProviderName)
        _modelName = State(initialValue: store.state.defaultModelName)
        let defaultAvatar = SeedData.botAvatarStyles[store.state.bots.count % SeedData.botAvatarStyles.count]
        _avatarStyle = State(initialValue: defaultAvatar.style)
        _avatarColor = State(initialValue: defaultAvatar.defaultColor)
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
            .frame(height: 50)
            .background {
                ZStack {
                    palette.bgChat.ignoresSafeArea(.container, edges: .top)
                    MiloWindowDragArea()
                }
            }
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
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))

                                TextField(L("专业职能定位（如 内存安全审查）", "Specialty tag (e.g. Memory Safety Audit)"), text: $roleTag)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: MiloTypography.base))
                                    .padding(11)
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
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
                                        title: L("幕僚长", "Chief of Staff"),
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
                                        .environment(\.miloPalette, palette)
                                        .environment(\.miloLanguage, store.effectiveLanguage)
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
                                            .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                                            .overlay(RoundedRectangle(cornerRadius: 8, style: .circular).stroke(palette.border, lineWidth: 1))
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
                                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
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
                                .foregroundStyle(palette.onAccent)
                                .padding(.horizontal, 18)
                                .frame(height: 38)
                                .background(palette.accent, in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular))
                            }
                        }
                    }
                }
                .frame(maxWidth: 700)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgPrimary)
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
            .background(active ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 11, style: .circular))
            .overlay(RoundedRectangle(cornerRadius: 11, style: .circular).stroke(active ? palette.accent : palette.border, lineWidth: 1))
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
            .frame(height: 50)
            .background {
                ZStack {
                    palette.bgChat.ignoresSafeArea(.container, edges: .top)
                    MiloWindowDragArea()
                }
            }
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
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                                .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(palette.border, lineWidth: 1))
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
                                        .background(active ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                                        .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(active ? palette.accent : palette.border, lineWidth: 1))
                                    }
                                    .buttonStyle(.miloPlain)
                                }
                            }
                        }

                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Text(L("选择成员 · 已选 \(selectedOrder.count) 位", "Select Members · \(selectedOrder.count) selected"))
                                    .font(.system(size: MiloTypography.sm, weight: .semibold))
                                    .monospacedDigit()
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
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))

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
                                                    .monospacedDigit()
                                                    .foregroundStyle(palette.accent)
                                            }
                                            MiloCheckCircle(checked: chosen)
                                        }
                                        .padding(9)
                                        .background(chosen ? palette.accentSoft : palette.bgElevated, in: RoundedRectangle(cornerRadius: 10, style: .circular))
                                        .overlay(RoundedRectangle(cornerRadius: 10, style: .circular).stroke(chosen ? palette.accent : Color.clear, lineWidth: 1))
                                    }
                                    .buttonStyle(.miloPlain)
                                }
                            }
                        }

                        let minMembers = store.state.bots.count >= 2 ? 2 : 1
                        HStack {
                            if selectedOrder.count < minMembers {
                                Text(L("请至少选择 \(minMembers) 位助手组建团队群", "Select at least \(minMembers) bot(s) to create a group"))
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.warning)
                            }
                            Spacer()
                            Button(L("创建并进入群聊", "Create & Open Group")) {
                                guard selectedOrder.count >= minMembers else { return }
                                store.createBotGroup(title: title, memberBotIds: selectedOrder, mode: mode)
                            }
                            .buttonStyle(.miloPlain)
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.onAccent)
                            .padding(.horizontal, 18)
                            .frame(height: 38)
                            .background(
                                palette.accent.opacity(selectedOrder.count >= minMembers ? 1 : 0.35),
                                in: RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
                            )
                            .disabled(selectedOrder.count < minMembers)
                        }
                    }
                }
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
        }
        .background(palette.bgPrimary)
        .onChange(of: store.state.bots.map(\.id)) { _, validList in
            let validSet = Set(validList)
            selectedOrder.removeAll { !validSet.contains($0) }
        }
    }
}
