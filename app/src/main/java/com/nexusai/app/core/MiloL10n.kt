package com.nexusai.app.core

import java.util.Locale

enum class ResolvedLanguage(val wireCode: String) {
    ZH_CN("ZH_CN"),
    EN("EN");

    val isEnglish: Boolean
        get() = this == EN

    val speechLocaleTag: String
        get() = if (this == EN) "en-US" else "zh-CN"

    val displayName: String
        get() = when (this) {
            ZH_CN -> "简体中文"
            EN -> "English"
        }
}

object MiloL10n {
    @Volatile
    private var currentLang: ResolvedLanguage = ResolvedLanguage.ZH_CN

    val current: ResolvedLanguage
        get() = currentLang

    val isEnglish: Boolean
        get() = currentLang == ResolvedLanguage.EN

    fun setCurrent(lang: ResolvedLanguage) {
        currentLang = lang
    }

    fun detectSystemLanguage(locale: Locale? = Locale.getDefault()): ResolvedLanguage {
        val lang = locale?.language?.lowercase(Locale.ROOT).orEmpty()
        return when {
            lang.startsWith("zh") -> ResolvedLanguage.ZH_CN
            lang.isEmpty() -> ResolvedLanguage.ZH_CN
            else -> ResolvedLanguage.EN
        }
    }

    fun t(zh: String, en: String): String = if (isEnglish) en else zh

