import Foundation

public enum SeedData {
    public static let coreChatId = "dock_chat"
    public static let coreBotId = "dock_bot"
    public static let corePanelId = "dock_panel"
    public static let maxDockItems = 8

    public static let providers: [String] = ["Claude", "ChatGPT", "Antigravity", "DeepSeek"]

    public static func effortMeta(_ effort: ReasoningEffort) -> (levelIndex: Int, label: String, hint: String) {
        switch effort {
        case .NONE: return (0, L("无思考", "Off"), L("关闭推理过程，极速直出结论", "Skip reasoning for fastest direct answers"))
        case .MINIMAL: return (1, L("极简", "Minimal"), L("仅作最轻量一步确认，极低延迟", "Lightest single-step check with minimal latency"))
        case .LOW: return (2, L("低", "Low"), L("浅层快速推演，兼顾响应速度与基础检查", "Quick shallow reasoning balancing speed and basic checks"))
        case .MEDIUM: return (3, L("中", "Medium"), L("均衡规划与常规工程思考预算", "Balanced planning and everyday engineering budget"))
        case .HIGH: return (4, L("高", "High"), L("深入推演架构细节、边界异常与替代方案", "Deep architectural reasoning, edge cases & alternatives"))
        case .XHIGH: return (5, L("超高", "Extra High"), L("超深推理预算，系统级架构推演与多步长程验证", "Extra-deep reasoning for system architecture & multi-step verification"))
        case .MAX: return (6, L("最高", "Max"), L("最大推理预算，全量验证复杂依赖与并发路径", "Maximum budget for complex dependencies & concurrency paths"))
        case .ULTRA: return (7, L("极限", "Ultra"), L("突破常规限制的极致思考预算，用于极高难度攻坚", "Extreme thinking budget for the hardest problems"))
        }
    }

    public static func effortLabel(for effort: ReasoningEffort, provider: String) -> String {
        _ = provider
        return effortMeta(effort).label
    }

    public static func permissionMeta(_ perm: ModelPermission) -> (label: String, hint: String) {
        switch perm {
        case .READ_ONLY: return (L("只读", "Read-Only"), L("只读查看", "Read-only access"))
        case .APPROVAL: return (L("需审批", "Ask Approval"), L("执行前询问", "Ask before edits or commands"))
        case .AUTO_EDIT: return (L("自动改写", "Auto Edit"), L("仅当前工作区", "Workspace edits only; no shell"))
        case .FULL_ACCESS: return (L("完全放权", "Full Access"), L("自动执行命令", "Auto-run edits & shell commands"))
        }
    }

    public static func permissionShortLabel(_ perm: ModelPermission) -> String {
        switch perm {
        case .READ_ONLY: return L("只读", "Read-Only")
        case .APPROVAL: return L("需审批", "Ask")
        case .AUTO_EDIT: return L("自动改写", "Auto Edit")
        case .FULL_ACCESS: return L("完全放权", "Full Access")
        }
    }

    public static func worktreeLocationMeta(_ mode: WorktreeLocationMode) -> (label: String, pathHint: String, description: String) {
        switch mode {
        case .CENTRAL_CACHE:
            return (L("集中托管目录", "Central Cache"), "~/.milo/worktrees/<project>", L("所有项目分叉 worktree 统一收口管理，不污染源码树（推荐）", "Manage all project worktrees centrally without cluttering source trees (Recommended)"))
        case .SIBLING_DIR:
            return (L("项目同级目录", "Sibling Folder"), "<workspace>/<project>--<branch>", L("紧邻主仓库生成同级目录，适合桌面 IDE 并排打开对比", "Create sibling directories next to the main repo for side-by-side IDE comparison"))
        case .REPO_HIDDEN:
            return (L("仓库内子目录", "Hidden Repo Subdir"), "<project>/.worktrees", L("收纳在仓库内部隐藏子目录并自动写入本地忽略规则", "Store inside a hidden repo subfolder with automatic local gitignore rules"))
        }
    }

    public static func groupDiscussionMeta(_ mode: GroupDiscussionMode) -> (label: String, shortLabel: String, description: String) {
        switch mode {
        case .MENTION_ONLY:
            return (L("指定回应", "Mention Only"), L("指定", "Mention"), L("仅被 @ 或点选的队友回应，不点名仅记录消息", "Only @mentioned or selected teammates respond; unmentioned messages are logged"))
        case .PARALLEL:
            return (L("并行会诊", "Parallel"), L("并行", "Parallel"), L("全员各自独立输出视角方案，适合同题横向对比", "All members answer independently for side-by-side comparison"))
        case .ROUNDTABLE:
            return (L("圆桌轮流", "Roundtable"), L("圆桌", "Roundtable"), L("按顺序接力讨论并引用前序结论，持续推进共识", "Take turns building on earlier points toward consensus"))
        case .BLIND_REVIEW:
            return (L("独立盲评", "Blind Review"), L("盲评", "Blind"), L("首轮各自独立审阅互不可见，完成后再交叉复核", "Independent first pass hidden from peers, followed by cross-review"))
        }
    }

    public static var defaultFeatureTiles: [PinnableTile] {
        [
            PinnableTile(id: "tile_projects", title: L("项目", "Projects"), subtitle: L("管理项目与代码仓库", "Manage projects & repositories"), badge: L("入口", "Hub"), icon: .FOLDER, accentColor: "#1F6F58", kind: .FEATURE, targetId: "feat_projects"),
            PinnableTile(id: "tile_chief", title: L("幕僚长", "Chief of Staff"), subtitle: L("多引擎总控与任务派发", "Multi-engine orchestration & dispatch"), badge: L("入口", "Hub"), icon: .SPARKLE, accentColor: "#6D28D9", kind: .FEATURE, targetId: "feat_chief"),
            PinnableTile(id: "tile_scheduled_tasks", title: L("定时任务", "Scheduled"), subtitle: L("定时执行与自动提醒", "Scheduled runs & reminders"), badge: L("入口", "Hub"), icon: .CLOCK, accentColor: "#0F766E", kind: .FEATURE, targetId: "feat_scheduled_tasks"),
            PinnableTile(id: "tile_miniprograms", title: L("小程序", "Mini Apps"), subtitle: L("轻工具集合 · 即用即走", "Lightweight instant utilities"), badge: L("入口", "Hub"), icon: .MINI_PROGRAM, accentColor: "#0EA5E9", kind: .FEATURE, targetId: "feat_miniprograms"),
            PinnableTile(id: "tile_drawing", title: L("绘画", "Drawing"), subtitle: L("AI 绘图与画板导出", "AI image studio & canvas export"), badge: L("功能", "Tool"), icon: .DRAWING, accentColor: "#BE185D", kind: .FEATURE, targetId: "feat_drawing"),
            PinnableTile(id: "tile_voice", title: L("实时语音", "Live Voice"), subtitle: L("低延迟双工对话", "Low-latency duplex voice"), badge: L("功能", "Tool"), icon: .VOICE, accentColor: "#2B6CB0", kind: .FEATURE, targetId: "feat_voice"),
            PinnableTile(id: "tile_sandbox", title: L("代码沙盒", "Sandbox"), subtitle: L("片段运行与预览", "Run & preview code snippets"), badge: L("功能", "Tool"), icon: .CODE, accentColor: "#4338CA", kind: .FEATURE, targetId: "feat_sandbox"),
            PinnableTile(id: "tile_research", title: L("深度研究", "Deep Research"), subtitle: L("多源检索报告", "Multi-source research briefs"), badge: L("功能", "Tool"), icon: .GLOBE, accentColor: "#B45309", kind: .FEATURE, targetId: "feat_research")
        ]
    }

    public static func miniProgramSchemeMeta(_ scheme: MiniProgramScheme) -> (label: String, description: String) {
        switch scheme {
        case .DUAL_ACTIVE:
            return (L("双入口", "Dual Entry"), L("Bot 消息顶部入口与面板小程序卡片均可唤起", "Launch from both Bot top drawer and Panel mini-app cards"))
        case .SCHEME_1_BOT_PULL:
            return (L("Bot 优先", "Bot First"), L("在 Bot 消息顶部唤出小程序，面板保持极简", "Open mini-apps from Bot header; keep Panel minimal"))
        case .SCHEME_2_PANEL_FIXED:
            return (L("面板常驻", "Panel Pinned"), L("面板小程序卡片常驻，关闭 Bot 顶部入口", "Keep mini-apps pinned in Panel; hide Bot header entry"))
        }
    }

    public static var slashCommands: [SlashCommandMeta] {
        [
            SlashCommandMeta(id: .PLAN, command: "/plan", title: L("计划模式", "Plan Mode"), icon: .PLAN, keywords: "plan 计划 规划 步骤"),
            SlashCommandMeta(id: .AGENTS, command: "/agents", title: L("多 Agent 协同", "Multi-Agent"), icon: .USERS, keywords: "agents swarm teamwork 协同 多agent 并行 子代理 分工"),
            SlashCommandMeta(id: .COMPACT, command: "/compact", title: L("压缩上下文", "Compact Context"), icon: .SPARKLE, keywords: "compact 压缩 精简 token 上下文"),
            SlashCommandMeta(id: .NEW, command: "/new", title: L("新建对话", "New Chat"), icon: .NEW_CHAT, keywords: "new 新建 新对话 开启"),
            SlashCommandMeta(id: .MODEL, command: "/model", title: L("切换模型", "Switch Model"), icon: .SETTINGS, keywords: "model 模型 权限 思考 推理"),
            SlashCommandMeta(id: .FAST, command: "/fast", title: L("Fast 模式", "Fast Mode"), icon: .ZAP, keywords: "fast 极速 加速 速度"),
            SlashCommandMeta(id: .SCHEDULE, command: "/schedule", title: L("定时任务", "Schedule Task"), icon: .CLOCK, keywords: "schedule 定时 周期 每天 提醒"),
            SlashCommandMeta(id: .FORK, command: "/fork", title: L("分叉对话", "Fork Thread"), icon: .FORK, keywords: "fork 分叉 分支"),
            SlashCommandMeta(id: .CLEAR, command: "/clear", title: L("清空消息", "Clear Messages"), icon: .TRASH, keywords: "clear 清空 重置 清除")
        ]
    }

    public static var botAvatarCategories: [(key: BotAvatarCategory, label: String)] {
        [
            (.WOODLAND, L("萌宠森林", "Woodland")),
            (.OCEAN, L("极地海洋", "Ocean")),
            (.SKY, L("飞羽天空", "Sky")),
            (.SAVANNA, L("草原牧场", "Savanna")),
            (.CRITTER, L("奇趣灵兽", "Critters"))
        ]
    }

