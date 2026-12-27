import Foundation
import os
import SwiftUI

public enum ResolvedLanguage: String, Codable, Sendable, Equatable {
    case zhCN = "ZH_CN"
    case en = "EN"

    public var isEnglish: Bool { self == .en }

    public var speechLocaleIdentifier: String {
        self == .en ? "en-US" : "zh-CN"
    }

    public var displayName: String {
        switch self {
        case .zhCN: return "简体中文"
        case .en: return "English"
        }
    }
}

public enum AppLanguage: String, Codable, Sendable, CaseIterable {
    case SYSTEM
    case ZH_CN
    case EN

    public static func detectSystemLanguage(preferredLanguages: [String] = Locale.preferredLanguages) -> ResolvedLanguage {
        for raw in preferredLanguages {
            let lower = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if lower.hasPrefix("zh") {
                return .zhCN
            }
            if lower.hasPrefix("en") {
                return .en
            }
        }
        return preferredLanguages.isEmpty ? .zhCN : .en
    }

    public func resolve(system: ResolvedLanguage) -> ResolvedLanguage {
        switch self {
        case .ZH_CN: return .zhCN
        case .EN: return .en
        case .SYSTEM: return system
        }
    }

    public var optionLabel: String {
        switch self {
        case .SYSTEM: return MiloL10n.t("跟随系统", "Follow System")
        case .ZH_CN: return "简体中文"
        case .EN: return "English"
        }
    }
}

private struct MiloLanguageKey: EnvironmentKey {
    static let defaultValue: ResolvedLanguage = .zhCN
}

public extension EnvironmentValues {
    var miloLanguage: ResolvedLanguage {
        get { self[MiloLanguageKey.self] }
        set { self[MiloLanguageKey.self] = newValue }
    }
}

public enum MiloL10n {
    private static let stateLock = OSAllocatedUnfairLock<ResolvedLanguage>(initialState: .zhCN)

    public static var current: ResolvedLanguage {
        stateLock.withLock { $0 }
    }

    public static var isEnglish: Bool {
        current == .en
    }

    public static func setCurrent(_ lang: ResolvedLanguage) {
        stateLock.withLock { $0 = lang }
    }

    @inline(__always)
    public static func t(_ zh: String, _ en: String) -> String {
        isEnglish ? en : zh
    }

    /// Localizes dynamic, persisted, or daemon-provided Chinese UI labels when English is active.
    /// Leaves user-authored text untouched while keeping status badges, countdowns, dock titles,
    /// provider metadata, process step labels, and seed items seamlessly localized.
    public static func localize(_ raw: String) -> String {
        guard isEnglish, !raw.isEmpty else { return raw }
        // Zero-alloc ASCII fast-path: every translated key/pattern contains non-ASCII UTF-8 bytes
        // (CJK characters or middle dot `·`), so pure-ASCII strings never require map/regex lookup.
        var hasNonASCII = false
        for byte in raw.utf8 where byte >= 0x80 {
            hasNonASCII = true
            break
        }
        guard hasNonASCII else { return raw }
        if let exact = exactMap[raw] {
            return exact
        }
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed != raw, let exact = exactMap[trimmed] {
            return exact
        }
        return localizePatterns(raw)
    }

