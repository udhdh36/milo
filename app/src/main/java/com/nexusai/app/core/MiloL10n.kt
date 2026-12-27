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
        "长按拖入底栏 · 即时创作" to "Long-press to pin · Instant studio",
        "可拖入" to "Draggable",
        "低延迟双工对话" to "Low-latency duplex voice",
        "片段运行与预览" to "Run & preview code snippets",
        "多源检索报告" to "Multi-source research briefs",

        // Time, Host Transport & Status
        "刚刚" to "Just now",
        "今天" to "Today",
        "昨天" to "Yesterday",
        "前天" to "2 days ago",
        "本周" to "This Week",
        "最近 7 天" to "Last 7 Days",
        "最近 30 天" to "Last 30 Days",
        "更早" to "Earlier",
        "原对话已删除" to "Original chat deleted",
        "已配对" to "Paired",
        "移动端直连" to "Mobile Direct",
        "移动端 API Key 已配置" to "Mobile API Key Configured",
        "未检测 / 点击配置" to "Not detected · Tap to configure",
        "父代理" to "Parent Agent",
        "由会话分叉创建" to "Created from forked session",
        "USB 直连" to "USB Direct",
        "SSH 隧道" to "SSH Tunnel",
        "局域网直连" to "LAN Direct",
        "Tailscale 组网" to "Tailscale",
        "Cloudflare 隧道" to "Cloudflare Tunnel",
        "NAT 加密中继" to "Encrypted Relay",
        "秒切就绪" to "Instant Switch",
        "已缓存" to "Cached",
        "当前连接" to "Connected",
        "局域网" to "LAN",
        "隧道" to "Tunnel",
        "中继" to "Relay",
        "中继节点" to "Relay Node",
        "全局搜索" to "Global Search",
        "压缩上下文" to "Compact Context",
        "分叉对话" to "Fork Chat",
        "清空消息" to "Clear Messages",
        "Fast 模式" to "Fast Mode",
        "大号" to "Large",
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
        "未配置" to "Not Configured",
        "已登录" to "Signed In",
        "CLI 已登录" to "CLI Signed In",
        "未登录" to "Not Signed In",
        "按需" to "On-Demand",
        "可用" to "Available",
        "在线" to "Online",
        "离线" to "Offline",
        "空闲" to "Idle",
        "值守中" to "Watching",
        "就绪" to "Ready",
        "未就绪" to "Not Ready",
        "待命就绪" to "Ready",
        "已读" to "Seen",
        "上传失败" to "Upload failed",
        "单次已完成" to "One-time run completed",
        "重启中断" to "Interrupted by Restart",
        "对话自动同步" to "Auto-synced",

        // Quota & Provider Labels
        "待刷新" to "Pending Refresh",
        "即将重置" to "Resetting soon",
        "实时窗口计量" to "Live Window Meter",
        "实时累计计量" to "Live Usage Meter",
        "正在同步订阅额度" to "Syncing subscription quota",
        "正在同步订阅…" to "Syncing subscriptions…",
        "正在读取本机 CLI 实时额度" to "Reading live local CLI quota",
        "本机 CLI / BYOM 直连" to "Local CLI / BYOM Direct",
        "本机守护进程" to "Local Daemon",
        "已连接 · 本机守护进程" to "Connected · Local Daemon",
        "已配置 API Key" to "API Key Configured",
        "5 小时余量" to "5h Remaining",
        "5小时余量" to "5h Remaining",
        "5 小时" to "5h",
        "5小时" to "5h",
        "周余量" to "Weekly Remaining",
        "Gemini 5 小时" to "Gemini 5h",
        "Gemini 周余量" to "Gemini Weekly",
        "Gemini 周" to "Gemini Weekly",
        "Claude/GPT 周余量" to "Claude/GPT Weekly",
        "Claude/GPT 周" to "Claude/GPT Weekly",
        "Opus 周余量" to "Opus Weekly",
        "Opus 周" to "Opus Weekly",
        "Sonnet 周余量" to "Sonnet Weekly",
        "Sonnet 周" to "Sonnet Weekly",
        "免费" to "Free",
        "5 小时窗口" to "5h Window",
        "5小时窗口" to "5h Window",
        "7 天窗口" to "Weekly Window",
        "7天窗口" to "Weekly Window",
        "每周窗口" to "Weekly Window",
        "周窗口" to "Weekly Window",
        "周" to "Weekly",
        "3P 周" to "3P Weekly",
        "API Key 按需" to "API Key On-Demand",
        "OpenCode 免费" to "OpenCode Free",
        "OpenCode 免费模型 · 按需可用" to "OpenCode free models · On-demand",
        "本地 Claude CLI 已就绪" to "Local Claude CLI ready",
        "本地 Gemini CLI 已就绪" to "Local Gemini CLI ready",
        "Anthropic 按需计量 · 无固定窗口上限" to "Anthropic pay-as-you-go · No fixed window cap",
        "OpenAI 按需计量 · 无固定窗口上限" to "OpenAI pay-as-you-go · No fixed window cap",
        "Gemini 按需计量 · 无固定窗口上限" to "Gemini pay-as-you-go · No fixed window cap",
        "按需计量 · 无固定窗口上限" to "Pay-as-you-go · No fixed window cap",
        "按需计量 · 实时同步" to "Pay-as-you-go · Live sync",
        "按需计量" to "Pay-as-you-go",
        "本地无限制" to "Local unlimited",
        "本地 Ollama" to "Local Ollama",
        "Ollama 本地模型" to "Ollama Local Models",
        "BYOM 自定义" to "Custom BYOM",
        "免费直连" to "Free Direct",
        "API 余额可用" to "API balance available",
        "本机订阅通道" to "Local Subscription",
        "按需通道" to "On-Demand",
        "无固定时间窗上限" to "No fixed window cap",
        "各模型周余量" to "Weekly model quota",
        "多订阅综合均值" to "Combined plan average",
        "未登录订阅" to "Not Signed In",
        "请先登录 CLI 或配置 API Key" to "Sign in via CLI or add an API key",
        "检测中" to "Checking",
        "等待探测" to "Waiting to probe",
        "配置 Key 可用" to "Configure API key",
        "本地" to "Local",
        "宿主环境变量" to "Host Env Variable",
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

        // Default Plugins (Daemon canonical & client seeds)
        "GitHub 连接器" to "GitHub Connector",
        "Figma 解析" to "Figma Parser",
        "Notion 同步" to "Notion Sync",
        "本地知识库" to "Local Knowledge Base",
        "网页浏览" to "Web Browser",
        "代码执行" to "Code Execution",
        "长期记忆" to "Long-Term Memory",
        "MCP 服务器" to "MCP Server",
        "允许定时触发" to "Scheduled Triggers",
        "关联仓库 PR、Issues 与 CI 状态" to "Link repo PRs, issues, and CI status",
        "提取设计稿组件与颜色令牌" to "Extract design components and color tokens",
        "同步文档与技术规范到工作区" to "Sync docs and tech specs to workspace",
        "检索工作区代码、README 与 MEMORY.md" to "Search workspace code, README, and MEMORY.md",
        "实时抓取文档、发布说明与网页正文" to "Fetch live docs, release notes, and web pages",
        "在宿主机沙盒安全运行测试与验证脚本" to "Run tests and scripts safely in host sandbox",
        "自动维护并同步 MEMORY.md 长期记忆" to "Maintain and sync long-term MEMORY.md",
        "挂载本地或远程 Model Context Protocol 工具" to "Mount local or remote MCP tools",
        "启用 Bot 定时主动汇报与巡检执行" to "Enable scheduled Bot check-ins and reports",
        "读取仓库 Issues、PR 与文件目录" to "Read repo issues, PRs, and files",
        "同步设计稿样式与间距规范" to "Sync design styles & spacing specs",
        "双向关联团队文档与会议纪要" to "Two-way sync for docs & meeting notes",
        "快速检索个人笔记与项目文档" to "Search personal notes & project docs",
        "实时抓取并归纳公开网页内容" to "Fetch & summarize public web pages",
        "允许 AI 在沙盒中运行代码片段" to "Let AI run code snippets in sandbox",
        "跨会话记住偏好与项目约定" to "Remember preferences & project conventions",
        "接入自定义 MCP 工具与数据源" to "Connect custom MCP tools & data sources",
        "允许 Bot 按定时任务自动运行并推送" to "Let Bots run & notify on schedules",
        "文档" to "Docs",
        "知识" to "Knowledge",
        "工具" to "Tools",
        "记忆" to "Memory",
        "扩展" to "Extensions",
        "代码" to "Code",
        "能力" to "Capability",
        "连接" to "Connect",
        "检索" to "Search",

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
        "正在输入…" to "Typing…",
        "正在思考…" to "Thinking…",
        "正在整理思路…" to "Organizing thoughts…",
        "正在梳理思路…" to "Organizing thoughts…",
        "正在推进任务…" to "Working on task…",
        "正在协作执行…" to "Collaborating…",
        "正在与队友协同处理…" to "Collaborating with teammates…",
        "正在查阅代码…" to "Reading code…",
        "正在翻看工作区文件…" to "Reading workspace files…",
        "正在检索相关代码…" to "Searching code…",
        "正在修改代码…" to "Editing code…",
        "正在检查代码变更…" to "Checking git diff…",
        "正在运行命令…" to "Running command…",
        "正在执行命令…" to "Running command…",
        "正在执行…" to "Executing…",
        "正在运行测试验证…" to "Running tests…",
        "正在构建验证…" to "Building…",
        "正在更新长期记忆…" to "Updating long-term memory…",
        "正在检索技能…" to "Checking skills…",
        "正在调用技能库…" to "Using skills…",
        "正在浏览网页…" to "Browsing webpage…",
        "正在操作浏览器…" to "Operating browser…",
        "正在查资料…" to "Researching…",
        "正在配置定时例程…" to "Configuring schedule…",
        "正在恢复工作区快照…" to "Restoring snapshot…",
        "正在生成配图…" to "Generating image…",
        "正在调用扩展工具…" to "Running extension tool…",
        "正在读取本机信息…" to "Reading local info…",
        "正在汇集全员团队情报…" to "Gathering team intelligence…",
        "正在调整主动脉搏…" to "Adjusting proactive pulse…",
        "已就绪 · 等待下次检查" to "Ready · awaiting next check",
        "静默：侦察结果格式无法解析" to "Silent: scout output unparseable",
        "静默：暂无高价值话题" to "Silent: no high-value topic yet",
        "全局雷达" to "Radar",
        "记忆回响" to "Follow-up",
        "灵感火花" to "Discovery",
        "读取网页正文" to "Read webpage",
        "已拒绝该操作，正在继续…" to "Operation rejected, continuing…",
        "等待你确认" to "Awaiting approval",
        "等待你选择" to "Awaiting your choice",
        "等待你接管" to "Awaiting takeover",
        "架构师" to "Architect",
        "PR 审查官" to "PR Reviewer",
        "全栈工程师" to "Full-Stack Dev",
        "星标助手" to "Starred",
        "研发专家" to "Engineering",
        "每天 09:30 晨间简报" to "Daily 09:30 Morning Brief",
        "每天 18:00 日终总结" to "Daily 18:00 EOD Summary",
        "每 4 小时健康巡检" to "Every 4h Health Check",
        "工作日 09:30 晨间拆解" to "Weekdays 09:30 Standup",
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
        "请在电脑上点「允许」" to "Click \"Allow\" on your computer",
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
    private val rxOpenCodeUsage = Regex("""^OpenCode\s*免费按需\s*·\s*输入\s*(.+?)\s*/\s*输出\s*(.+)$""")
    private val rxOllamaModels = Regex("""^Ollama\s*\((\d+)\s*个本地模型\)$""")
    private val rxSubCount = Regex("""^(\d+)\s*个订阅$""")
    private val rxTeammatesThinking = Regex("""^(\d+)\s*位队友正在思考…$""")
    private val rxThoughtTokens = Regex("""^已消耗\s*(\d+)\s*thought tokens$""")
    private val rxStepCount = Regex("""^(\d+)\s*步$""")
    private val rxParenContent = Regex("""\(([^()]+)\)""")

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
        rxOpenCodeUsage.matchEntire(trimmed)?.let {
            return "OpenCode Free · In ${it.groupValues[1].trim()} / Out ${it.groupValues[2].trim()}"
        }
        rxOllamaModels.matchEntire(trimmed)?.let {
            val n = it.groupValues[1]
            return "Ollama ($n local model${if (n == "1") "" else "s"})"
        }
        rxSubCount.matchEntire(trimmed)?.let {
            val n = it.groupValues[1]
            return "$n plan${if (n == "1") "" else "s"}"
        }
        rxTeammatesThinking.matchEntire(trimmed)?.let {
            return "${it.groupValues[1]} bots thinking…"
        }
        rxThoughtTokens.matchEntire(trimmed)?.let {
            return "Used ${it.groupValues[1]} thought tokens"
        }
        rxStepCount.matchEntire(trimmed)?.let {
            val n = it.groupValues[1]
            return "$n step${if (n == "1") "" else "s"}"
        }

        if (trimmed.startsWith("账户余额 ")) {
            return "Balance ${trimmed.removePrefix("账户余额 ").trim()}"
        }
        if (trimmed.startsWith("明天 ") && trimmed.endsWith(" 重置")) {
            return "Resets tomorrow ${trimmed.removePrefix("明天 ").removeSuffix(" 重置").trim()}"
        }
        if (trimmed.startsWith("今天 ") && trimmed.endsWith(" 重置")) {
            return "Resets today ${trimmed.removePrefix("今天 ").removeSuffix(" 重置").trim()}"
        }
        if (trimmed.startsWith("调用工具 · ")) {
            return "Tool · ${trimmed.removePrefix("调用工具 · ")}"
        }
        if (trimmed.startsWith("内置工具 · ")) {
            return "Built-in · ${trimmed.removePrefix("内置工具 · ")}"
        }
        if (trimmed.startsWith("已阻止重复调用 · ")) {
            return "Blocked duplicate call · ${trimmed.removePrefix("已阻止重复调用 · ")}"
        }
        if (trimmed.startsWith("多阶段编排 · ")) {
            return "Workflow · ${trimmed.removePrefix("多阶段编排 · ")}"
        }
        if (trimmed.startsWith("正在协作 · ") && trimmed.endsWith(" 推进中…")) {
            val who = trimmed.removePrefix("正在协作 · ").removeSuffix(" 推进中…").trim()
            return "Collaborating · ${exactMap[who] ?: who} working…"
        }
        if (trimmed.endsWith(" 正在输入…")) {
            val who = trimmed.removeSuffix(" 正在输入…").trim()
            if (who.isNotEmpty()) return "${exactMap[who] ?: who} is typing…"
        }
        if (trimmed.endsWith(" 正在思考…")) {
            val whoRaw = trimmed.removeSuffix(" 正在思考…").trim()
            if (whoRaw.isNotEmpty()) {
                val mapped = whoRaw.split("、").joinToString(", ") { p -> exactMap[p.trim()] ?: p.trim() }
                return if (whoRaw.contains("、")) "$mapped thinking…" else "$mapped is thinking…"
            }
        }
        if (trimmed.endsWith(" 已读")) {
            val who = trimmed.removeSuffix(" 已读").trim()
            if (who.isNotEmpty()) return "${exactMap[who] ?: who} seen"
        }
        if (trimmed.startsWith("正在修改 ") && trimmed.endsWith("…")) {
            return "Editing ${trimmed.removePrefix("正在修改 ").removeSuffix("…").trim()}…"
        }
        if (trimmed.startsWith("正在翻看 ") && trimmed.endsWith("…")) {
            return "Reading ${trimmed.removePrefix("正在翻看 ").removeSuffix("…").trim()}…"
        }
        if (trimmed.startsWith("正在处理 ") && trimmed.endsWith("…")) {
            return "Working on ${trimmed.removePrefix("正在处理 ").removeSuffix("…").trim()}…"
        }

        if (trimmed.contains("余 ") && trimmed.contains("%")) {
            var s = trimmed
                .replace("Gemini 周余 ", "Gemini Weekly ")
                .replace("Claude/GPT 周余 ", "Claude/GPT Weekly ")
                .replace("Gemini 5h 余 ", "Gemini 5h ")
                .replace("周余 ", "Weekly ")
                .replace("5h 余 ", "5h ")
                .replace(" 余 ", " ")
            s = rxParenContent.replace(s) { m ->
                "(${localize(m.groupValues[1])})"
            }
            if (s != trimmed) return s
        }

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
        if (trimmed.startsWith("连接中 · ")) {
            val tail = trimmed.removePrefix("连接中 · ")
            return "Connecting · ${exactMap[tail] ?: tail}"
        }
        if (trimmed.startsWith("分离自 · ")) {
            val tail = trimmed.removePrefix("分离自 · ")
            return "Detached from · ${exactMap[tail] ?: tail}"
        }
        if (trimmed.startsWith("分叉自 ")) {
            val tail = trimmed.removePrefix("分叉自 ")
            return "Forked from ${exactMap[tail] ?: tail}"
        }
        if (trimmed.startsWith("项目快捷入口 · ")) {
            return "Project shortcut · ${trimmed.removePrefix("项目快捷入口 · ")}"
        }
        if (trimmed.endsWith(" · 分叉")) {
            return "${trimmed.removeSuffix(" · 分叉")} · Fork"
        }
        if (trimmed.contains(" · ")) {
            val parts = trimmed.split(" · ")
            var changed = false
            val mapped = parts.map { part ->
                val tr = exactMap[part.trim()]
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