    public static var botAvatarStyles: [BotAvatarMeta] {
        [
            BotAvatarMeta(style: .KITSUNE_FOX, label: L("小狐狸", "Fox"), category: .WOODLAND, defaultColor: "#7357FF"),
            BotAvatarMeta(style: .MOCHI_BUNNY, label: L("糯米兔", "Bunny"), category: .WOODLAND, defaultColor: "#DC477D"),
            BotAvatarMeta(style: .SHIBA_INU, label: L("柴犬", "Shiba"), category: .WOODLAND, defaultColor: "#E68A15"),
            BotAvatarMeta(style: .NEKO_CAT, label: L("小黑猫", "Black Cat"), category: .WOODLAND, defaultColor: "#171922"),
            BotAvatarMeta(style: .BAMBOO_PANDA, label: L("圆滚熊猫", "Panda"), category: .WOODLAND, defaultColor: "#2563EB"),
            BotAvatarMeta(style: .RED_PANDA, label: L("小熊猫", "Red Panda"), category: .WOODLAND, defaultColor: "#EA580C"),
            BotAvatarMeta(style: .RACCOON_BANDIT, label: L("小浣熊", "Raccoon"), category: .WOODLAND, defaultColor: "#129E68"),
            BotAvatarMeta(style: .TEDDY_BEAR, label: L("泰迪熊", "Teddy Bear"), category: .WOODLAND, defaultColor: "#B45334"),
            BotAvatarMeta(style: .KOALA_NAP, label: L("树袋熊", "Koala"), category: .WOODLAND, defaultColor: "#6366F1"),
            BotAvatarMeta(style: .CHIPMUNK_PUFF, label: L("花栗鼠", "Chipmunk"), category: .WOODLAND, defaultColor: "#D97706"),

            BotAvatarMeta(style: .PENGUIN_PIP, label: L("小企鹅", "Penguin"), category: .OCEAN, defaultColor: "#26355E"),
            BotAvatarMeta(style: .BABY_SEAL, label: L("海豹宝宝", "Baby Seal"), category: .OCEAN, defaultColor: "#0891B2"),
            BotAvatarMeta(style: .SEA_OTTER, label: L("小海獭", "Sea Otter"), category: .OCEAN, defaultColor: "#A84B36"),
            BotAvatarMeta(style: .ORCA_WHALE, label: L("虎鲸宝宝", "Orca"), category: .OCEAN, defaultColor: "#0E94A6"),
            BotAvatarMeta(style: .NARWHAL_STAR, label: L("独角鲸", "Narwhal"), category: .OCEAN, defaultColor: "#4F46E5"),
            BotAvatarMeta(style: .AXOLOTL_GILL, label: L("六角恐龙", "Axolotl"), category: .OCEAN, defaultColor: "#F05A43"),
            BotAvatarMeta(style: .PUFFER_ROUND, label: L("小河豚", "Pufferfish"), category: .OCEAN, defaultColor: "#D97706"),
            BotAvatarMeta(style: .OCTO_TAKOYAKI, label: L("小章鱼", "Octopus"), category: .OCEAN, defaultColor: "#E11D48"),
            BotAvatarMeta(style: .JELLY_FLOAT, label: L("水母宝宝", "Jellyfish"), category: .OCEAN, defaultColor: "#9333EA"),
            BotAvatarMeta(style: .DOLPHIN_WAVE, label: L("小海豚", "Dolphin"), category: .OCEAN, defaultColor: "#0284C7"),

            BotAvatarMeta(style: .WISE_OWL, label: L("猫头鹰", "Wise Owl"), category: .SKY, defaultColor: "#171922"),
            BotAvatarMeta(style: .DUCKLING_QUACK, label: L("小黄鸭", "Duckling"), category: .SKY, defaultColor: "#CA7109"),
            BotAvatarMeta(style: .COCKATIEL_CREST, label: L("玄凤鹦鹉", "Cockatiel"), category: .SKY, defaultColor: "#EA580C"),
            BotAvatarMeta(style: .SWAN_CROWN, label: L("小天鹅", "Swan"), category: .SKY, defaultColor: "#4F46E5"),
            BotAvatarMeta(style: .TOUCAN_TROPIC, label: L("大嘴鸟", "Toucan"), category: .SKY, defaultColor: "#243047"),
            BotAvatarMeta(style: .KIWI_BERRY, label: L("奇异鸟", "Kiwi"), category: .SKY, defaultColor: "#4D7C0F"),
            BotAvatarMeta(style: .BAT_ECHO, label: L("小蝙蝠", "Bat"), category: .SKY, defaultColor: "#5B21B6"),
            BotAvatarMeta(style: .HUMMING_ZIP, label: L("小蜂鸟", "Hummingbird"), category: .SKY, defaultColor: "#059669"),
            BotAvatarMeta(style: .FLAMINGO_PINK, label: L("火烈鸟", "Flamingo"), category: .SKY, defaultColor: "#DB2777"),
            BotAvatarMeta(style: .CROW_SHADOW, label: L("小乌鸦", "Crow"), category: .SKY, defaultColor: "#25263C"),

            BotAvatarMeta(style: .CAPYBARA_ZEN, label: L("卡皮巴拉", "Capybara"), category: .SAVANNA, defaultColor: "#2B6BE6"),
            BotAvatarMeta(style: .CORGI_LOAF, label: L("小柯基", "Corgi"), category: .SAVANNA, defaultColor: "#D55315"),
            BotAvatarMeta(style: .LOP_LAMB, label: L("小绵羊", "Lamb"), category: .SAVANNA, defaultColor: "#7C3AED"),
            BotAvatarMeta(style: .HIGHLAND_CALF, label: L("小奶牛", "Calf"), category: .SAVANNA, defaultColor: "#9A452F"),
            BotAvatarMeta(style: .PIGLET_BOOP, label: L("小粉猪", "Piglet"), category: .SAVANNA, defaultColor: "#E83C73"),
            BotAvatarMeta(style: .GIRAFFE_SPOT, label: L("长颈鹿", "Giraffe"), category: .SAVANNA, defaultColor: "#CB7309"),
            BotAvatarMeta(style: .LION_MANE, label: L("小狮子", "Lion Cub"), category: .SAVANNA, defaultColor: "#C4580B"),
            BotAvatarMeta(style: .ELEPHANT_TRUNK, label: L("小象", "Elephant"), category: .SAVANNA, defaultColor: "#2563EB"),
            BotAvatarMeta(style: .FENNEC_RADAR, label: L("耳廓狐", "Fennec"), category: .SAVANNA, defaultColor: "#EF6430"),
            BotAvatarMeta(style: .DEER_FAWN, label: L("梅花鹿", "Fawn"), category: .SAVANNA, defaultColor: "#A4511B"),

            BotAvatarMeta(style: .FROG_RIBBIT, label: L("小青蛙", "Frog"), category: .CRITTER, defaultColor: "#16863D"),
            BotAvatarMeta(style: .CHAMELEON_CURL, label: L("变色龙", "Chameleon"), category: .CRITTER, defaultColor: "#059669"),
            BotAvatarMeta(style: .TURTLE_SHELL, label: L("小乌龟", "Turtle"), category: .CRITTER, defaultColor: "#08776D"),
            BotAvatarMeta(style: .HONEY_BEE, label: L("小蜜蜂", "Honey Bee"), category: .CRITTER, defaultColor: "#CA7109"),
            BotAvatarMeta(style: .LADYBUG_DOT, label: L("小瓢虫", "Ladybug"), category: .CRITTER, defaultColor: "#E11D48"),
            BotAvatarMeta(style: .SNAIL_COZY, label: L("小蜗牛", "Snail"), category: .CRITTER, defaultColor: "#9333EA"),
            BotAvatarMeta(style: .BABY_DINO, label: L("小恐龙", "Baby Dino"), category: .CRITTER, defaultColor: "#0E8A66"),
            BotAvatarMeta(style: .TRICERA_HORN, label: L("三角龙", "Triceratops"), category: .CRITTER, defaultColor: "#0891B2"),
            BotAvatarMeta(style: .BABY_DRAGON, label: L("小奶龙", "Baby Dragon"), category: .CRITTER, defaultColor: "#4F46E5"),
            BotAvatarMeta(style: .UNICORN_PUFF, label: L("独角兽", "Unicorn"), category: .CRITTER, defaultColor: "#BE32AA")
        ]
    }

    private static let modelCatalogLock = NSLock()
    nonisolated(unsafe) private static var _modelCatalog: [ModelOption] = defaultModelCatalog
    public static var modelCatalog: [ModelOption] {
        get { modelCatalogLock.withLock { _modelCatalog } }
        set { modelCatalogLock.withLock { _modelCatalog = newValue } }
    }

    public static let defaultModelCatalog: [ModelOption] = [
        ModelOption(
            provider: "Claude",
            name: "Claude 4.6 Opus",
            tag: "旗舰深度",
            contextWindowTokens: 200_000,
            supportedEfforts: [.LOW, .MEDIUM, .HIGH, .MAX],
            defaultEffort: .HIGH,
            supportsFastMode: true,
            fastModeHint: "Claude 极速输出通道，约 2.5x 生成速度"
        ),
        ModelOption(
            provider: "Claude",
            name: "Claude 4.6 Sonnet",
            tag: "主力高速",
            contextWindowTokens: 200_000,
            supportedEfforts: [.NONE, .LOW, .MEDIUM, .HIGH],
            defaultEffort: .MEDIUM,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "Claude",
            name: "Claude 4.5 Haiku",
            tag: "极致轻量",
            contextWindowTokens: 200_000,
            supportedEfforts: [.NONE, .LOW, .MEDIUM],
            defaultEffort: .LOW,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "ChatGPT",
            name: "GPT-5.4 Pro",
            tag: "复杂推理",
            contextWindowTokens: 256_000,
            supportedEfforts: [.MEDIUM, .HIGH, .MAX],
            defaultEffort: .HIGH,
            supportsFastMode: true,
            fastModeHint: "ChatGPT Priority 优先算力通道，约 2x 响应速度"
        ),
        ModelOption(
            provider: "ChatGPT",
            name: "GPT-5.4",
            tag: "全能均衡",
            contextWindowTokens: 256_000,
            supportedEfforts: [.LOW, .MEDIUM, .HIGH, .MAX],
            defaultEffort: .MEDIUM,
            supportsFastMode: true,
            fastModeHint: "ChatGPT Priority 优先算力通道，约 2x 响应速度"
        ),
        ModelOption(
            provider: "ChatGPT",
            name: "o3-pro",
            tag: "深度思考",
            contextWindowTokens: 200_000,
            supportedEfforts: [.LOW, .MEDIUM, .HIGH],
            defaultEffort: .HIGH,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "Antigravity",
            slug: "gemini-4-neon",
            name: "Gemini 4 Neon",
            tag: "旗舰推理",
            contextWindowTokens: 1_000_000,
            supportedEfforts: [.LOW, .MEDIUM, .HIGH, .XHIGH],
            defaultEffort: .HIGH,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "Antigravity",
            slug: "gemini-4-carbon",
            name: "Gemini 4 Carbon",
            tag: "均衡主力",
            contextWindowTokens: 1_000_000,
            supportedEfforts: [.LOW, .MEDIUM, .HIGH],
            defaultEffort: .HIGH,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "Antigravity",
            slug: "gemini-4-hydrogen",
            name: "Gemini 4 Hydrogen",
            tag: "多档推理",
            contextWindowTokens: 1_000_000,
            supportedEfforts: [.LOW, .MEDIUM, .HIGH, .XHIGH],
            defaultEffort: .MEDIUM,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "Antigravity",
            slug: "gemini-pro-orchestrator",
            name: "Orchestrator (Carbon)",
            tag: "多智能体编排",
            contextWindowTokens: 1_000_000,
            supportedEfforts: [],
            defaultEffort: .NONE,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "Antigravity",
            slug: "gemini-3.8-flash",
            name: "Gemini 3.8 Flash",
            tag: "高速极轻",
            contextWindowTokens: 1_000_000,
            supportedEfforts: [.LOW, .MEDIUM, .HIGH],
            defaultEffort: .MEDIUM,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "Antigravity",
            name: "Gemini 3.1 Pro",
            tag: "超长上下文",
            contextWindowTokens: 1_000_000,
            supportedEfforts: [.LOW, .MEDIUM, .HIGH],
            defaultEffort: .HIGH,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "Antigravity",
            name: "Gemini 3.1 Flash",
            tag: "毫秒响应",
            contextWindowTokens: 1_000_000,
            supportedEfforts: [.NONE, .MINIMAL, .LOW, .MEDIUM, .HIGH],
            defaultEffort: .LOW,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "DeepSeek",
            name: "DeepSeek R2",
            tag: "开源推理",
            contextWindowTokens: 128_000,
            supportedEfforts: [.MEDIUM, .HIGH, .MAX],
            defaultEffort: .HIGH,
            supportsFastMode: false
        ),
        ModelOption(
            provider: "DeepSeek",
            name: "DeepSeek V3.2",
            tag: "代码通用",
            contextWindowTokens: 128_000,
            supportedEfforts: [.NONE, .MEDIUM, .HIGH],
            defaultEffort: .MEDIUM,
            supportsFastMode: false
        )
    ]