    private static let exactMap: [String: String] = [
        // Core Dock & Navigation
        "会话": "Chat",
        "对话": "Chat",
        "面板": "Panel",
        "Bot": "Bot",
        "全部": "All",
        "项目": "Projects",
        "定时任务": "Scheduled",
        "日程": "Schedule",
        "小程序": "Mini Apps",
        "插件": "Plugins",
        "插件市场": "Plugin Market",
        "额度": "Quota",
        "宿主机": "Hosts",
        "总览": "Overview",
        "工作区": "Workspaces",
        "AI 绘图": "AI Drawing",
        "绘图": "Drawing",
        "实时语音": "Live Voice",
        "语音": "Voice",
        "代码沙盒": "Code Sandbox",
        "沙盒": "Sandbox",
        "翻译润色": "Translate & Polish",
        "翻译": "Translate",
        "网页速览": "Web Reader",
        "幕僚长": "Chief of Staff",
        "新对话": "New Chat",
        "新建对话": "New Chat",
        "新对话线程": "New Thread",
        "独立对话": "Standalone",
        "独立会话": "Standalone",
        "最近会话": "Recent",
        "全部对话": "All Chats",
        "归档": "Archived",
        "已归档": "Archived",
        "收藏": "Starred",
        "置顶": "Pinned",
        "绘画": "Drawing",
        "深度研究": "Deep Research",
        "入口": "Hub",
        "功能": "Tool",
        "管理项目与代码仓库": "Manage projects & repositories",
        "多引擎总控与任务派发": "Multi-engine orchestration & dispatch",
        "定时执行与自动提醒": "Scheduled runs & reminders",
        "轻工具集合 · 即用即走": "Lightweight instant utilities",
        "AI 绘图与画板导出": "AI image studio & canvas export",
        "长按拖入底栏 · 即时创作": "Long-press to pin · Instant studio",
        "可拖入": "Draggable",
        "低延迟双工对话": "Low-latency duplex voice",
        "片段运行与预览": "Run & preview code snippets",
        "多源检索报告": "Multi-source research briefs",

        // Time, Host Transport & Status
        "刚刚": "Just now",
        "今天": "Today",
        "昨天": "Yesterday",
        "前天": "2 days ago",
        "本周": "This Week",
        "最近 7 天": "Last 7 Days",
        "最近 30 天": "Last 30 Days",
        "更早": "Earlier",
        "原对话已删除": "Original chat deleted",
        "已配对": "Paired",
        "移动端直连": "Mobile Direct",
        "移动端 API Key 已配置": "Mobile API Key Configured",
        "未检测 / 点击配置": "Not detected · Click to configure",
        "父代理": "Parent Agent",
        "由会话分叉创建": "Created from forked session",
        "USB 直连": "USB Direct",
        "SSH 隧道": "SSH Tunnel",
        "局域网直连": "LAN Direct",
        "Tailscale 组网": "Tailscale",
        "Cloudflare 隧道": "Cloudflare Tunnel",
        "NAT 加密中继": "Encrypted Relay",
        "秒切就绪": "Instant Switch",
        "已缓存": "Cached",
        "当前连接": "Connected",
        "局域网": "LAN",
        "隧道": "Tunnel",
        "中继": "Relay",
        "进行中": "Running",
        "执行中": "Running",
        "运行中": "Running",
        "思考中": "Thinking",
        "思考中…": "Thinking…",
        "正在推理": "Reasoning",
        "排队中": "Queued",
        "待审批": "Pending Approval",
        "待确认": "Needs Confirmation",
        "待接管": "Takeover Needed",
        "已完成": "Completed",
        "已中断": "Interrupted",
        "已停止": "Stopped",
        "已失败": "Failed",
        "失败": "Failed",
        "已取消": "Cancelled",
        "已拒绝": "Rejected",
        "已批准": "Approved",
        "已允许": "Allowed",
        "已连接": "Connected",
        "未连接": "Disconnected",
        "连接中": "Connecting",
        "连接中…": "Connecting…",
        "正在连接…": "Connecting…",
        "已启用": "Enabled",
        "已停用": "Disabled",
        "未启用": "Disabled",
        "已安装": "Installed",
        "未安装": "Not Installed",
        "未配置": "Not Configured",
        "已登录": "Signed In",
        "CLI 已登录": "CLI Signed In",
        "未登录": "Not Signed In",
        "按需": "On-Demand",
        "可用": "Available",
        "在线": "Online",
        "离线": "Offline",
        "空闲": "Idle",
        "值守中": "Watching",
        "就绪": "Ready",
        "未就绪": "Not Ready",
        "待命就绪": "Ready",
        "已读": "Seen",
        "上传失败": "Upload failed",
        "单次已完成": "One-time run completed",
        "重启中断": "Interrupted by Restart",

        // Quota & Provider Labels
        "待刷新": "Pending Refresh",
        "即将重置": "Resetting soon",
        "实时窗口计量": "Live Window Meter",
        "实时累计计量": "Live Usage Meter",
        "正在同步订阅额度": "Syncing subscription quota",
        "正在同步订阅…": "Syncing subscriptions…",
        "正在读取本机 CLI 实时额度": "Reading live local CLI quota",
        "本机 CLI / BYOM 直连": "Local CLI / BYOM Direct",
        "本机守护进程": "Local Daemon",
        "已连接 · 本机守护进程": "Connected · Local Daemon",
        "已配置 API Key": "API Key Configured",
        "5 小时余量": "5h Remaining",
        "5小时余量": "5h Remaining",
        "5 小时": "5h",
        "5小时": "5h",
        "周余量": "Weekly Remaining",
        "Gemini 5 小时": "Gemini 5h",
        "Gemini 周余量": "Gemini Weekly",
        "Gemini 周": "Gemini Weekly",
        "Claude/GPT 周余量": "Claude/GPT Weekly",
        "Claude/GPT 周": "Claude/GPT Weekly",
        "Opus 周余量": "Opus Weekly",
        "Opus 周": "Opus Weekly",
        "Sonnet 周余量": "Sonnet Weekly",
        "Sonnet 周": "Sonnet Weekly",
        "免费": "Free",
        "5 小时窗口": "5h Window",
        "5小时窗口": "5h Window",
        "7 天窗口": "Weekly Window",
        "7天窗口": "Weekly Window",
        "每周窗口": "Weekly Window",
        "周窗口": "Weekly Window",
        "周": "Weekly",
        "3P 周": "3P Weekly",
        "API Key 按需": "API Key On-Demand",
        "OpenCode 免费": "OpenCode Free",
        "OpenCode 免费模型 · 按需可用": "OpenCode free models · On-demand",
        "本地 Claude CLI 已就绪": "Local Claude CLI ready",
        "本地 Gemini CLI 已就绪": "Local Gemini CLI ready",
        "Anthropic 按需计量 · 无固定窗口上限": "Anthropic pay-as-you-go · No fixed window cap",
        "OpenAI 按需计量 · 无固定窗口上限": "OpenAI pay-as-you-go · No fixed window cap",
        "Gemini 按需计量 · 无固定窗口上限": "Gemini pay-as-you-go · No fixed window cap",
        "按需计量 · 无固定窗口上限": "Pay-as-you-go · No fixed window cap",
        "按需计量 · 实时同步": "Pay-as-you-go · Live sync",
        "按需计量": "Pay-as-you-go",
        "本地无限制": "Local unlimited",
        "本地 Ollama": "Local Ollama",
        "Ollama 本地模型": "Ollama Local Models",
        "BYOM 自定义": "Custom BYOM",
        "免费直连": "Free Direct",
        "API 余额可用": "API balance available",
        "本机订阅通道": "Local Subscription",
        "按需通道": "On-Demand",
        "无固定时间窗上限": "No fixed window cap",
        "各模型周余量": "Weekly model quota",
        "多订阅综合均值": "Combined plan average",
        "未登录订阅": "Not Signed In",
        "请先登录 CLI 或配置 API Key": "Sign in via CLI or add an API key",
        "检测中": "Checking",
        "等待探测": "Waiting to probe",
        "配置 Key 可用": "Configure API key",
        "本地": "Local",
        "宿主环境变量": "Host Env Variable",
        "旗舰推理": "Flagship Reasoning",
        "旗舰深度": "Flagship Deep",
        "主力高速": "Fast Mainline",
        "全能均衡": "Balanced",
        "深度思考": "Deep Thinking",
        "默认主力": "Default Mainline",
        "支持极速": "Fast Mode Ready",
        "轻量高速": "Light & Fast",
        "高性价比": "Cost-Efficient",
        "Claude 极速输出通道": "Claude Fast Output Lane",
        "ChatGPT 优先算力通道": "ChatGPT Priority Compute Lane",

        // Default Plugins (Daemon canonical & client seeds)
        "GitHub 连接器": "GitHub Connector",
        "Figma 解析": "Figma Parser",
        "Notion 同步": "Notion Sync",
        "本地知识库": "Local Knowledge Base",
        "网页浏览": "Web Browser",
        "代码执行": "Code Execution",
        "长期记忆": "Long-Term Memory",
        "MCP 服务器": "MCP Server",
        "允许定时触发": "Scheduled Triggers",
        "关联仓库 PR、Issues 与 CI 状态": "Link repo PRs, issues, and CI status",
        "提取设计稿组件与颜色令牌": "Extract design components and color tokens",
        "同步文档与技术规范到工作区": "Sync docs and tech specs to workspace",
        "检索工作区代码、README 与 MEMORY.md": "Search workspace code, README, and MEMORY.md",
        "实时抓取文档、发布说明与网页正文": "Fetch live docs, release notes, and web pages",
        "在宿主机沙盒安全运行测试与验证脚本": "Run tests and scripts safely in host sandbox",
        "自动维护并同步 MEMORY.md 长期记忆": "Maintain and sync long-term MEMORY.md",
        "挂载本地或远程 Model Context Protocol 工具": "Mount local or remote MCP tools",
        "启用 Bot 定时主动汇报与巡检执行": "Enable scheduled Bot check-ins and reports",
        "读取仓库 Issues、PR 与文件目录": "Read repo issues, PRs, and files",
        "同步设计稿样式与间距规范": "Sync design styles & spacing specs",
        "双向关联团队文档与会议纪要": "Two-way sync for docs & meeting notes",
        "快速检索个人笔记与项目文档": "Search personal notes & project docs",
        "实时抓取并归纳公开网页内容": "Fetch & summarize public web pages",
        "允许 AI 在沙盒中运行代码片段": "Let AI run code snippets in sandbox",
        "跨会话记住偏好与项目约定": "Remember preferences & project conventions",
        "接入自定义 MCP 工具与数据源": "Connect custom MCP tools & data sources",
        "允许 Bot 按定时任务自动运行并推送": "Let Bots run & notify on schedules",
        "文档": "Docs",
        "知识": "Knowledge",
        "工具": "Tools",
        "记忆": "Memory",
        "扩展": "Extensions",
        "代码": "Code",
        "能力": "Capability",
        "连接": "Connect",
        "检索": "Search",

        // Reasoning Efforts
        "无思考": "No Thinking",
        "极简": "Minimal",
        "低": "Low",
        "中": "Medium",
        "高": "High",
        "超高": "Extra High",
        "最高": "Max",
        "极限": "Ultra",
        "思考 · 无": "Thinking · Off",
        "思考 · 极简": "Thinking · Minimal",
        "思考 · 低": "Thinking · Low",
        "思考 · 中": "Thinking · Medium",
        "思考 · 高": "Thinking · High",
        "思考 · 超高": "Thinking · Extra High",
        "思考 · 最高": "Thinking · Max",
        "思考 · 极限": "Thinking · Ultra",

        // Permissions & Modes
        "只读": "Read-Only",
        "只读查看": "Read-only access",
        "只读模式": "Read-Only",
        "需审批": "Ask Approval",
        "执行前询问": "Ask before edits or commands",
        "自动编辑": "Auto Edit",
        "自动改写": "Auto Edit",
        "仅读改文件，不执行命令": "Edit files automatically; no shell commands",
        "完全访问": "Full Access",
        "完全放权": "Full Access",
        "自动执行命令": "Full file & shell access",
        "计划模式": "Plan Mode",
        "多 Agent 协同": "Multi-Agent",
        "并行子代理": "Parallel Subagent",
        "子代理": "Subagent",
        "独立 Worktree": "Isolated Worktree",
        "只读调研": "Read-Only Research",
        "图像生成": "Image Generation",
        "交叉审查": "Cross Review",

        // Approval & Process Steps
        "写入文件": "Write File",
        "修改文件": "Modify File",
        "执行命令": "Run Command",
        "读取文件": "Read File",
        "搜索代码": "Search Code",
        "查看目录": "List Directory",
        "用户拒绝了此操作（或审批超时）": "Operation rejected by user (or approval timed out)",
        "请登录网页后交还 Bot": "Sign in on the webpage and hand back to Bot",
        "已在竖屏浏览器打开目标页面，请在聊天卡片内完成登录或验证后点击「登好了，交给 Bot 继续」。":
            "Target page opened in the mobile browser. Complete sign-in or verification in the card, then click \"Done, hand back to Bot\".",

        // Bot Presence & Categories
        "正在输入…": "Typing…",
        "正在思考…": "Thinking…",
        "正在整理思路…": "Organizing thoughts…",
        "正在梳理思路…": "Organizing thoughts…",
        "正在推进任务…": "Working on task…",
        "正在协作执行…": "Collaborating…",
        "正在与队友协同处理…": "Collaborating with teammates…",
        "正在查阅代码…": "Reading code…",
        "正在翻看工作区文件…": "Reading workspace files…",
        "正在检索相关代码…": "Searching code…",
        "正在修改代码…": "Editing code…",
        "正在检查代码变更…": "Checking git diff…",
        "正在运行命令…": "Running command…",
        "正在执行命令…": "Running command…",
        "正在执行…": "Executing…",
        "正在运行测试验证…": "Running tests…",
        "正在构建验证…": "Building…",
        "正在更新长期记忆…": "Updating long-term memory…",
        "正在检索技能…": "Checking skills…",
        "正在调用技能库…": "Using skills…",
        "正在浏览网页…": "Browsing webpage…",
        "正在操作浏览器…": "Operating browser…",
        "正在查资料…": "Researching…",
        "正在配置定时例程…": "Configuring schedule…",
        "正在恢复工作区快照…": "Restoring snapshot…",
        "正在生成配图…": "Generating image…",
        "正在调用扩展工具…": "Running extension tool…",
        "正在读取本机信息…": "Reading local info…",
        "正在汇集全员团队情报…": "Gathering team updates…",
        "正在调整主动脉搏…": "Adjusting proactive pulse…",
        "已就绪 · 等待下次检查": "Ready · awaiting next check",
        "静默：侦察结果格式无法解析": "Silent: scout output unparseable",
        "静默：暂无高价值话题": "Silent: no high-value topic yet",
        "全局雷达": "Radar",
        "记忆回响": "Follow-up",
        "灵感火花": "Discovery",
        "读取网页正文": "Read webpage",
        "已拒绝该操作，正在继续…": "Operation rejected, continuing…",
        "等待你确认": "Awaiting approval",
        "等待你选择": "Awaiting your choice",
        "等待你接管": "Awaiting takeover",
        "架构师": "Architect",
        "PR 审查官": "PR Reviewer",
        "全栈工程师": "Full-Stack Dev",
        "星标助手": "Starred",
        "研发专家": "Engineering",
        "每天 09:30 晨间简报": "Daily 09:30 Morning Brief",
        "每天 18:00 日终总结": "Daily 18:00 EOD Summary",
        "每 4 小时健康巡检": "Every 4h Health Check",
        "工作日 09:30 晨间拆解": "Weekdays 09:30 Standup",
        "效率": "Productivity",
        "开发": "Development",
        "设计": "Design",
        "研发": "Engineering",
        "运维": "DevOps",
        "分析": "Analytics",
        "创作": "Creative",
        "搜索": "Search",
        "知识库": "Knowledge",
        "自动化": "Automation",
        "协作": "Collaboration",
        "默认分组": "Default",
        "全部项目": "All Projects",
        "全部频道": "All Channels",
        "每天": "Daily",
        "每周": "Weekly",
        "工作日": "Weekdays",
        "每小时": "Hourly",
        "每 4 小时": "Every 4h",
        "单次": "Once",
        "一次性": "Once",
        "中继节点": "Relay Node",
        "压缩上下文": "Compact Context",
        "分叉对话": "Fork Conversation",
        "清空消息": "Clear Messages",
        "Fast 模式": "Fast Mode",
        "全局搜索": "Global Search",
    ]