    private val exactMap: Map<String, String> = mapOf(
        // Core Dock & Navigation
        "会话" to "Chat",
        "对话" to "Chat",
        "面板" to "Panel",
        "Bot" to "Bot",
        "全部" to "All",
        "项目" to "Projects",
        "定时任务" to "Scheduled",
        "日程" to "Schedule",
        "小程序" to "Mini Apps",
        "插件" to "Plugins",
        "插件市场" to "Plugin Market",
        "额度" to "Quota",
        "宿主机" to "Hosts",
        "总览" to "Overview",
        "工作区" to "Workspaces",
        "绘画" to "Drawing",
        "AI 绘图" to "AI Drawing",
        "绘图" to "Drawing",
        "实时语音" to "Live Voice",
        "语音" to "Voice",
        "代码沙盒" to "Code Sandbox",
        "沙盒" to "Sandbox",
        "深度研究" to "Deep Research",
        "翻译润色" to "Translate & Polish",
        "翻译" to "Translate",
        "网页速览" to "Web Reader",
        "幕僚长" to "Chief of Staff",
        "新对话" to "New Chat",
        "新建对话" to "New Chat",
        "新对话线程" to "New Thread",
        "独立对话" to "Standalone",
        "独立会话" to "Standalone",
        "最近会话" to "Recent",
        "全部对话" to "All Chats",
        "归档" to "Archived",
        "已归档" to "Archived",
        "收藏" to "Starred",
        "置顶" to "Pinned",
        "入口" to "Hub",
        "功能" to "Tool",
        "管理项目与代码仓库" to "Manage projects & repositories",
        "多引擎总控与任务派发" to "Multi-engine orchestration & dispatch",
        "定时执行与自动提醒" to "Scheduled runs & reminders",
        "轻工具集合 · 即用即走" to "Lightweight instant utilities",
        "AI 绘图与画板导出" to "AI image studio & canvas export",
        "低延迟双工对话" to "Low-latency duplex voice",
        "片段运行与预览" to "Run & preview code snippets",
        "多源检索报告" to "Multi-source research briefs",

        // Time & Status
        "刚刚" to "Just now",
        "今天" to "Today",
        "昨天" to "Yesterday",
        "前天" to "2 days ago",
        "本周" to "This Week",
        "更早" to "Earlier",
        "进行中" to "Running",
        "执行中" to "Running",
        "运行中" to "Running",
        "思考中" to "Thinking",
        "思考中…" to "Thinking…",
        "正在推理" to "Reasoning",
        "排队中" to "Queued",
        "待审批" to "Pending Approval",
        "待确认" to "Needs Confirmation",
        "待接管" to "Takeover Needed",
        "已完成" to "Completed",
        "已中断" to "Interrupted",
        "已停止" to "Stopped",
        "已失败" to "Failed",
        "失败" to "Failed",
        "已取消" to "Cancelled",
        "已拒绝" to "Rejected",
        "已批准" to "Approved",
        "已允许" to "Allowed",
        "已连接" to "Connected",
        "未连接" to "Disconnected",
        "连接中" to "Connecting",
        "连接中…" to "Connecting…",
        "正在连接…" to "Connecting…",
        "已启用" to "Enabled",
        "已停用" to "Disabled",
        "未启用" to "Disabled",
        "已安装" to "Installed",
        "未安装" to "Not Installed",
        "已登录" to "Signed In",
        "未登录" to "Not Signed In",
        "按需" to "On-Demand",
        "可用" to "Available",
        "在线" to "Online",
        "离线" to "Offline",
        "空闲" to "Idle",
        "值守中" to "Watching",
        "待命就绪" to "Ready",
        "重启中断" to "Interrupted by Restart",
        "对话自动同步" to "Auto-synced",

        // Quota & Provider Labels
        "待刷新" to "Pending Refresh",
        "即将重置" to "Resetting soon",
        "实时窗口计量" to "Live Window Meter",
        "实时累计计量" to "Live Usage Meter",
        "正在同步订阅额度" to "Syncing subscription quota",
        "本机 CLI / BYOM 直连" to "Local CLI / BYOM Direct",
        "本机守护进程" to "Local Daemon",
        "已连接 · 本机守护进程" to "Connected · Local Daemon",
        "已配置 API Key" to "API Key Configured",
        "旗舰推理" to "Flagship Reasoning",
        "旗舰深度" to "Flagship Deep",
        "主力高速" to "Fast Mainline",
        "全能均衡" to "Balanced",
        "深度思考" to "Deep Thinking",
        "默认主力" to "Default Mainline",
        "支持极速" to "Fast Mode Ready",
        "轻量高速" to "Light & Fast",
        "高性价比" to "Cost-Efficient",
        "Claude 极速输出通道" to "Claude Fast Output Lane",
        "ChatGPT 优先算力通道" to "ChatGPT Priority Compute Lane",

        // Reasoning Efforts
        "无思考" to "Off",
        "极简" to "Minimal",
        "低" to "Low",
        "中" to "Medium",
        "高" to "High",
        "超高" to "Extra High",
        "最高" to "Max",
        "极限" to "Ultra",
        "思考 · 无" to "Thinking · Off",
        "思考 · 极简" to "Thinking · Minimal",
        "思考 · 低" to "Thinking · Low",
        "思考 · 中" to "Thinking · Medium",
        "思考 · 高" to "Thinking · High",
        "思考 · 超高" to "Thinking · Extra High",
        "思考 · 最高" to "Thinking · Max",
        "思考 · 极限" to "Thinking · Ultra",

        // Permissions & Modes
        "只读" to "Read-Only",
        "只读查看" to "Read-only access",
        "只读模式" to "Read-Only",
        "需审批" to "Ask Approval",
        "需确认" to "Ask Approval",
        "自动编辑" to "Auto Edit",
        "自动改写" to "Auto Edit",
        "完全访问" to "Full Access",
        "完全权限" to "Full Access",
        "完全放权" to "Full Access",
        "计划模式" to "Plan Mode",
        "多 Agent 协同" to "Multi-Agent",
        "并行子代理" to "Parallel Subagent",
        "子代理" to "Subagent",
        "独立 Worktree" to "Isolated Worktree",
        "只读调研" to "Read-Only Research",
        "图像生成" to "Image Generation",
        "交叉审查" to "Cross Review",

        // Approval & Process Steps
        "写入文件" to "Write File",
        "修改文件" to "Modify File",
        "执行命令" to "Run Command",
        "读取文件" to "Read File",
        "搜索代码" to "Search Code",
        "查看目录" to "List Directory",
        "用户拒绝了此操作（或审批超时）" to "Operation rejected by user (or approval timed out)",
        "请登录网页后交还 Bot" to "Sign in on the webpage and hand back to Bot",
        "已在竖屏浏览器打开目标页面，请在聊天卡片内完成登录或验证后点击「登好了，交给 Bot 继续」。" to
            "Target page opened in the mobile browser. Complete sign-in or verification in the card, then tap \"Done, hand back to Bot\".",

        // Bot Presence & Categories
        "正在思考…" to "Thinking…",
        "正在整理思路…" to "Organizing thoughts…",
        "正在查阅代码…" to "Reading code…",
        "正在运行命令…" to "Running command…",
        "正在更新长期记忆…" to "Updating long-term memory…",
        "正在检索技能…" to "Checking skills…",
        "正在浏览网页…" to "Browsing webpage…",
        "效率" to "Productivity",
        "开发" to "Development",
        "设计" to "Design",
        "研发" to "Engineering",
        "运维" to "DevOps",
        "分析" to "Analytics",
        "创作" to "Creative",
        "搜索" to "Search",
        "知识库" to "Knowledge",
        "自动化" to "Automation",
        "协作" to "Collaboration",
        "默认分组" to "Default",
        "全部项目" to "All Projects",
        "全部频道" to "All Channels",
        "每天" to "Daily",
        "每周" to "Weekly",
        "每周一" to "Weekly (Mon)",
        "工作日" to "Weekdays",
        "每 4 小时" to "Every 4h",
        "每小时" to "Hourly",
        "单次" to "Once",
        "单次定时" to "Once",
        "一次性" to "Once",
        "远程" to "Remote",
        "已复制" to "Copied",
        "已复制到剪贴板" to "Copied to clipboard",
        "连接失败，请重试" to "Connection failed, please retry",
        "请在电脑上点「允许」" to "Tap \"Allow\" on your computer",
        "请在电脑上点击「允许」确认连接" to "Click \"Allow\" on your computer to confirm",
        "无效的 Milo 配对链接" to "Invalid Milo pairing link",
        "连接链接已过期，请在电脑上刷新后重试" to "Pairing link expired. Refresh on your computer and try again",
    )