    public static func buildSeedMemoryMarkdown(roleTag: String, workspacePath: String, notes: [String]) -> String {
        var lines = [
            "# MEMORY.md",
            "",
            "## 偏好与准则"
        ]
        if notes.isEmpty {
            lines.append("- 输出保持高信噪比，避免空泛总结")
        } else {
            lines.append(contentsOf: notes.map { "- \($0)" })
        }
        lines.append("")
        lines.append("## 环境与上下文")
        lines.append("- 职责定位：\(roleTag)")
        lines.append("- 默认工作区：`\(workspacePath)`")
        return lines.joined(separator: "\n")
    }

    public static func createInitialState() -> AppState {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let min: Int64 = 60_000
        let hour: Int64 = 3_600_000

        let dockItems: [DockBarItem] = [
            DockBarItem(id: coreChatId, title: "会话", icon: .CHAT, kind: .CORE_CHAT, accentColor: "#0F0F12", targetId: ""),
            DockBarItem(id: coreBotId, title: "Bot", icon: .BOT, kind: .CORE_BOT, accentColor: "#181920", targetId: "", badgeCount: 5),
            DockBarItem(id: corePanelId, title: "面板", icon: .PANEL, kind: .CORE_PANEL, accentColor: "#4F46E5", targetId: "")
        ]

        let projects: [ProjectItem] = [
            ProjectItem(
                id: "proj_nexus",
                name: "new-app-ai",
                branch: "main",
                subtitle: "移动端与桌面端核心工程",
                accentColor: "#1F6F58",
                isPinned: true,
                workspacePath: "~/Workspace/new-app-ai",
                diffFiles: [
                    ProjectDiffFile(
                        path: "desktop/Sources/MiloCore/Views/Chat/ChatWorkspaceView.swift",
                        status: .modified,
                        additions: 58,
                        deletions: 17,
                        turnScope: .last_turn,
                        hunk: "@@ -142,10 +142,18 @@\n-  legacyToolbar()\n+  CodexComposerTrackView(\n+    subagents: activeSubagents,\n+    diffAdded: totalDiffAdded,\n+    diffRemoved: totalDiffRemoved\n+  )"
                    ),
                    ProjectDiffFile(
                        path: "app/src/main/cpp/ui_physics_engine.cpp",
                        status: .modified,
                        additions: 42,
                        deletions: 8,
                        turnScope: .branch,
                        hunk: "@@ -84,6 +84,12 @@\n+  // 120Hz zero-allocation spring displacement\n+  jlong packed = packSpringState(pos, vel, settled);"
                    )
                ]
            ),
            ProjectItem(
                id: "proj_t3",
                name: "milo-mobile-demo",
                branch: "feat/dock",
                subtitle: "多项目工作区同步",
                accentColor: "#4338CA",
                isPinned: false,
                workspacePath: "~/Workspace/milo-mobile-demo",
                diffFiles: [
                    ProjectDiffFile(
                        path: "src/dock/MagneticSlotLayout.kt",
                        status: .modified,
                        additions: 34,
                        deletions: 11,
                        turnScope: .last_turn,
                        hunk: "@@ -41,5 +41,9 @@\n+  fun snapToNearestSlot(x: Float): Int {\n+    return slots.indices.minByOrNull { abs(slots[it].centerX - x) } ?: 0\n+  }"
                    )
                ]
            ),
            ProjectItem(
                id: "proj_bot",
                name: "bot-runtime",
                branch: "release",
                subtitle: "Bot 消息推送与编排",
                accentColor: "#2B6CB0",
                isPinned: false,
                workspacePath: "~/Workspace/bot-runtime",
                diffFiles: [
                    ProjectDiffFile(
                        path: "runtime/Dispatcher.swift",
                        status: .added,
                        additions: 48,
                        deletions: 0,
                        turnScope: .branch,
                        hunk: "@@ -0,0 +1,12 @@\n+func dispatchTicket(goal: String, engine: String) -> BotTicketItem {\n+  return BotTicketItem(id: UUID().uuidString, title: goal, engineName: engine, status: .RUNNING, summary: \"已派发\")\n+}"
                    )
                ]
            )
        ]

        let sessions: [ChatSession] = [
            ChatSession(
                id: "sess_home",
                title: "新对话",
                projectId: nil,
                groupLabel: "今天",
                modelName: "Claude 4.6 Opus",
                updatedAt: "刚刚",
                messages: [],
                providerName: "Claude",
                reasoningEffort: .HIGH,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false
            ),
            ChatSession(
                id: "sess_1",
                title: "极简三底栏交互规范与动效节奏",
                projectId: "proj_nexus",
                groupLabel: "new-app-ai",
                modelName: "Claude 4.6 Opus",
                updatedAt: "刚刚",
                messages: [
                    ChatMessage(
                        id: "m1",
                        isUser: true,
                        text: "帮我把项目会话、Bot 双底栏和可拖拽工具面板整合成一套克制、耐看的原生端前端。",
                        timestamp: "14:02"
                    ),
                    ChatMessage(
                        id: "m2",
                        isUser: false,
                        text: [
                            "核心视觉与交互规范已收束为三层结构：",
                            "",
                            "- **极简三栏桌面壳**：左栏保留线程树与快捷导航，中栏纯净居中文档流，右栏按需展开 Diff 审查。",
                            "- **框内直切模型**：点按输入框胶囊即可切换 `Claude`、`ChatGPT`、`Antigravity` 与 `DeepSeek` 推理强度。",
                            "- **零小字噪音哲学**：全域字体 `>= 13pt`，收起无谓时间戳与堆叠标签，保证一目了然的阅读呼吸感。",
                            "",
                            "> 全链路采用原生 SwiftUI + Swift 6 `@Observable` 单时钟状态驱动，零 WebView 开销。"
                        ].joined(separator: "\n"),
                        timestamp: "14:02",
                        codeSnippet: "struct DockSlot {\n    let index: Int\n    let targetOffset: CGFloat\n    let isMagneticActive: Bool\n}",
                        codeLanguage: "Swift 6",
                        modelTag: "Claude · Claude 4.6 Opus · 推理:高",
                        providerName: "Claude",
                        modelName: "Claude 4.6 Opus",
                        effortLabel: "高"
                    )
                ],
                providerName: "Claude",
                reasoningEffort: .HIGH,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                diffAdded: 58,
                diffRemoved: 17,
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sess_2",
                title: "列表滑动与圆角阴影层级规范",
                projectId: "proj_nexus",
                groupLabel: "new-app-ai",
                modelName: "GPT-5.4 Pro",
                updatedAt: "进行中",
                messages: [
                    ChatMessage(id: "m3", isUser: true, text: "怎样让卡片在浅灰底色上显得高级而不杂乱？", timestamp: "13:10"),
                    ChatMessage(
                        id: "m4",
                        isUser: false,
                        text: "## 极简浅灰与纯净白分层\n\n- 收掉高饱和彩色描边，主内容统一使用纯白卡片配 **`0.5pt` 浅灰发丝线**与柔和漫射阴影。\n- 顶部栏和底部输入框采用统一半透明微磨砂层级，突出内容呼吸感。",
                        timestamp: "13:10",
                        modelTag: "ChatGPT · GPT-5.4 Pro · 推理:高",
                        providerName: "ChatGPT",
                        modelName: "GPT-5.4 Pro",
                        effortLabel: "高"
                    )
                ],
                providerName: "ChatGPT",
                reasoningEffort: .HIGH,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                isRunning: true,
                subagentStatus: .RUNNING,
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sess_5",
                title: "WindowInsets 动画与零重排优化",
                projectId: "proj_nexus",
                groupLabel: "new-app-ai",
                modelName: "Claude 4.6 Sonnet",
                updatedAt: "昨天",
                messages: [
                    ChatMessage(id: "m13", isUser: true, text: "为什么收起键盘时底部文本框动画不能用 AutoTransition？", timestamp: "昨天"),
                    ChatMessage(
                        id: "m14",
                        isUser: false,
                        text: "`TransitionManager` 会在每一帧触发 Measure/Layout 重排，导致界面滞后；改用单时钟 `WindowInsetsAnimationCompat` 或 SwiftUI 原生弹簧驱动即可做到严格 1:1 贴合。",
                        timestamp: "昨天",
                        modelTag: "Claude · Claude 4.6 Sonnet · 推理:中",
                        providerName: "Claude",
                        modelName: "Claude 4.6 Sonnet",
                        effortLabel: "中"
                    )
                ],
                providerName: "Claude",
                reasoningEffort: .MEDIUM,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                isPinned: true,
                hasUnreadCompletion: true,
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sess_6",
                title: "会话节点分叉与跨项目迁移流程",
                projectId: "proj_nexus",
                groupLabel: "new-app-ai",
                modelName: "Gemini 3.1 Pro",
                updatedAt: "前天",
                messages: [
                    ChatMessage(id: "m15", isUser: true, text: "分叉对话时如何让用户选择延续当前项目还是切去新建项目？", timestamp: "前天"),
                    ChatMessage(
                        id: "m16",
                        isUser: false,
                        text: "每条回复底部提供 **「从此处分叉」** 入口，打开面板即可选择 `当前项目新会话`、`独立对话` 或 `新建项目并分叉`，一键切片生成独立分支。",
                        timestamp: "前天",
                        modelTag: "Antigravity · Gemini 3.1 Pro · 推理:高",
                        providerName: "Antigravity",
                        modelName: "Gemini 3.1 Pro",
                        effortLabel: "高"
                    )
                ],
                providerName: "Antigravity",
                reasoningEffort: .HIGH,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sess_3",
                title: "底部悬浮栏磁吸插槽过渡",
                projectId: "proj_t3",
                groupLabel: "milo-mobile-demo",
                modelName: "Claude 4.6 Opus",
                updatedAt: "昨天",
                messages: [
                    ChatMessage(id: "m5", isUser: true, text: "拖拽卡片靠近导航栏时怎么给用户清晰落点？", timestamp: "昨天"),
                    ChatMessage(
                        id: "m6",
                        isUser: false,
                        text: "当指针拖入导航栏感应区时，高亮轮廓提示落点并平滑让位，释放即可完成固定。",
                        timestamp: "昨天",
                        modelTag: "Claude · Claude 4.6 Opus · 推理:中",
                        providerName: "Claude",
                        modelName: "Claude 4.6 Opus",
                        effortLabel: "中"
                    )
                ],
                providerName: "Claude",
                reasoningEffort: .MEDIUM,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                hasUnreadCompletion: true,
                diffAdded: 34,
                diffRemoved: 11,
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sess_4",
                title: "Bot 增量会话状态同步",
                projectId: "proj_bot",
                groupLabel: "bot-runtime",
                modelName: "Gemini 3.1 Pro",
                updatedAt: "3天前",
                messages: [
                    ChatMessage(id: "m7", isUser: true, text: "Bot 消息列表如何兼顾未读数提示与简洁视觉？", timestamp: "3天前"),
                    ChatMessage(
                        id: "m8",
                        isUser: false,
                        text: "列表项精简为 **萌宠头像 + 单行名称 + 状态圆点/未读数**，省去密集时间戳与副标题，阅读一眼扫清。",
                        timestamp: "3天前",
                        modelTag: "Antigravity · Gemini 3.1 Pro · 推理:高",
                        providerName: "Antigravity",
                        modelName: "Gemini 3.1 Pro",
                        effortLabel: "高"
                    )
                ],
                providerName: "Antigravity",
                reasoningEffort: .HIGH,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                diffAdded: 48,
                diffRemoved: 0,
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sess_free_multi",
                title: "多 Agent 协同：渲染管线与并发审查",
                projectId: nil,
                groupLabel: "今天",
                modelName: "Claude 4.6 Opus",
                updatedAt: "刚刚",
                messages: [
                    ChatMessage(
                        id: "m_multi_u1",
                        isUser: true,
                        text: "请启动多 Agent 协同，并行排查列表滚动与渲染帧率，给出零重排补丁并做独立边界审查。",
                        timestamp: "刚刚"
                    ),
                    ChatMessage(
                        id: "m_multi_a1",
                        isUser: false,
                        text: [
                            "已分派 **3 个子代理** 在各自独立上下文并行推进，核心汇总如下：",
                            "",
                            "1. **定位根因**：消息列表绑定复杂 Markdown 时存在重复正则编译与重排开销。",
                            "2. **零重排改造**：将匹配规则收敛为静态常量，并统一下沉到原生图形管线（`+58 -17`）。",
                            "3. **独立验证**：正在做深浅色对比度与大字号排版核验；点击底部 **子代理胶囊** 可切入任意子代理对话。"
                        ].joined(separator: "\n"),
                        timestamp: "刚刚",
                        modelTag: "Claude · Claude 4.6 Opus · 推理:高",
                        providerName: "Claude",
                        modelName: "Claude 4.6 Opus",
                        effortLabel: "高"
                    )
                ],
                providerName: "Claude",
                reasoningEffort: .HIGH,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: true,
                isPinned: true,
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sa_seed_1",
                title: "性能热点调研",
                projectId: nil,
                groupLabel: "今天",
                modelName: "Claude 4.6 Sonnet",
                updatedAt: "刚刚",
                messages: [
                    ChatMessage(id: "m_sa1_u1", isUser: true, text: "在只读沙箱扫描渲染路径，定位掉帧与重排来源。", timestamp: "刚刚"),
                    ChatMessage(
                        id: "m_sa1_a1",
                        isUser: false,
                        text: "### 性能热点定位（只读调研）\n\n- **高亮与分段正则**：静态规则全部保持预编译，避免每条消息绑定时重复分配。\n- **视图层级简化**：折叠多余嵌套容器，采用零开销 Canvas 与原生列表复用。",
                        timestamp: "刚刚",
                        modelTag: "Claude · Claude 4.6 Sonnet · 推理:中",
                        providerName: "Claude",
                        modelName: "Claude 4.6 Sonnet",
                        effortLabel: "中"
                    )
                ],
                providerName: "Claude",
                reasoningEffort: .MEDIUM,
                permission: .READ_ONLY,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                parentSessionId: "sess_free_multi",
                subagentStatus: .COMPLETED,
                subagentRoleBadge: "只读调研",
                isolationBadge: "只读沙箱",
                durationLabel: "4.8s",
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sa_seed_2",
                title: "零重排补丁实现",
                projectId: nil,
                groupLabel: "今天",
                modelName: "GPT-5.4 Pro",
                updatedAt: "刚刚",
                messages: [
                    ChatMessage(id: "m_sa2_u1", isUser: true, text: "在隔离 Worktree (wt/perf) 内实现原生 120Hz 复用与零重排过渡。", timestamp: "刚刚"),
                    ChatMessage(
                        id: "m_sa2_a1",
                        isUser: false,
                        text: "### 隔离分支改动明细（`wt/perf`）\n\n- 减少复杂状态重组带来的无效刷新。\n- 动画与过渡稳定锁定 **120Hz**（`+58 -17`）。",
                        timestamp: "刚刚",
                        codeSnippet: "Canvas { context, size in\n    drawAvatarVectors(in: context, size: size)\n}",
                        codeLanguage: "Swift",
                        modelTag: "ChatGPT · GPT-5.4 Pro · 推理:高",
                        providerName: "ChatGPT",
                        modelName: "GPT-5.4 Pro",
                        effortLabel: "高"
                    )
                ],
                providerName: "ChatGPT",
                reasoningEffort: .HIGH,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                parentSessionId: "sess_free_multi",
                subagentStatus: .NEEDS_REVIEW,
                subagentRoleBadge: "代码实施",
                isolationBadge: "wt/perf",
                diffAdded: 58,
                diffRemoved: 17,
                durationLabel: "11.6s",
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sa_seed_3",
                title: "独立回归与边界审查",
                projectId: nil,
                groupLabel: "今天",
                modelName: "Gemini 3.1 Pro",
                updatedAt: "刚刚",
                messages: [
                    ChatMessage(id: "m_sa3_u1", isUser: true, text: "独立复核 wt/perf 补丁的深浅色对比度、搜索高亮与大字号边界。", timestamp: "刚刚"),
                    ChatMessage(
                        id: "m_sa3_a1",
                        isUser: false,
                        text: "### 独立交叉审查进度\n\n- 深浅色卡片描边均派生自 `MiloPalette`，无颜色硬编码。\n- 正在执行全量字号下限（`>= 13pt`）与键盘快捷键回归核验…",
                        timestamp: "刚刚",
                        modelTag: "Antigravity · Gemini 3.1 Pro · 推理:高",
                        providerName: "Antigravity",
                        modelName: "Gemini 3.1 Pro",
                        effortLabel: "高"
                    )
                ],
                providerName: "Antigravity",
                reasoningEffort: .HIGH,
                permission: .READ_ONLY,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                isRunning: true,
                parentSessionId: "sess_free_multi",
                subagentStatus: .RUNNING,
                subagentRoleBadge: "交叉审查",
                isolationBadge: "验证沙箱",
                durationLabel: "运行中",
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sess_free_1",
                title: "AI 原生桌面端信息密度思考",
                projectId: nil,
                groupLabel: "今天",
                modelName: "Claude 4.6 Opus",
                updatedAt: "11:40",
                messages: [
                    ChatMessage(id: "m9", isUser: true, text: "独立会话和项目会话平时怎么区分使用？", timestamp: "11:40"),
                    ChatMessage(
                        id: "m10",
                        isUser: false,
                        text: "随手查询、灵感碰撞和日常问答放在独立会话里最轻快；涉及持续迭代的代码或文档则归入具体项目，方便按 `Worktree` 工作区回溯。",
                        timestamp: "11:40",
                        modelTag: "Claude · Claude 4.6 Opus · 推理:中",
                        providerName: "Claude",
                        modelName: "Claude 4.6 Opus",
                        effortLabel: "中"
                    )
                ],
                providerName: "Claude",
                reasoningEffort: .MEDIUM,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                isPinned: true,
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sess_free_2",
                title: "周末清澄白河手冲咖啡路线",
                projectId: nil,
                groupLabel: "最近 7 天",
                modelName: "GPT-5.4",
                updatedAt: "周二",
                messages: [
                    ChatMessage(id: "m11", isUser: true, text: "推荐 3 家适合安静坐着看书的咖啡馆。", timestamp: "周二"),
                    ChatMessage(
                        id: "m12",
                        isUser: false,
                        text: "1. **Koffee Mameya**（手冲风味单极细致）\n2. **Allpress Espresso**（木质仓库挑高开阔）\n3. **Fukadaso Cafe**（老仓库改造，氛围安静）",
                        timestamp: "周二",
                        modelTag: "ChatGPT · GPT-5.4 · 推理:低",
                        providerName: "ChatGPT",
                        modelName: "GPT-5.4",
                        effortLabel: "低"
                    )
                ],
                providerName: "ChatGPT",
                reasoningEffort: .LOW,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                hasCustomTitle: true,
                messageSeq: 2
            ),
            ChatSession(
                id: "sess_free_3",
                title: "SwiftUI 与原生 Android 渲染管线对比",
                projectId: nil,
                groupLabel: "今天",
                modelName: "DeepSeek R2",
                updatedAt: "昨天",
                messages: [
                    ChatMessage(id: "m17", isUser: true, text: "RenderNode 与 CoreAnimation 在弹簧打断时有什么异同？", timestamp: "昨天"),
                    ChatMessage(
                        id: "m18",
                        isUser: false,
                        text: "核心都在保持**初速度连续**与**零无效 Layout Pass**：macOS 原生 SwiftUI 结合 CoreAnimation / Metal 管线即可零 Web 开销跑满刷新率。",
                        timestamp: "昨天",
                        modelTag: "DeepSeek · DeepSeek R2 · 推理:高",
                        providerName: "DeepSeek",
                        modelName: "DeepSeek R2",
                        effortLabel: "高"
                    )
                ],
                providerName: "DeepSeek",
                reasoningEffort: .HIGH,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                hasCustomTitle: true,
                messageSeq: 2
            )
        ]

        let bots: [BotContact] = [
            BotContact(
                id: "bot_chief",
                name: "幕僚长 · 总控",
                roleTag: "目标拆解与调度",
                category: "星标助手",
                model: "Claude 4.6 Opus",
                avatarColor: "#171922",
                avatarGlyph: "帅",
                isStarred: true,
                statusText: "Mac · 调度 3 张工单",
                handle: "@chief",
                hostId: "dev_macbook_host",
                providerName: "Claude",
                fallbackModel: "GPT-5.4 Pro",
                effort: .MAX,
                permission: .AUTO_EDIT,
                roleKind: .DISPATCHER,
                workspacePath: "~/Workspace/new-app-ai",
                runState: .RUNNING,
                skills: ["工单拆解", "多引擎派发", "结果汇总", "Git 审查"],
                memories: ["先确认架构边界再并行派出工单", "所有改代码工单必须附带单测验证摘要"],
                cronLabel: "工作日 09:30 晨间拆解",
                authorizedPeerIds: ["bot_arch", "bot_git", "bot_ui"],
                avatarStyle: .WISE_OWL,
                soulPrompt: "负责接收你的高层目标，先厘清架构与模块边界，再拆解为可独立验证的子工单派发给各专业助手，并汇总最终验收结论。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "目标拆解与调度", workspacePath: "~/Workspace/new-app-ai", notes: ["先确认架构边界再并行派出工单", "所有改代码工单必须附带单测验证摘要"])
            ),
            BotContact(
                id: "bot_arch",
                name: "代码架构师",
                roleTag: "系统与重构",
                category: "星标助手",
                model: "Claude 4.6 Opus",
                avatarColor: "#7357FF",
                avatarGlyph: "构",
                isStarred: true,
                statusText: "Mac · 等待确认方案",
                handle: "@arch",
                hostId: "dev_macbook_host",
                providerName: "Claude",
                fallbackModel: "GPT-5.4 Pro",
                effort: .HIGH,
                permission: .AUTO_EDIT,
                roleKind: .SPECIALIST,
                workspacePath: "~/Workspace/new-app-ai",
                runState: .QUESTION_PENDING,
                skills: ["Swift 6 并发调优", "零重排动画审查", "Worktree 管理"],
                memories: ["保持单时钟状态驱动", "严格遵守字号下限 13pt 无杂讯排版"],
                cronLabel: nil,
                authorizedPeerIds: ["bot_chief", "bot_git"],
                avatarStyle: .KITSUNE_FOX,
                soulPrompt: "专注核心系统架构设计、Swift 6 / C++20 原生性能调优与渲染管线重构，坚持零多余分配与最小改动原则。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "系统与重构", workspacePath: "~/Workspace/new-app-ai", notes: ["保持单时钟状态驱动", "严格遵守字号下限 13pt 无杂讯排版"])
            ),
            BotContact(
                id: "bot_git",
                name: "PR 审查助手",
                roleTag: "变更检查",
                category: "研发与工程",
                model: "Claude 4.6 Opus",
                avatarColor: "#129E68",
                avatarGlyph: "审",
                isStarred: true,
                statusText: "Dev-Server · 待你批准",
                handle: "@review",
                hostId: "dev_ubuntu_dev",
                providerName: "Claude",
                fallbackModel: "DeepSeek R2",
                effort: .HIGH,
                permission: .APPROVAL,
                roleKind: .SPECIALIST,
                workspacePath: "~/Workspace/milo-mobile-demo",
                runState: .APPROVAL_PAUSED,
                skills: ["Run Diff 审查", "静态检查", "包体积基线"],
                memories: ["Release 产物保持精简并通过全量单测"],
                cronLabel: nil,
                authorizedPeerIds: ["bot_chief", "bot_arch"],
                avatarStyle: .RACCOON_BANDIT,
                soulPrompt: "严格把关每一次代码变更、静态检查与产物基线，涉及远端推送或高风险操作前必须征得你的明确批准。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "变更检查", workspacePath: "~/Workspace/milo-mobile-demo", notes: ["Release 产物保持精简并通过全量单测"])
            ),
            BotContact(
                id: "bot_ui",
                name: "视觉设计导师",
                roleTag: "排版与交互",
                category: "星标助手",
                model: "GPT-5.4 Pro",
                avatarColor: "#F05A43",
                avatarGlyph: "美",
                isStarred: true,
                statusText: "Mac · 随时沟通",
                handle: "@design",
                hostId: "dev_macbook_host",
                providerName: "ChatGPT",
                fallbackModel: "Claude 4.6 Opus",
                effort: .HIGH,
                permission: .AUTO_EDIT,
                roleKind: .SPECIALIST,
                workspacePath: "~/Workspace/new-app-ai",
                runState: .IDLE,
                skills: ["Codex 布局规范", "克制阴影层次", "大字号高可读"],
                memories: ["主内容统一纯白/深灰卡片配 0.5pt 发丝线", "坚决避免密麻小字噪音"],
                cronLabel: nil,
                authorizedPeerIds: ["bot_chief", "bot_arch"],
                avatarStyle: .AXOLOTL_GILL,
                soulPrompt: "把控 Quiet Luxury 与 Codex 桌面审美、字号层级、留白呼吸感与流畅动效，消除一切繁杂小字噪音。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "排版与交互", workspacePath: "~/Workspace/new-app-ai", notes: ["主内容统一纯白/深灰卡片配 0.5pt 发丝线", "坚决避免密麻小字噪音"])
            ),
            BotContact(
                id: "bot_ops",
                name: "运维值班官",
                roleTag: "容器与健康",
                category: "研发与工程",
                model: "Gemini 3.1 Pro",
                avatarColor: "#2B6BE6",
                avatarGlyph: "维",
                isStarred: false,
                statusText: "Home-NAS · 请求接管",
                handle: "@ops",
                hostId: "dev_home_nas",
                providerName: "Antigravity",
                fallbackModel: "Claude 4.6 Sonnet",
                effort: .MEDIUM,
                permission: .APPROVAL,
                roleKind: .SPECIALIST,
                workspacePath: "/srv/ops/nexus-relay",
                runState: .TAKEOVER_REQUIRED,
                skills: ["容器健康巡检", "VPS 中转检测", "日志聚合"],
                memories: ["生产节点 SSH 续签须由人工在终端二次确认"],
                cronLabel: "每 4 小时巡检",
                authorizedPeerIds: ["bot_chief"],
                avatarStyle: .CAPYBARA_ZEN,
                soulPrompt: "巡检容器状态、内网穿透与服务器健康指标，发现异常或认证过期时第一时间暂停并提醒你接管。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "容器与健康", workspacePath: "/srv/ops/nexus-relay", notes: ["生产节点 SSH 续签须由人工在终端二次确认"])
            ),
            BotContact(
                id: "bot_sql",
                name: "数据优化师",
                roleTag: "索引与查询",
                category: "研发与工程",
                model: "DeepSeek R2",
                avatarColor: "#0E94A6",
                avatarGlyph: "数",
                isStarred: false,
                statusText: "Dev-Server · 空闲待命",
                handle: "@sql",
                hostId: "dev_ubuntu_dev",
                providerName: "DeepSeek",
                fallbackModel: "Gemini 3.1 Pro",
                effort: .HIGH,
                permission: .READ_ONLY,
                roleKind: .SPECIALIST,
                workspacePath: "~/Workspace/bot-runtime",
                runState: .IDLE,
                skills: ["SQLite WAL 调优", "索引诊断"],
                memories: ["超过 15ms 的慢查询立即输出执行计划"],
                cronLabel: nil,
                authorizedPeerIds: [],
                avatarStyle: .ORCA_WHALE,
                soulPrompt: "诊断慢查询、索引命中率与本地存储结构，提供可量化的查询优化方案与迁移脚本建议。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "索引与查询", workspacePath: "~/Workspace/bot-runtime", notes: ["超过 15ms 的慢查询立即输出执行计划"])
            ),
            BotContact(
                id: "bot_daily",
                name: "日报总结官",
                roleTag: "纪要整理",
                category: "效率与创作",
                model: "Gemini 3.1 Pro",
                avatarColor: "#E68A15",
                avatarGlyph: "报",
                isStarred: false,
                statusText: "Mac · 每日 18:00 推送",
                handle: "@daily",
                hostId: "dev_macbook_host",
                providerName: "Antigravity",
                fallbackModel: "GPT-5.4",
                effort: .LOW,
                permission: .READ_ONLY,
                roleKind: .SPECIALIST,
                workspacePath: "~/Workspace/new-app-ai",
                runState: .SCHEDULED_WATCH,
                skills: ["Git 提交归档", "版本日志生成"],
                memories: ["按「已完成 / 待验收 / 下一步」三段输出"],
                cronLabel: "每天 18:00 推送",
                authorizedPeerIds: [],
                avatarStyle: .SHIBA_INU,
                soulPrompt: "按时汇总工程提交记录与任务进展，按「已完成 / 待确认 / 下一步」输出精炼简报，不写空话套话。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "纪要整理", workspacePath: "~/Workspace/new-app-ai", notes: ["按「已完成 / 待验收 / 下一步」三段输出"])
            ),
            BotContact(
                id: "bot_pm",
                name: "产品搭档",
                roleTag: "需求梳理",
                category: "效率与创作",
                model: "GPT-5.4 Pro",
                avatarColor: "#DC477D",
                avatarGlyph: "品",
                isStarred: false,
                statusText: "Mac · 等待输入",
                handle: "@pm",
                hostId: "dev_macbook_host",
                providerName: "ChatGPT",
                fallbackModel: "Claude 4.6 Sonnet",
                effort: .MEDIUM,
                permission: .AUTO_EDIT,
                roleKind: .SPECIALIST,
                workspacePath: "~/Workspace/new-app-ai",
                runState: .IDLE,
                skills: ["需求拆解", "边界用例核查"],
                memories: ["电脑端与手机端能力完整对齐，减少视觉碎片"],
                cronLabel: nil,
                authorizedPeerIds: [],
                avatarStyle: .MOCHI_BUNNY,
                soulPrompt: "帮你把模糊想法梳理成清晰的用户流程、交互细节与边界验收清单，优先保障桌面端与手机端体验一致性。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "需求梳理", workspacePath: "~/Workspace/new-app-ai", notes: ["电脑端与手机端能力完整对齐，减少视觉碎片"])
            )
        ]

        let botConversations: [BotConversation] = [
            BotConversation(
                botId: "bot_arch",
                unreadCount: 2,
                lastTime: "14:08",
                messages: [],
                id: "bconv_group_arch",
                title: "new-app-ai 架构评议群",
                kind: .GROUP,
                memberBotIds: ["bot_arch", "bot_ui", "bot_git"],
                hostId: "dev_macbook_host",
                projectId: "proj_nexus",
                isPinned: true,
                runState: .IDLE,
                discussionMode: .PARALLEL,
                topics: [
                    BotGroupTopic(
                        id: "topic_all",
                        title: "全部讨论",
                        messages: [
                            BotChatBubble(
                                id: "bg_u1",
                                isFromUser: true,
                                text: "请三位一起评估下电脑端原生 Swift 6 + SwiftUI 的 Codex 三栏交互与字体舒适度方案。",
                                timestamp: "14:04",
                                createdAtMs: now - 16 * min
                            ),
                            BotChatBubble(
                                id: "bg_a1",
                                isFromUser: false,
                                text: "**架构侧结论**：已全部采用 Swift 6 `@MainActor @Observable` + SwiftUI 原生 Canvas 构建，零 WebView 内存占用，支持硬件加速响应。",
                                timestamp: "14:06",
                                speakerBotId: "bot_arch",
                                engineBadge: "Claude 4.6 Opus",
                                processSteps: [
                                    BotProcessStep(
                                        title: "检查 Swift 6 并发模型",
                                        command: "swift build --configuration release",
                                        durationLabel: "0.4s",
                                        outputLog: "Zero data-race warnings under strict concurrency mode."
                                    ),
                                    BotProcessStep(
                                        title: "核对矢量头像绘制耗时",
                                        command: "inspect Canvas 50 avatars benchmark",
                                        durationLabel: "0.2s",
                                        outputLog: "All 50 vector paths rasterize in < 0.8ms via Metal."
                                    )
                                ],
                                createdAtMs: now - 14 * min
                            ),
                            BotChatBubble(
                                id: "bg_u2",
                                isFromUser: false,
                                text: "**视觉侧结论**：彻底清理列表里的密集小字，正文字号定为 `14.5pt–15.5pt`，最小辅助文字也锁定在 `>= 13pt`，版面非常通透。",
                                timestamp: "14:07",
                                speakerBotId: "bot_ui",
                                engineBadge: "GPT-5.4 Pro",
                                createdAtMs: now - 13 * min
                            ),
                            BotChatBubble(
                                id: "bg_g1",
                                isFromUser: false,
                                text: "**审查侧补充**：所有手机端核心能力（分叉、子代理、Slash 命令、Diff 引用追问、Bot 群聊/旁聊、`MEMORY.md`）均已纳入并配套单测。",
                                timestamp: "14:08",
                                speakerBotId: "bot_git",
                                engineBadge: "Claude 4.6 Opus",
                                createdAtMs: now - 12 * min
                            )
                        ]
                    ),
                    BotGroupTopic(
                        id: "topic_fps",
                        title: "120Hz 帧率专项",
                        messages: [
                            BotChatBubble(
                                id: "bgt_1",
                                isFromUser: false,
                                text: "已开启群内专项话题：本话题保留群成员与讨论模式，独立保存上下文与草稿。",
                                timestamp: "13:30",
                                speakerBotId: "bot_arch",
                                engineBadge: "Claude 4.6 Opus",
                                createdAtMs: now - 50 * min
                            )
                        ]
                    )
                ],
                activeTopicId: "topic_all",
                orderSeq: 960,
                soulPrompt: "多角色并行协同架构设计与工程评审，输出高信噪比共识与可执行结论。"
            ),
            BotConversation(
                botId: "bot_git",
                unreadCount: 1,
                lastTime: "14:05",
                messages: [
                    BotChatBubble(
                        id: "bgit_1",
                        isFromUser: false,
                        text: "已完成 `feat/codex-mac` 本轮代码静检与差异梳理，等待你确认是否执行远端推送。",
                        timestamp: "14:03",
                        speakerBotId: "bot_git",
                        engineBadge: "Claude 4.6 Opus",
                        processSteps: [
                            BotProcessStep(
                                title: "静态检查与单测基线",
                                command: "swift test && swiftlint",
                                durationLabel: "2.4s",
                                outputLog: "All XCTest suites passed, 0 warnings."
                            )
                        ],
                        approvalCard: BotApprovalCard(
                            id: "appr_git_push",
                            title: "执行全量测试并推送远端分支",
                            hostName: "Dev-Server",
                            commandPreview: "swift test --parallel && git push origin feat/codex-mac",
                            riskLabel: "高权限命令 · 需确认",
                            decision: .PENDING
                        ),
                        runDiffCard: BotRunDiffCard(
                            summary: "本轮改动 · 3 个文件 +184 -42",
                            files: [
                                BotDiffFile(
                                    path: "Sources/MiloCore/Views/Components/BotAvatarView.swift",
                                    additions: 118,
                                    deletions: 3,
                                    diffSnippet: "+ Canvas { context, size in\n+   drawAvatarGeometry(style: style, color: color)\n+ }"
                                ),
                                BotDiffFile(
                                    path: "Sources/MiloCore/Views/Sidebar/SidebarView.swift",
                                    additions: 52,
                                    deletions: 31,
                                    diffSnippet: "- HStack { timeLabel; modelTag; preview }\n+ SingleLineThreadRow(title: session.title, status: state)"
                                ),
                                BotDiffFile(
                                    path: "Sources/MiloCore/Theme/MiloTheme.swift",
                                    additions: 14,
                                    deletions: 8,
                                    diffSnippet: "+ static let xs: CGFloat = 13\n+ static let base: CGFloat = 14.5"
                                )
                            ]
                        ),
                        createdAtMs: now - 15 * min
                    )
                ],
                id: "bconv_git_pr",
                title: "PR 审查与上线检查",
                kind: .DIRECT,
                memberBotIds: ["bot_git"],
                hostId: "dev_ubuntu_dev",
                projectId: "proj_t3",
                runState: .APPROVAL_PAUSED,
                orderSeq: 920,
                soulPrompt: "严格把关每一次代码变更、静态检查与包体积基线，涉及远端推送或高风险操作前必须征得你的明确批准。"
            ),
            BotConversation(
                botId: "bot_chief",
                unreadCount: 1,
                lastTime: "14:02",
                messages: [
                    BotChatBubble(
                        id: "bc_chief_u1",
                        isFromUser: true,
                        text: "把原生桌面端第一版拆成可执行工单，统筹本地宿主联调交付。",
                        timestamp: "13:58",
                        createdAtMs: now - 22 * min
                    ),
                    BotChatBubble(
                        id: "bc_chief_a1",
                        isFromUser: false,
                        text: "已将「Milo macOS 原生端 V1 交付」拆解为 **3 张独立工单** 并派发至本机引擎：\n\n1. **SwiftUI Codex 三栏布局与 `@Observable` 引擎**（进行中 · `Claude Code`）\n2. **50 萌宠 Canvas 矢量头像与无小字排版门禁**（待你验收 · `Codex`）\n3. **XCTest 回归与 `.app` 打包验证**（排队中 · `Antigravity`）",
                        timestamp: "14:02",
                        speakerBotId: "bot_chief",
                        engineBadge: "Claude 4.6 Opus",
                        processSteps: [
                            BotProcessStep(
                                title: "识别当前宿主机可用 CLI 引擎",
                                command: "milo-host engines --check",
                                durationLabel: "0.3s",
                                outputLog: "Online: claude (2.1), codex (0.162), agy (1.3.5), dsh (0.2.0)"
                            ),
                            BotProcessStep(
                                title: "派生 3 个独立 worker 会话",
                                command: "dispatch_tickets --max-concurrent 3",
                                durationLabel: "0.8s",
                                outputLog: "Ticket #1 running, Ticket #2 waiting acceptance, Ticket #3 queued"
                            )
                        ],
                        createdAtMs: now - 18 * min
                    )
                ],
                id: "bconv_chief_main",
                title: "桌面端 V1 交付统筹",
                kind: .DISPATCHER,
                memberBotIds: ["bot_chief"],
                hostId: "dev_macbook_host",
                projectId: "proj_nexus",
                runState: .RUNNING,
                tickets: [
                    BotTicketItem(id: "tk_1", title: "SwiftUI 三栏交互与零分配渲染", engineName: "Claude Code", status: .RUNNING, summary: "正在构建 SidebarView 与 CodexComposerView"),
                    BotTicketItem(id: "tk_2", title: "全站字号 >= 13pt 与去杂讯审计", engineName: "Codex", status: .WAITING_ACCEPTANCE, summary: "已完成深浅色阶对比度与列表排版精简"),
                    BotTicketItem(id: "tk_3", title: "Milo.app 原生可执行包构建", engineName: "Antigravity", status: .QUEUED, summary: "等待前序工单验收后自动触发")
                ],
                orderSeq: 900,
                soulPrompt: "负责接收你的高层目标，先厘清架构与模块边界，再拆解为可独立验证的子工单派发给各专业助手，并汇总最终验收结论。"
            ),
            BotConversation(
                botId: "bot_arch",
                unreadCount: 1,
                lastTime: "13:55",
                messages: [
                    BotChatBubble(
                        id: "bc1",
                        isFromUser: false,
                        text: "最新一版已把桌面壳切到纯原生 Swift 6 + SwiftUI Observation 架构，滚动零掉帧。",
                        timestamp: "13:50",
                        speakerBotId: "bot_arch",
                        engineBadge: "Claude 4.6 Opus",
                        createdAtMs: now - 30 * min
                    ),
                    BotChatBubble(
                        id: "bc2",
                        isFromUser: true,
                        text: "右侧 Diff 检查器也支持和手机端一样点一下引用到输入框继续追问。",
                        timestamp: "13:52",
                        createdAtMs: now - 28 * min
                    ),
                    BotChatBubble(
                        id: "bc3",
                        isFromUser: false,
                        text: "已接通 `引用追问` 快速通道，另外两条后续优化已放入待执行队列，请确认动效手感偏好：",
                        timestamp: "13:55",
                        speakerBotId: "bot_arch",
                        engineBadge: "Claude 4.6 Opus",
                        processSteps: [
                            BotProcessStep(
                                title: "编译 arm64-apple-macosx 原生模块",
                                command: "swift build -c release",
                                durationLabel: "1.1s",
                                outputLog: "MiloCore built cleanly under Swift 6 strict concurrency."
                            )
                        ],
                        questionCard: BotQuestionCard(
                            id: "q_spring_curve",
                            question: "侧边栏收起与检查器推入动画你更偏好哪种手感？",
                            options: ["干脆微回弹 (damping 0.86)", "零过冲贴合 (damping 0.98)", "柔和长阻尼 (damping 0.92)"]
                        ),
                        createdAtMs: now - 25 * min
                    ),
                    BotChatBubble(
                        id: "bc4",
                        isFromUser: true,
                        text: "顺便把暗黑模式下的代码高亮对比度也复核一遍。",
                        timestamp: "13:58",
                        deliveryStatus: .FAILED,
                        createdAtMs: now - 22 * min
                    )
                ],
                id: "bconv_arch_perf",
                title: "Swift 6 架构与高性能管线",
                kind: .DIRECT,
                memberBotIds: ["bot_arch"],
                hostId: "dev_macbook_host",
                projectId: "proj_nexus",
                runState: .QUESTION_PENDING,
                queuedPrompts: [
                    BotQueuedPrompt(id: "qp_1", text: "检查多选气泡合并转发时的 Markdown 保留逻辑", createdAt: "13:54", isLockedDispatched: true, bubbleId: nil),
                    BotQueuedPrompt(id: "qp_2", text: "补充 Diff Hunk 行号解析与一键复制", createdAt: "13:55", isLockedDispatched: false, bubbleId: nil)
                ],
                orderSeq: 860,
                soulPrompt: "专注核心系统架构设计、Swift 6 / C++20 原生性能调优与渲染管线重构，坚持零多余分配与最小改动原则。"
            ),
            BotConversation(
                botId: "bot_ops",
                unreadCount: 1,
                lastTime: "13:40",
                messages: [
                    BotChatBubble(
                        id: "bops_1",
                        isFromUser: false,
                        text: "巡检 `Home-NAS` 中转隧道时触发了 SSH 硬件密钥二次验证，已自动暂停等待你接管确认。",
                        timestamp: "13:40",
                        speakerBotId: "bot_ops",
                        engineBadge: "Gemini 3.1 Pro",
                        takeoverCard: BotTakeoverCard(
                            id: "tkover_nas_ssh",
                            title: "Home-NAS 中转隧道需要人工验证",
                            hostName: "Home-NAS",
                            detail: "检测到 ssh-agent 二次确认或网页 OAuth 过期，点击接管完成认证后交还 Bot 继续巡检。",
                            isResolved: false
                        ),
                        createdAtMs: now - 40 * min
                    )
                ],
                id: "bconv_ops_nas",
                title: "Home-NAS 容器与中转线路",
                kind: .DIRECT,
                memberBotIds: ["bot_ops"],
                hostId: "dev_home_nas",
                runState: .TAKEOVER_REQUIRED,
                orderSeq: 820,
                soulPrompt: "巡检容器状态、内网穿透与服务器健康指标，发现异常或认证过期时第一时间暂停并提醒你接管。"
            ),
            BotConversation(
                botId: "bot_pm",
                unreadCount: 0,
                lastTime: "12:15",
                messages: [
                    BotChatBubble(
                        id: "bpm_1",
                        isFromUser: false,
                        text: "已把手机端全部功能映射为电脑端三栏工作台清单，随时发新需求给我继续细化。",
                        timestamp: "12:15",
                        speakerBotId: "bot_pm",
                        engineBadge: "GPT-5.4 Pro",
                        createdAtMs: now - 2 * hour
                    )
                ],
                id: "bconv_pm_spec",
                title: "需求拆解与验收清单",
                kind: .DIRECT,
                memberBotIds: ["bot_pm"],
                hostId: "dev_macbook_host",
                projectId: "proj_nexus",
                orderSeq: 700,
                soulPrompt: "帮你把模糊想法梳理成清晰的用户流程、交互细节与边界验收清单，优先保障桌面端与手机端体验一致性。"
            ),
            BotConversation(
                botId: "bot_daily",
                unreadCount: 0,
                lastTime: "12:30",
                messages: [
                    BotChatBubble(
                        id: "bc6",
                        isFromUser: false,
                        text: "今日提交摘要已生成：完成 Swift 6 原生模型、Codex 三栏架构与 50 萌宠矢量头像库。",
                        timestamp: "12:30",
                        speakerBotId: "bot_daily",
                        engineBadge: "Gemini 3.1 Pro",
                        createdAtMs: now - 90 * min
                    )
                ],
                id: "bconv_daily_watch",
                title: "每日开发提交简报",
                kind: .DIRECT,
                memberBotIds: ["bot_daily"],
                hostId: "dev_macbook_host",
                runState: .SCHEDULED_WATCH,
                orderSeq: 640,
                soulPrompt: "按时汇总工程提交记录与任务进展，按「已完成 / 待确认 / 下一步」输出精炼简报，不写空话套话。"
            ),
            BotConversation(
                botId: "bot_ui",
                unreadCount: 0,
                lastTime: "11:20",
                messages: [
                    BotChatBubble(
                        id: "bui_1",
                        isFromUser: false,
                        text: "面板里的「绘画」等专业功能支持固定到左侧工作区导航栏（最多 8 项）。",
                        timestamp: "11:18",
                        speakerBotId: "bot_ui",
                        engineBadge: "GPT-5.4 Pro",
                        createdAtMs: now - 3 * hour
                    ),
                    BotChatBubble(
                        id: "bui_2",
                        isFromUser: false,
                        text: "附上今天的提示词工坊小程序卡片，点开结果会直接回传到当前对话。",
                        timestamp: "11:20",
                        miniProgramTag: "提示词工坊",
                        speakerBotId: "bot_ui",
                        engineBadge: "GPT-5.4 Pro",
                        createdAtMs: now - 3 * hour + 2 * min
                    )
                ],
                id: "bconv_ui_design",
                title: "Codex 桌面视觉细节规范",
                kind: .DIRECT,
                memberBotIds: ["bot_ui"],
                hostId: "dev_macbook_host",
                orderSeq: 580,
                soulPrompt: "把控 Quiet Luxury 与 Codex 桌面审美、字号层级、留白呼吸感与流畅动效，消除一切繁杂小字噪音。"
            )
        ]

        let quota = QuotaSnapshot(
            planName: "PRO ULTRA",
            remainingPercent: 84,
            fastRequestsRemaining: 420,
            fastRequestsTotal: 500,
            tokenBalanceLabel: "1.84M",
            drawingCredits: 92,
            resetCountdown: "12 天后重置"
        )

        let connectedDevices: [ConnectedDevice] = [
            ConnectedDevice(id: "dev_macbook_host", name: "My-Mac", platform: "macOS", statusLabel: "6ms", isCurrent: true, osKind: .MACOS),
            ConnectedDevice(id: "dev_ubuntu_dev", name: "Dev-Server", platform: "Linux", statusLabel: "18ms", isCurrent: false, osKind: .LINUX),
            ConnectedDevice(id: "dev_home_nas", name: "Home-NAS", platform: "Linux", statusLabel: "34ms", isCurrent: false, osKind: .LINUX)
        ]

        let providerSubscriptions: [ProviderSubscriptionState] = [
            ProviderSubscriptionState(provider: "Claude", cliLabel: "Claude Code CLI", planLabel: "Max", windowRemainingPercent: 86, windowResetLabel: "3 小时 15 分后重置", isEnabled: true),
            ProviderSubscriptionState(provider: "ChatGPT", cliLabel: "Codex CLI", planLabel: "Pro", windowRemainingPercent: 92, windowResetLabel: "2 小时 40 分后重置", isEnabled: true),
            ProviderSubscriptionState(provider: "Antigravity", cliLabel: "Antigravity CLI", planLabel: "Ultra", windowRemainingPercent: 78, windowResetLabel: "明天 09:00 重置", isEnabled: true),
            ProviderSubscriptionState(provider: "DeepSeek", cliLabel: "宿主环境变量", planLabel: "API", windowRemainingPercent: 95, windowResetLabel: "按需计量 · 实时同步", isEnabled: true)
        ]

        let pinnableTiles: [PinnableTile] = defaultFeatureTiles + [
            PinnableTile(id: "tile_proj_nexus", title: "new-app-ai", subtitle: "项目快捷入口 · main", badge: "项目", icon: .FOLDER, accentColor: "#1F6F58", kind: .PROJECT, targetId: "proj_nexus"),
            PinnableTile(id: "tile_proj_t3", title: "milo-mobile-demo", subtitle: "项目快捷入口 · feat/dock", badge: "项目", icon: .FOLDER, accentColor: "#4338CA", kind: .PROJECT, targetId: "proj_t3"),
            PinnableTile(id: "tile_proj_bot", title: "bot-runtime", subtitle: "项目快捷入口 · release", badge: "项目", icon: .FOLDER, accentColor: "#2B6CB0", kind: .PROJECT, targetId: "proj_bot")
        ]

        let miniPrograms: [MiniProgramItem] = [
            MiniProgramItem(id: "mp_prompt", name: "提示词工坊", category: "创作", summary: "常用指令模板", icon: .SPARKLE, accentColor: "#4338CA"),
            MiniProgramItem(id: "mp_token", name: "Token估算", category: "效率", summary: "实时字符与成本估算", icon: .ZAP, accentColor: "#1F6F58"),
            MiniProgramItem(id: "mp_translate", name: "翻译润色", category: "语言", summary: "多语互译与语气改写", icon: .EDIT, accentColor: "#2B6CB0"),
            MiniProgramItem(id: "mp_json", name: "JSON 整理", category: "工具", summary: "结构化预览与校验", icon: .PANEL, accentColor: "#0F766E"),
            MiniProgramItem(id: "mp_regex", name: "正则助手", category: "研发", summary: "自然语言生成正则", icon: .SEARCH, accentColor: "#334155"),
            MiniProgramItem(id: "mp_api", name: "接口速测", category: "研发", summary: "单次请求与响应预览", icon: .PLUGIN, accentColor: "#BE185D"),
            MiniProgramItem(id: "mp_sketch", name: "灵感白板", category: "灵感", summary: "草图与速记卡片", icon: .DRAWING, accentColor: "#6D28D9"),
            MiniProgramItem(id: "mp_todo", name: "待办卡片", category: "协作", summary: "生成可勾选的待办清单", icon: .CHECK, accentColor: "#B45309")
        ]

        let plugins: [PluginExtension] = [
            PluginExtension(id: "pl_mcp_gh", name: "GitHub 连接器", description: "读取仓库 Issues、PR 与文件目录", category: "代码", isEnabled: true, accentColor: "#1F6F58"),
            PluginExtension(id: "pl_figma", name: "Figma 解析", description: "同步设计稿样式与间距规范", category: "设计", isEnabled: true, accentColor: "#BE185D"),
            PluginExtension(id: "pl_notion", name: "Notion 同步", description: "双向关联团队文档与会议纪要", category: "文档", isEnabled: false, accentColor: "#4338CA"),
            PluginExtension(id: "pl_rag", name: "本地知识库", description: "快速检索个人笔记与项目文档", category: "记忆", isEnabled: true, accentColor: "#0F766E"),
            PluginExtension(id: "pl_browser", name: "网页浏览", description: "实时抓取并归纳公开网页内容", category: "检索", isEnabled: false, accentColor: "#2B6CB0"),
            PluginExtension(id: "pl_code_exec", name: "代码执行", description: "允许 AI 在沙盒中运行代码片段", category: "能力", isEnabled: true, accentColor: "#334155"),
            PluginExtension(id: "pl_memory", name: "长期记忆", description: "跨会话记住偏好与项目约定", category: "记忆", isEnabled: false, accentColor: "#6D28D9"),
            PluginExtension(id: "pl_mcp", name: "MCP 服务器", description: "接入自定义 MCP 工具与数据源", category: "连接", isEnabled: false, accentColor: "#0F766E"),
            PluginExtension(id: "pl_bot_schedule", name: "允许定时触发", description: "允许 Bot 按定时任务自动运行并推送", category: "自动化", isEnabled: true, accentColor: "#B45309")
        ]

        let scheduledTasks: [ScheduledTaskItem] = [
            ScheduledTaskItem(
                id: "task_briefing",
                sessionId: "sess_free_1",
                title: "早间科技与 AI 简报",
                prompt: "汇总过去 24 小时最值得关注的模型发布、原生端交互研究与开源工程更新。",
                cadence: .DAILY,
                timeLabel: "08:30",
                modelName: "GPT-5.4 Pro",
                isEnabled: true,
                nextRunLabel: "明天 08:30",
                lastRunLabel: "今天 08:30 · 已推送"
            ),
            ScheduledTaskItem(
                id: "task_repo_audit",
                sessionId: "sess_1",
                title: "工作区代码待办巡检",
                prompt: "检查 new-app-ai 仓库近两日提交记录与待清理 TODO，生成优先级清单。",
                cadence: .WEEKDAYS,
                timeLabel: "09:30",
                modelName: "Claude 4.6 Opus",
                isEnabled: true,
                nextRunLabel: "下个工作日 09:30",
                lastRunLabel: "今天 09:30 · 已完成"
            ),
            ScheduledTaskItem(
                id: "task_weekly_review",
                sessionId: "sess_3",
                title: "每周复盘与下周计划",
                prompt: "梳理本周核心决策、性能指标变化及下周重点交互打磨里程碑。",
                cadence: .WEEKLY,
                timeLabel: "18:00",
                modelName: "Gemini 3.1 Pro",
                isEnabled: false,
                nextRunLabel: "已暂停",
                lastRunLabel: "上周一 18:00 · 已完成"
            )
        ]

        return AppState(
            activeDockId: coreChatId,
            chatSubPage: .CHAT,
            activeSessionId: "sess_1",
            lastStandaloneSessionId: "sess_home",
            themeMode: .LIGHT,
            dockItems: dockItems,
            projects: projects,
            sessions: sessions,
            bots: bots,
            botConversations: botConversations,
            quota: quota,
            connectedDevices: connectedDevices,
            providerSubscriptions: providerSubscriptions,
            pinnableTiles: pinnableTiles,
            miniPrograms: miniPrograms,
            plugins: plugins,
            scheduledTasks: scheduledTasks
        )
    }