    private static let regexMinutesReset = try! NSRegularExpression(pattern: #"^(\d+)\s*分钟后重置$"#)
    private static let regexHoursReset = try! NSRegularExpression(pattern: #"^(\d+)\s*小时后重置$"#)
    private static let regexHoursMinsReset = try! NSRegularExpression(pattern: #"^(\d+)\s*小时\s*(\d+)\s*分(?:钟)?后重置$"#)
    private static let regexDaysReset = try! NSRegularExpression(pattern: #"^(\d+)\s*天后重置$"#)
    private static let regexDaysHoursReset = try! NSRegularExpression(pattern: #"^(\d+)\s*天\s*(\d+)\s*小时后重置$"#)
    private static let regexMinsAgo = try! NSRegularExpression(pattern: #"^(\d+)\s*分钟前$"#)
    private static let regexHoursAgo = try! NSRegularExpression(pattern: #"^(\d+)\s*小时前$"#)
    private static let regexDaysAgo = try! NSRegularExpression(pattern: #"^(\d+)\s*天前$"#)
    private static let regexOpenCodeUsage = try! NSRegularExpression(pattern: #"^OpenCode\s*免费按需\s*·\s*输入\s*(.+?)\s*/\s*输出\s*(.+)$"#)
    private static let regexOllamaModels = try! NSRegularExpression(pattern: #"^Ollama\s*\((\d+)\s*个本地模型\)$"#)
    private static let regexSubCount = try! NSRegularExpression(pattern: #"^(\d+)\s*个订阅$"#)
    private static let regexTeammatesThinking = try! NSRegularExpression(pattern: #"^(\d+)\s*位队友正在思考…$"#)
    private static let regexThoughtTokens = try! NSRegularExpression(pattern: #"^已消耗\s*(\d+)\s*thought tokens$"#)
    private static let regexStepCount = try! NSRegularExpression(pattern: #"^(\d+)\s*步$"#)
    private static let regexParenContent = try! NSRegularExpression(pattern: #"\(([^()]+)\)"#)

    private static func localizePatterns(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let range = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)

        if let m = regexMinutesReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "Resets in \(trimmed[r1])m"
        }
        if let m = regexHoursReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "Resets in \(trimmed[r1])h"
        }
        if let m = regexHoursMinsReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed),
           let r2 = Range(m.range(at: 2), in: trimmed) {
            return "Resets in \(trimmed[r1])h \(trimmed[r2])m"
        }
        if let m = regexDaysReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "Resets in \(trimmed[r1])d"
        }
        if let m = regexDaysHoursReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed),
           let r2 = Range(m.range(at: 2), in: trimmed) {
            return "Resets in \(trimmed[r1])d \(trimmed[r2])h"
        }
        if let m = regexMinsAgo.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "\(trimmed[r1])m ago"
        }
        if let m = regexHoursAgo.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "\(trimmed[r1])h ago"
        }
        if let m = regexDaysAgo.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "\(trimmed[r1])d ago"
        }
        if let m = regexOpenCodeUsage.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed),
           let r2 = Range(m.range(at: 2), in: trimmed) {
            return "OpenCode Free · In \(trimmed[r1].trimmingCharacters(in: .whitespaces)) / Out \(trimmed[r2].trimmingCharacters(in: .whitespaces))"
        }
        if let m = regexOllamaModels.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            let n = String(trimmed[r1])
            return "Ollama (\(n) local model\(n == "1" ? "" : "s"))"
        }
        if let m = regexSubCount.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            let n = String(trimmed[r1])
            return "\(n) plan\(n == "1" ? "" : "s")"
        }
        if let m = regexTeammatesThinking.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "\(trimmed[r1]) bots thinking…"
        }
        if let m = regexThoughtTokens.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "Used \(trimmed[r1]) thought tokens"
        }
        if let m = regexStepCount.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            let n = String(trimmed[r1])
            return "\(n) step\(n == "1" ? "" : "s")"
        }

        if trimmed.hasPrefix("账户余额 ") {
            return "Balance " + trimmed.dropFirst(5).trimmingCharacters(in: .whitespaces)
        }
        if trimmed.hasPrefix("明天 "), trimmed.hasSuffix(" 重置") {
            let mid = trimmed.dropFirst(3).dropLast(3).trimmingCharacters(in: .whitespaces)
            return "Resets tomorrow \(mid)"
        }
        if trimmed.hasPrefix("今天 "), trimmed.hasSuffix(" 重置") {
            let mid = trimmed.dropFirst(3).dropLast(3).trimmingCharacters(in: .whitespaces)
            return "Resets today \(mid)"
        }
        if trimmed.hasPrefix("调用工具 · ") {
            return "Tool · " + String(trimmed.dropFirst(7))
        }
        if trimmed.hasPrefix("内置工具 · ") {
            return "Built-in · " + String(trimmed.dropFirst(7))
        }
        if trimmed.hasPrefix("已阻止重复调用 · ") {
            return "Blocked duplicate call · " + String(trimmed.dropFirst(10))
        }
        if trimmed.hasPrefix("多阶段编排 · ") {
            return "Workflow · " + String(trimmed.dropFirst(8))
        }
        if trimmed.hasPrefix("正在协作 · "), trimmed.hasSuffix(" 推进中…") {
            let who = String(trimmed.dropFirst(7).dropLast(5)).trimmingCharacters(in: .whitespaces)
            return "Collaborating · \(exactMap[who] ?? who) working…"
        }
        if trimmed.hasSuffix(" 正在输入…") {
            let who = String(trimmed.dropLast(6)).trimmingCharacters(in: .whitespaces)
            if !who.isEmpty { return "\(exactMap[who] ?? who) is typing…" }
        }
        if trimmed.hasSuffix(" 正在思考…") {
            let whoRaw = String(trimmed.dropLast(6)).trimmingCharacters(in: .whitespaces)
            if !whoRaw.isEmpty {
                let mapped = whoRaw.components(separatedBy: "、").map { p in
                    let t = p.trimmingCharacters(in: .whitespaces)
                    return exactMap[t] ?? t
                }.joined(separator: ", ")
                return whoRaw.contains("、") ? "\(mapped) thinking…" : "\(mapped) is thinking…"
            }
        }
        if trimmed.hasSuffix(" 已读") {
            let who = String(trimmed.dropLast(3)).trimmingCharacters(in: .whitespaces)
            if !who.isEmpty { return "\(exactMap[who] ?? who) seen" }
        }
        if trimmed.hasPrefix("正在修改 "), trimmed.hasSuffix("…") {
            let hint = trimmed.dropFirst(5).dropLast(1).trimmingCharacters(in: .whitespaces)
            return "Editing \(hint)…"
        }
        if trimmed.hasPrefix("正在翻看 "), trimmed.hasSuffix("…") {
            let hint = trimmed.dropFirst(5).dropLast(1).trimmingCharacters(in: .whitespaces)
            return "Reading \(hint)…"
        }
        if trimmed.hasPrefix("正在处理 "), trimmed.hasSuffix("…") {
            let hint = trimmed.dropFirst(5).dropLast(1).trimmingCharacters(in: .whitespaces)
            return "Working on \(hint)…"
        }

        if trimmed.contains("余 "), trimmed.contains("%") {
            var s = trimmed
                .replacingOccurrences(of: "Gemini 周余 ", with: "Gemini Weekly ")
                .replacingOccurrences(of: "Claude/GPT 周余 ", with: "Claude/GPT Weekly ")
                .replacingOccurrences(of: "Gemini 5h 余 ", with: "Gemini 5h ")
                .replacingOccurrences(of: "周余 ", with: "Weekly ")
                .replacingOccurrences(of: "5h 余 ", with: "5h ")
                .replacingOccurrences(of: " 余 ", with: " ")
            let matches = regexParenContent.matches(in: s, range: NSRange(s.startIndex..<s.endIndex, in: s))
            for m in matches.reversed() {
                if let fullRange = Range(m.range, in: s),
                   let innerRange = Range(m.range(at: 1), in: s) {
                    let inner = String(s[innerRange])
                    s.replaceSubrange(fullRange, with: "(\(localize(inner)))")
                }
            }
            if s != trimmed { return s }
        }

        if trimmed.hasPrefix("已拦截：") {
            return "Blocked: " + String(trimmed.dropFirst(4))
        }
        if trimmed.hasPrefix("沙盒执行 · ") {
            return "Sandbox · " + String(trimmed.dropFirst(7))
        }
        if trimmed.hasPrefix("思考 · ") {
            let tail = String(trimmed.dropFirst(5))
            return "Thinking · " + (exactMap[tail] ?? tail)
        }
        if trimmed.hasPrefix("需先登录 ") {
            return "Sign in to " + String(trimmed.dropFirst(5))
        }
        if trimmed.hasPrefix("已连接 · ") {
            let tail = String(trimmed.dropFirst(6))
            return "Connected · " + (exactMap[tail] ?? tail)
        }
        if trimmed.hasPrefix("连接中 · ") {
            let tail = String(trimmed.dropFirst(6))
            return "Connecting · " + (exactMap[tail] ?? tail)
        }
        if trimmed.hasPrefix("分离自 · ") {
            let tail = String(trimmed.dropFirst(6))
            return "Detached from · " + (exactMap[tail] ?? tail)
        }
        if trimmed.hasPrefix("分叉自 ") {
            let tail = String(trimmed.dropFirst(4))
            return "Forked from " + (exactMap[tail] ?? tail)
        }
        if trimmed.hasPrefix("项目快捷入口 · ") {
            return "Project shortcut · " + String(trimmed.dropFirst(9))
        }
        if trimmed.hasSuffix(" · 分叉") {
            return String(trimmed.dropLast(5)) + " · Fork"
        }
        if trimmed.contains(" · ") {
            let parts = trimmed.components(separatedBy: " · ")
            var changed = false
            let mapped = parts.map { part -> String in
                let p = part.trimmingCharacters(in: .whitespaces)
                if let tr = exactMap[p] {
                    changed = true
                    return tr
                }
                return part
            }
            if changed {
                return mapped.joined(separator: " · ")
            }
        }
        return raw
    }
}

@inline(__always)
public func L(_ zh: String, _ en: String) -> String {
    MiloL10n.t(zh, en)
}