    private val rxMinReset = Regex("""^(\d+)\s*分钟后重置$""")
    private val rxHourReset = Regex("""^(\d+)\s*小时后重置$""")
    private val rxHourMinReset = Regex("""^(\d+)\s*小时\s*(\d+)\s*分(?:钟)?后重置$""")
    private val rxDayReset = Regex("""^(\d+)\s*天后重置$""")
    private val rxDayHourReset = Regex("""^(\d+)\s*天\s*(\d+)\s*小时后重置$""")
    private val rxMinAgo = Regex("""^(\d+)\s*分钟前$""")
    private val rxHourAgo = Regex("""^(\d+)\s*小时前$""")
    private val rxDayAgo = Regex("""^(\d+)\s*天前$""")

    fun localize(raw: String): String {
        if (!isEnglish || raw.isEmpty()) return raw
        exactMap[raw]?.let { return it }
        val trimmed = raw.trim()
        if (trimmed != raw) exactMap[trimmed]?.let { return it }

        rxMinReset.matchEntire(trimmed)?.let { return "Resets in ${it.groupValues[1]}m" }
        rxHourReset.matchEntire(trimmed)?.let { return "Resets in ${it.groupValues[1]}h" }
        rxHourMinReset.matchEntire(trimmed)?.let { return "Resets in ${it.groupValues[1]}h ${it.groupValues[2]}m" }
        rxDayReset.matchEntire(trimmed)?.let { return "Resets in ${it.groupValues[1]}d" }
        rxDayHourReset.matchEntire(trimmed)?.let { return "Resets in ${it.groupValues[1]}d ${it.groupValues[2]}h" }
        rxMinAgo.matchEntire(trimmed)?.let { return "${it.groupValues[1]}m ago" }
        rxHourAgo.matchEntire(trimmed)?.let { return "${it.groupValues[1]}h ago" }
        rxDayAgo.matchEntire(trimmed)?.let { return "${it.groupValues[1]}d ago" }

        if (trimmed.startsWith("已拦截：")) return "Blocked: ${trimmed.removePrefix("已拦截：")}"
        if (trimmed.startsWith("沙盒执行 · ")) return "Sandbox · ${trimmed.removePrefix("沙盒执行 · ")}"
        if (trimmed.startsWith("思考 · ")) {
            val tail = trimmed.removePrefix("思考 · ")
            return "Thinking · ${exactMap[tail] ?: tail}"
        }
        if (trimmed.startsWith("需先登录 ")) return "Sign in to ${trimmed.removePrefix("需先登录 ")}"
        if (trimmed.startsWith("已连接 · ")) {
            val tail = trimmed.removePrefix("已连接 · ")
            return "Connected · ${exactMap[tail] ?: tail}"
        }
        if (trimmed.contains(" · ")) {
            val parts = trimmed.split(" · ")
            var changed = false
            val mapped = parts.map { part ->
                val tr = exactMap[part]
                if (tr != null) {
                    changed = true
                    tr
                } else {
                    part
                }
            }
            if (changed) return mapped.joinToString(" · ")
        }
        return raw
    }
}

fun L(zh: String, en: String): String = MiloL10n.t(zh, en)