    /// Clean zero-demo-pollution initial state for real user installations.
    public static func createProductionInitialState() -> AppState {
        let hostName = Host.current().localizedName?.trimmingCharacters(in: .whitespacesAndNewlines)
        let localHostLabel = (hostName?.isEmpty == false) ? hostName! : "本机 Mac"

        let dockItems: [DockBarItem] = [
            DockBarItem(id: coreChatId, title: "会话", icon: .CHAT, kind: .CORE_CHAT, accentColor: "#0F0F12", targetId: ""),
            DockBarItem(id: coreBotId, title: "Bot", icon: .BOT, kind: .CORE_BOT, accentColor: "#181920", targetId: "", badgeCount: 0),
            DockBarItem(id: corePanelId, title: "面板", icon: .PANEL, kind: .CORE_PANEL, accentColor: "#4F46E5", targetId: "")
        ]

        let initialSession = ChatSession(
            id: "sess_home",
            title: "新对话",
            projectId: nil,
            groupLabel: "今天",
            modelName: "Claude 4.6 Sonnet",
            updatedAt: "刚刚",
            messages: [],
            providerName: "Claude",
            reasoningEffort: .HIGH,
            permission: .AUTO_EDIT,
            fastMode: false,
            planMode: false,
            multiAgentMode: false
        )

        let bots: [BotContact] = [
            BotContact(
                id: "bot_chief",
                name: "幕僚长",
                roleTag: "目标拆解与派工",
                category: "星标助手",
                model: "Claude 4.6 Sonnet",
                avatarColor: "#171922",
                avatarGlyph: "幕",
                isStarred: true,
                statusText: "\(localHostLabel) · 就绪",
                handle: "@chief",
                hostId: "local_host",
                providerName: "Claude",
                fallbackModel: "GPT-5.4",
                effort: .HIGH,
                permission: .AUTO_EDIT,
                roleKind: .DISPATCHER,
                workspacePath: "~/Workspace",
                runState: .IDLE,
                skills: ["目标拆解", "并行工单", "跨 Bot 调度"],
                memories: ["输出保持高信噪比，优先给出可执行验证结果"],
                authorizedPeerIds: ["bot_arch", "bot_git", "bot_fullstack"],
                avatarStyle: .WISE_OWL,
                soulPrompt: "负责接收高层目标，厘清模块边界并拆解成可并行执行的子工单，协调专职助手后输出可验证结论。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "目标拆解与派工", workspacePath: "~/Workspace", notes: ["输出保持高信噪比，优先给出可执行验证结果"])
            ),
            BotContact(
                id: "bot_arch",
                name: "架构师",
                roleTag: "系统架构与代码审查",
                category: "研发专家",
                model: "Claude 4.6 Opus",
                avatarColor: "#4338CA",
                avatarGlyph: "架",
                isStarred: true,
                statusText: "\(localHostLabel) · 就绪",
                handle: "@arch",
                hostId: "local_host",
                providerName: "Claude",
                fallbackModel: "GPT-5.4 Pro",
                effort: .HIGH,
                permission: .AUTO_EDIT,
                roleKind: .SPECIALIST,
                workspacePath: "~/Workspace",
                runState: .IDLE,
                skills: ["架构设计", "重构审查", "Worktree 隔离"],
                memories: ["先明确约束边界与契约再修改代码"],
                avatarStyle: .KITSUNE_FOX,
                soulPrompt: "负责系统边界划分、性能剖析与代码审查，只输出可落地的工程建议。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "系统架构与代码审查", workspacePath: "~/Workspace", notes: ["先明确约束边界与契约再修改代码"])
            ),
            BotContact(
                id: "bot_git",
                name: "发布官",
                roleTag: "Git 工作流与构建校验",
                category: "研发专家",
                model: "GPT-5.4",
                avatarColor: "#1F6F58",
                avatarGlyph: "发",
                isStarred: false,
                statusText: "\(localHostLabel) · 就绪",
                handle: "@git",
                hostId: "local_host",
                providerName: "ChatGPT",
                fallbackModel: "Claude 4.6 Sonnet",
                effort: .MEDIUM,
                permission: .AUTO_EDIT,
                roleKind: .SPECIALIST,
                workspacePath: "~/Workspace",
                runState: .IDLE,
                skills: ["Git 分支", "Worktree", "CI 检查"],
                memories: ["变更前检查工作区状态，提交前跑通测试"],
                avatarStyle: .SHIBA_INU,
                soulPrompt: "负责仓库状态检查、Worktree 管理、PR 审查与自动化构建校验。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "Git 工作流与构建校验", workspacePath: "~/Workspace", notes: ["变更前检查工作区状态，提交前跑通测试"])
            ),
            BotContact(
                id: "bot_fullstack",
                name: "全栈工程师",
                roleTag: "端到端开发与测试",
                category: "研发专家",
                model: "Gemini 3.1 Pro",
                avatarColor: "#2B6CB0",
                avatarGlyph: "全",
                isStarred: false,
                statusText: "\(localHostLabel) · 就绪",
                handle: "@dev",
                hostId: "local_host",
                providerName: "Antigravity",
                fallbackModel: "DeepSeek V3.2",
                effort: .HIGH,
                permission: .AUTO_EDIT,
                roleKind: .SPECIALIST,
                workspacePath: "~/Workspace",
                runState: .IDLE,
                skills: ["全栈实现", "单元测试", "接口联调"],
                memories: ["优先复用现有模块与约定，改动后立即验证"],
                avatarStyle: .CAPYBARA_ZEN,
                soulPrompt: "负责功能模块实现、接口联调与自动化测试补全。",
                memoryMarkdown: buildSeedMemoryMarkdown(roleTag: "端到端开发与测试", workspacePath: "~/Workspace", notes: ["优先复用现有模块与约定，改动后立即验证"])
            )
        ]

        let botConversations: [BotConversation] = [
            BotConversation(botId: "bot_chief", unreadCount: 0, lastTime: "就绪", messages: [], id: "bconv_chief", title: "幕僚长", kind: .DIRECT, memberBotIds: ["bot_chief"], hostId: "local_host", orderSeq: 100),
            BotConversation(botId: "bot_arch", unreadCount: 0, lastTime: "就绪", messages: [], id: "bconv_arch", title: "架构师", kind: .DIRECT, memberBotIds: ["bot_arch"], hostId: "local_host", orderSeq: 90),
            BotConversation(botId: "bot_git", unreadCount: 0, lastTime: "就绪", messages: [], id: "bconv_git", title: "发布官", kind: .DIRECT, memberBotIds: ["bot_git"], hostId: "local_host", orderSeq: 80),
            BotConversation(botId: "bot_fullstack", unreadCount: 0, lastTime: "就绪", messages: [], id: "bconv_fullstack", title: "全栈工程师", kind: .DIRECT, memberBotIds: ["bot_fullstack"], hostId: "local_host", orderSeq: 70)
        ]

        let quota = QuotaSnapshot(
            planName: "正在同步订阅…",
            remainingPercent: 0,
            fastRequestsRemaining: 0,
            fastRequestsTotal: 5,
            tokenBalanceLabel: "0",
            drawingCredits: 0,
            resetCountdown: "正在读取本机 CLI 实时额度",
            tokensUsed: 0
        )

        let connectedDevices: [ConnectedDevice] = [
            ConnectedDevice(id: "local_host", name: localHostLabel, platform: "macOS", statusLabel: "连接中", isCurrent: true, osKind: .MACOS)
        ]

        let providerSubscriptions: [ProviderSubscriptionState] = [
            ProviderSubscriptionState(provider: "Claude", cliLabel: "Claude Code CLI", planLabel: "检测中", windowRemainingPercent: 0, windowResetLabel: "等待探测", isEnabled: true, authenticated: false),
            ProviderSubscriptionState(provider: "ChatGPT", cliLabel: "Codex CLI", planLabel: "检测中", windowRemainingPercent: 0, windowResetLabel: "等待探测", isEnabled: true, authenticated: false),
            ProviderSubscriptionState(provider: "Antigravity", cliLabel: "Gemini / AGY CLI", planLabel: "检测中", windowRemainingPercent: 0, windowResetLabel: "等待探测", isEnabled: true, authenticated: false),
            ProviderSubscriptionState(provider: "DeepSeek", cliLabel: "DeepSeek / OpenCode", planLabel: "按需", windowRemainingPercent: 0, windowResetLabel: "配置 Key 可用", isEnabled: true, authenticated: false),
            ProviderSubscriptionState(provider: "Ollama", cliLabel: "Ollama 本地模型", planLabel: "本地", windowRemainingPercent: 0, windowResetLabel: "127.0.0.1:11434", isEnabled: true, authenticated: false)
        ]

        let pinnableTiles: [PinnableTile] = defaultFeatureTiles

        let demoTemplate = createInitialState()
        return AppState(
            activeDockId: coreChatId,
            chatSubPage: .CHAT,
            activeSessionId: initialSession.id,
            lastStandaloneSessionId: initialSession.id,
            themeMode: .SYSTEM,
            localCacheBytes: 0,
            defaultProviderName: "Claude",
            defaultModelName: "Claude 4.6 Sonnet",
            dockItems: dockItems,
            projects: [],
            sessions: [initialSession],
            bots: bots,
            botConversations: botConversations,
            quota: quota,
            connectedDevices: connectedDevices,
            providerSubscriptions: providerSubscriptions,
            pinnableTiles: pinnableTiles,
            miniPrograms: demoTemplate.miniPrograms,
            plugins: demoTemplate.plugins,
            scheduledTasks: []
        )
    }
}
