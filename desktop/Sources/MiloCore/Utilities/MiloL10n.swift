import Foundation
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
    private static let lock = NSLock()
    private nonisolated(unsafe) static var _current: ResolvedLanguage = .zhCN

    public static var current: ResolvedLanguage {
        lock.lock()
        defer { lock.unlock() }
        return _current
    }

    public static var isEnglish: Bool {
        current == .en
    }

    public static func setCurrent(_ lang: ResolvedLanguage) {
        lock.lock()
        _current = lang
        lock.unlock()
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

        // Time & Status
        "刚刚": "Just now",
        "今天": "Today",
        "昨天": "Yesterday",
        "前天": "2 days ago",
        "本周": "This Week",
        "更早": "Earlier",
        "进行中": "Running",
        "执行中": "Running",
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
        "已启用": "Enabled",
        "已停用": "Disabled",
        "未启用": "Disabled",
        "已安装": "Installed",
        "未安装": "Not Installed",
        "已登录": "Signed In",
        "未登录": "Not Signed In",
        "按需": "On-Demand",
        "可用": "Available",
        "在线": "Online",
        "离线": "Offline",
        "空闲": "Idle",
        "值守中": "Watching",
        "待命就绪": "Ready",
        "重启中断": "Interrupted by Restart",

        // Quota & Provider Labels
        "待刷新": "Pending Refresh",
        "即将重置": "Resetting soon",
        "实时窗口计量": "Live Window Meter",
        "实时累计计量": "Live Usage Meter",
        "正在同步订阅额度": "Syncing subscription quota",
        "本机 CLI / BYOM 直连": "Local CLI / BYOM Direct",
        "本机守护进程": "Local Daemon",
        "已连接 · 本机守护进程": "Connected · Local Daemon",
        "已配置 API Key": "API Key Configured",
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
        "正在思考…": "Thinking…",
        "正在整理思路…": "Organizing thoughts…",
        "正在查阅代码…": "Reading code…",
        "正在运行命令…": "Running command…",
        "正在更新长期记忆…": "Updating long-term memory…",
        "正在检索技能…": "Checking skills…",
        "正在浏览网页…": "Browsing webpage…",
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

    private static func localizePatterns(_ raw: String) -> String {
        let range = NSRange(raw.startIndex..<raw.endIndex, in: raw)

        if let m = regexMinutesReset.firstMatch(in: raw, range: range),
           let r1 = Range(m.range(at: 1), in: raw) {
            return "Resets in \(raw[r1])m"
        }
        if let m = regexHoursReset.firstMatch(in: raw, range: range),
           let r1 = Range(m.range(at: 1), in: raw) {
            return "Resets in \(raw[r1])h"
        }
        if let m = regexHoursMinsReset.firstMatch(in: raw, range: range),
           let r1 = Range(m.range(at: 1), in: raw),
           let r2 = Range(m.range(at: 2), in: raw) {
            return "Resets in \(raw[r1])h \(raw[r2])m"
        }
        if let m = regexDaysReset.firstMatch(in: raw, range: range),
           let r1 = Range(m.range(at: 1), in: raw) {
            return "Resets in \(raw[r1])d"
        }
        if let m = regexDaysHoursReset.firstMatch(in: raw, range: range),
           let r1 = Range(m.range(at: 1), in: raw),
           let r2 = Range(m.range(at: 2), in: raw) {
            return "Resets in \(raw[r1])d \(raw[r2])h"
        }
        if let m = regexMinsAgo.firstMatch(in: raw, range: range),
           let r1 = Range(m.range(at: 1), in: raw) {
            return "\(raw[r1])m ago"
        }
        if let m = regexHoursAgo.firstMatch(in: raw, range: range),
           let r1 = Range(m.range(at: 1), in: raw) {
            return "\(raw[r1])h ago"
        }
        if let m = regexDaysAgo.firstMatch(in: raw, range: range),
           let r1 = Range(m.range(at: 1), in: raw) {
            return "\(raw[r1])d ago"
        }
        if raw.hasPrefix("已拦截：") {
            return "Blocked: " + String(raw.dropFirst(4))
        }
        if raw.hasPrefix("沙盒执行 · ") {
            return "Sandbox · " + String(raw.dropFirst(7))
        }
        if raw.hasPrefix("思考 · ") {
            let tail = String(raw.dropFirst(5))
            return "Thinking · " + (exactMap[tail] ?? tail)
        }
        if raw.hasPrefix("需先登录 ") {
            return "Sign in to " + String(raw.dropFirst(5))
        }
        if raw.hasPrefix("已连接 · ") {
            let tail = String(raw.dropFirst(6))
            return "Connected · " + (exactMap[tail] ?? tail)
        }
        if raw.contains(" · ") {
            let parts = raw.components(separatedBy: " · ")
            var changed = false
            let mapped = parts.map { part -> String in
                if let tr = exactMap[part] {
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
