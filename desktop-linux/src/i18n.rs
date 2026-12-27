pub use crate::models::AppLanguage;
#[cfg(not(test))]
use std::sync::atomic::{AtomicBool, Ordering};

#[cfg(not(test))]
static CURRENT_IS_ENGLISH: AtomicBool = AtomicBool::new(false);

#[cfg(test)]
pub(crate) static TEST_I18N_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

#[cfg(test)]
thread_local! {
    static TEST_CURRENT_IS_ENGLISH: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
}

/// Returns whether the active UI language is English.
#[inline]
pub fn is_english() -> bool {
    #[cfg(not(test))]
    {
        CURRENT_IS_ENGLISH.load(Ordering::Acquire)
    }
    #[cfg(test)]
    {
        TEST_CURRENT_IS_ENGLISH.with(|c| c.get())
    }
}

/// Sets the active UI language flag (`true` = English, `false` = Simplified Chinese).
#[inline]
pub fn set_english(v: bool) {
    #[cfg(not(test))]
    {
        CURRENT_IS_ENGLISH.store(v, Ordering::Release);
    }
    #[cfg(test)]
    {
        TEST_CURRENT_IS_ENGLISH.with(|c| c.set(v));
    }
}

/// Parses a POSIX locale string (e.g. `"en_US.UTF-8"`, `"zh_CN.UTF-8"`, `"C"`, `"POSIX"`).
/// Returns `false` for Chinese locales, empty strings, or bare `"C"` / `"POSIX"` fallbacks;
/// returns `true` for all other non-empty locales (such as `"en_US.UTF-8"`).
pub fn locale_is_english(raw: &str) -> bool {
    let loc = raw.trim().to_ascii_lowercase();
    if loc.starts_with("zh") {
        return false;
    }
    !loc.is_empty() && loc != "c" && !loc.starts_with("posix")
}

/// Detects whether the Linux system locale prefers English by checking `LC_ALL`, `LC_MESSAGES`,
/// and `LANG` in standard POSIX precedence order.
pub fn detect_system_is_english() -> bool {
    for key in ["LC_ALL", "LC_MESSAGES", "LANG"] {
        if let Ok(val) = std::env::var(key) {
            let trimmed = val.trim();
            if !trimmed.is_empty() {
                return locale_is_english(trimmed);
            }
        }
    }
    false
}

/// Resolves whether the effective UI language should be English given the user preference
/// and the detected system locale.
#[inline]
pub fn resolve_is_english(lang: AppLanguage, sys_is_english: bool) -> bool {
    match lang {
        AppLanguage::EN => true,
        AppLanguage::ZH_CN => false,
        AppLanguage::SYSTEM => sys_is_english,
    }
}

/// Synchronizes the global UI language flag from the configured `AppLanguage` preference.
pub fn sync_from_pref(lang: AppLanguage) {
    let sys_en = if lang == AppLanguage::SYSTEM {
        detect_system_is_english()
    } else {
        false
    };
    set_english(resolve_is_english(lang, sys_en));
}

/// Returns `en` when English is active, otherwise `zh`.
#[inline]
pub fn t<'a>(zh: &'a str, en: &'a str) -> &'a str {
    if is_english() {
        en
    } else {
        zh
    }
}

/// Localizes dynamic, persisted, or daemon-provided Chinese UI labels when English is active.
/// Leaves user-authored text untouched while keeping status badges, countdowns, dock titles,
/// provider metadata, process step labels, and seed items seamlessly localized.
pub fn localize_dynamic(raw: &str) -> String {
    if raw.is_empty() {
        return String::new();
    }
    if !is_english() {
        if let Some(zh) = lookup_reverse_zh(raw.trim()) {
            return zh.to_string();
        }
        return raw.to_string();
    }
    if let Some(exact) = lookup_exact(raw) {
        return exact.to_string();
    }
    let trimmed = raw.trim();
    if trimmed != raw {
        if let Some(exact) = lookup_exact(trimmed) {
            return exact.to_string();
        }
    }
    localize_patterns(raw)
}

fn lookup_reverse_zh(s: &str) -> Option<&'static str> {
    let translated = match s.to_ascii_uppercase().as_str() {
        "DAILY" => "每天",
        "WEEKDAYS" | "WEEKDAY" => "工作日",
        "WEEKLY" => "每周",
        "HOURLY" => "每小时",
        "FOUR_HOURS" => "每 4 小时",
        "ONCE" => "单次",
        "APPROVED" => "已批准",
        "PENDING" => "待审批",
        "REVOKED" => "已撤销",
        "RUNNING" => "运行中",
        "STARTING" => "启动中",
        "STOPPED" => "已停止",
        "FAILED" => "已失败",
        "ERROR" => "异常",
        "IDLE" => "空闲",
        "CONNECTED" => "已连接",
        "DISCONNECTED" => "未连接",
        _ => return None,
    };
    Some(translated)
}

fn lookup_exact(s: &str) -> Option<&'static str> {
    let translated = match s {
        // Core Dock & Navigation
        "会话" | "对话" => "Chat",
        "面板" => "Panel",
        "Bot" => "Bot",
        "全部" => "All",
        "项目" => "Projects",
        "定时任务" => "Scheduled",
        "日程" => "Schedule",
        "小程序" => "Mini Apps",
        "插件" => "Plugins",
        "插件市场" => "Plugin Market",
        "额度" => "Quota",
        "宿主机" => "Hosts",
        "总览" => "Overview",
        "工作区" => "Workspaces",
        "AI 绘图" => "AI Drawing",
        "绘图" => "Drawing",
        "实时语音" => "Live Voice",
        "语音" => "Voice",
        "代码沙盒" => "Code Sandbox",
        "沙盒" => "Sandbox",
        "翻译润色" => "Translate & Polish",
        "翻译" => "Translate",
        "网页速览" => "Web Reader",
        "幕僚长" => "Chief of Staff",
        "新对话" | "新建对话" => "New Chat",
        "新对话线程" => "New Thread",
        "独立对话" | "独立会话" => "Standalone",
        "最近会话" | "最近对话" => "Recent",
        "全部对话" => "All Chats",
        "归档" | "已归档" => "Archived",
        "收藏" => "Starred",
        "置顶" => "Pinned",
        "绘画" => "Drawing",
        "深度研究" => "Deep Research",
        "入口" => "Hub",
        "功能" => "Tool",
        "管理项目与代码仓库" => "Manage projects & repositories",
        "多引擎总控与任务派发" => "Multi-engine orchestration & dispatch",
        "定时执行与自动提醒" => "Scheduled runs & reminders",
        "轻工具集合 · 即用即走" => "Lightweight instant utilities",
        "AI 绘图与画板导出" => "AI image studio & canvas export",
        "低延迟双工对话" => "Low-latency duplex voice",
        "片段运行与预览" => "Run & preview code snippets",
        "多源检索报告" => "Multi-source research briefs",

        // Time, Host Transport & Status
        "刚刚" => "Just now",
        "今天" => "Today",
        "昨天" => "Yesterday",
        "前天" => "2 days ago",
        "本周" => "This Week",
        "最近 7 天" => "Last 7 Days",
        "最近 30 天" => "Last 30 Days",
        "更早" => "Earlier",
        "原对话已删除" => "Original chat deleted",
        "已配对" => "Paired",
        "移动端直连" => "Mobile Direct",
        "移动端 API Key 已配置" => "Mobile API Key Configured",
        "未检测 / 点击配置" => "Not detected · Click to configure",
        "父代理" => "Parent Agent",
        "由会话分叉创建" => "Created from forked session",
        "USB 直连" => "USB Direct",
        "SSH 隧道" => "SSH Tunnel",
        "局域网直连" => "LAN Direct",
        "Tailscale 组网" => "Tailscale",
        "Cloudflare 隧道" => "Cloudflare Tunnel",
        "NAT 加密中继" => "Encrypted Relay",
        "秒切就绪" => "Instant Switch",
        "已缓存" => "Cached",
        "当前连接" => "Connected",
        "局域网" => "LAN",
        "隧道" => "Tunnel",
        "中继" => "Relay",
        "进行中" | "执行中" | "运行中" => "Running",
        "思考中" => "Thinking",
        "思考中…" => "Thinking…",
        "正在推理" => "Reasoning",
        "排队中" => "Queued",
        "等待调度" => "Pending Schedule",
        "待审批" => "Pending Approval",
        "待确认" => "Needs Confirmation",
        "待接管" => "Takeover Needed",
        "已完成" => "Completed",
        "已中断" => "Interrupted",
        "已停止" => "Stopped",
        "已失败" | "失败" => "Failed",
        "已取消" => "Cancelled",
        "已拒绝" => "Rejected",
        "已批准" => "Approved",
        "已允许" => "Allowed",
        "已连接" => "Connected",
        "未连接" => "Disconnected",
        "连接中" => "Connecting",
        "连接中…" | "正在连接…" => "Connecting…",
        "正在连接本地守护进程…" => "Connecting to local daemon…",
        "重连中…" => "Reconnecting…",
        "已启用" | "已开启" => "Enabled",
        "已停用" | "未启用" | "未开启" => "Disabled",
        "已安装" => "Installed",
        "未安装" => "Not Installed",
        "未配置" => "Not Configured",
        "已登录" => "Signed In",
        "CLI 已登录" => "CLI Signed In",
        "未登录" => "Not Signed In",
        "按需" => "On-Demand",
        "可用" => "Available",
        "在线" => "Online",
        "离线" => "Offline",
        "空闲" => "Idle",
        "值守中" => "Watching",
        "就绪" | "待命就绪" => "Ready",
        "未就绪" => "Not Ready",
        "已读" => "Seen",
        "上传失败" => "Upload failed",
        "单次已完成" => "One-time run completed",
        "重启中断" => "Interrupted by Restart",

        // Quota & Provider Labels
        "待刷新" => "Pending Refresh",
        "即将重置" => "Resetting soon",
        "实时窗口计量" => "Live Window Meter",
        "实时累计计量" => "Live Usage Meter",
        "正在同步订阅额度" => "Syncing subscription quota",
        "正在同步订阅…" => "Syncing subscriptions…",
        "正在读取本机 CLI 实时额度" => "Reading live local CLI quota",
        "本机 CLI / BYOM 直连" => "Local CLI / BYOM Direct",
        "本机守护进程" => "Local Daemon",
        "已连接 · 本机守护进程" => "Connected · Local Daemon",
        "已配置 API Key" => "API Key Configured",
        "5 小时余量" | "5小时余量" => "5h Remaining",
        "5 小时" | "5小时" => "5h",
        "周余量" => "Weekly Remaining",
        "Gemini 5 小时" => "Gemini 5h",
        "Gemini 周余量" | "Gemini 周" => "Gemini Weekly",
        "Claude/GPT 周余量" | "Claude/GPT 周" => "Claude/GPT Weekly",
        "Opus 周余量" | "Opus 周" => "Opus Weekly",
        "Sonnet 周余量" | "Sonnet 周" => "Sonnet Weekly",
        "免费" => "Free",
        "5 小时窗口" | "5小时窗口" => "5h Window",
        "7 天窗口" | "7天窗口" | "每周窗口" | "周窗口" => "Weekly Window",
        "周" => "Weekly",
        "3P 周" => "3P Weekly",
        "API Key 按需" => "API Key On-Demand",
        "OpenCode 免费" => "OpenCode Free",
        "OpenCode 免费模型 · 按需可用" => "OpenCode free models · On-demand",
        "本地 Claude CLI 已就绪" => "Local Claude CLI ready",
        "本地 Gemini CLI 已就绪" => "Local Gemini CLI ready",
        "Anthropic 按需计量 · 无固定窗口上限" => "Anthropic pay-as-you-go · No fixed window cap",
        "OpenAI 按需计量 · 无固定窗口上限" => "OpenAI pay-as-you-go · No fixed window cap",
        "Gemini 按需计量 · 无固定窗口上限" => "Gemini pay-as-you-go · No fixed window cap",
        "按需计量 · 无固定窗口上限" => "Pay-as-you-go · No fixed window cap",
        "按需计量 · 实时同步" => "Pay-as-you-go · Live sync",
        "按需计量" => "Pay-as-you-go",
        "本地无限制" => "Local unlimited",
        "本地 Ollama" => "Local Ollama",
        "Ollama 本地模型" => "Ollama Local Models",
        "BYOM 自定义" => "Custom BYOM",
        "免费直连" => "Free Direct",
        "API 余额可用" => "API balance available",
        "本机订阅通道" => "Local Subscription",
        "按需通道" => "On-Demand",
        "无固定时间窗上限" => "No fixed window cap",
        "各模型周余量" => "Weekly model quota",
        "多订阅综合均值" => "Combined plan average",
        "未登录订阅" => "Not Signed In",
        "请先登录 CLI 或配置 API Key" => "Sign in via CLI or add an API key",
        "检测中" => "Checking",
        "等待探测" => "Waiting to probe",
        "配置 Key 可用" => "Configure API key",
        "本地" => "Local",
        "宿主环境变量" => "Host Env Variable",
        "旗舰推理" => "Flagship Reasoning",
        "旗舰深度" => "Flagship Deep",
        "主力高速" => "Fast Mainline",
        "全能均衡" => "Balanced",
        "深度思考" => "Deep Thinking",
        "默认主力" => "Default Mainline",
        "支持极速" => "Fast Mode Ready",
        "轻量高速" => "Light & Fast",
        "高性价比" => "Cost-Efficient",
        "Claude 极速输出通道" => "Claude Fast Output Lane",
        "ChatGPT 优先算力通道" => "ChatGPT Priority Compute Lane",

        // Default Plugins (Daemon canonical & client seeds)
        "GitHub 连接器" => "GitHub Connector",
        "Figma 解析" => "Figma Parser",
        "Notion 同步" => "Notion Sync",
        "本地知识库" => "Local Knowledge Base",
        "网页浏览" => "Web Browser",
        "代码执行" => "Code Execution",
        "长期记忆" => "Long-Term Memory",
        "MCP 服务器" => "MCP Server",
        "允许定时触发" => "Scheduled Triggers",
        "关联仓库 PR、Issues 与 CI 状态" => "Link repo PRs, issues, and CI status",
        "提取设计稿组件与颜色令牌" => "Extract design components and color tokens",
        "同步文档与技术规范到工作区" => "Sync docs and tech specs to workspace",
        "检索工作区代码、README 与 MEMORY.md" => "Search workspace code, README, and MEMORY.md",
        "实时抓取文档、发布说明与网页正文" => "Fetch live docs, release notes, and web pages",
        "在宿主机沙盒安全运行测试与验证脚本" => "Run tests and scripts safely in host sandbox",
        "自动维护并同步 MEMORY.md 长期记忆" => "Maintain and sync long-term MEMORY.md",
        "挂载本地或远程 Model Context Protocol 工具" => "Mount local or remote MCP tools",
        "启用 Bot 定时主动汇报与巡检执行" => "Enable scheduled Bot check-ins and reports",
        "读取仓库 Issues、PR 与文件目录" => "Read repo issues, PRs, and files",
        "同步设计稿样式与间距规范" => "Sync design styles & spacing specs",
        "双向关联团队文档与会议纪要" => "Two-way sync for docs & meeting notes",
        "快速检索个人笔记与项目文档" => "Search personal notes & project docs",
        "实时抓取并归纳公开网页内容" => "Fetch & summarize public web pages",
        "允许 AI 在沙盒中运行代码片段" => "Let AI run code snippets in sandbox",
        "跨会话记住偏好与项目约定" => "Remember preferences & project conventions",
        "接入自定义 MCP 工具与数据源" => "Connect custom MCP tools & data sources",
        "允许 Bot 按定时任务自动运行并推送" => "Let Bots run & notify on schedules",
        "文档" => "Docs",
        "知识" => "Knowledge",
        "工具" => "Tools",
        "记忆" => "Memory",
        "扩展" => "Extensions",
        "代码" => "Code",
        "能力" => "Capability",
        "连接" => "Connect",
        "检索" => "Search",

        // Reasoning Efforts
        "无思考" => "No Thinking",
        "极简" => "Minimal",
        "低" => "Low",
        "中" => "Medium",
        "高" => "High",
        "超高" => "Extra High",
        "最高" => "Max",
        "极限" => "Ultra",
        "思考 · 无" => "Thinking · Off",
        "思考 · 极简" => "Thinking · Minimal",
        "思考 · 低" => "Thinking · Low",
        "思考 · 中" => "Thinking · Medium",
        "思考 · 高" => "Thinking · High",
        "思考 · 超高" => "Thinking · Extra High",
        "思考 · 最高" => "Thinking · Max",
        "思考 · 极限" => "Thinking · Ultra",

        // Permissions & Modes
        "只读" | "只读模式" => "Read-Only",
        "只读查看" => "Read-only access",
        "需审批" => "Ask Approval",
        "执行前询问" => "Ask before edits or commands",
        "自动编辑" => "Auto Edit",
        "仅读改文件，不执行命令" => "Edit files automatically; no shell commands",
        "完全访问" => "Full Access",
        "自动执行命令" => "Full file & shell access",
        "计划模式" => "Plan Mode",
        "多 Agent 协同" => "Multi-Agent",
        "并行子代理" => "Parallel Subagent",
        "子代理" => "Subagent",
        "独立 Worktree" => "Isolated Worktree",
        "只读调研" => "Read-Only Research",
        "图像生成" => "Image Generation",
        "交叉审查" => "Cross Review",

        // Approval & Process Steps
        "写入文件" => "Write File",
        "修改文件" => "Modify File",
        "执行命令" => "Run Command",
        "读取文件" => "Read File",
        "搜索代码" => "Search Code",
        "查看目录" => "List Directory",
        "高风险" => "High Risk",
        "中风险" => "Medium Risk",
        "低风险" => "Low Risk",
        "用户拒绝了此操作（或审批超时）" => "Operation rejected by user (or approval timed out)",
        "请登录网页后交还 Bot" => "Sign in on the webpage and hand back to Bot",
        "已在应用内浏览器打开目标页面，请完成登录或验证后点击「继续」。" => {
            "Target page opened in the in-app browser. Complete sign-in or verification, then click \"Continue\"."
        }

        // Bot Presence & Categories
        "正在输入…" => "Typing…",
        "正在思考…" => "Thinking…",
        "正在整理思路…" | "正在梳理思路…" => "Organizing thoughts…",
        "正在推进任务…" => "Working on task…",
        "正在协作执行…" => "Collaborating…",
        "正在与队友协同处理…" => "Collaborating with teammates…",
        "正在查阅代码…" => "Reading code…",
        "正在翻看工作区文件…" => "Reading workspace files…",
        "正在检索相关代码…" => "Searching code…",
        "正在修改代码…" => "Editing code…",
        "正在检查代码变更…" => "Checking git diff…",
        "正在运行命令…" | "正在执行命令…" => "Running command…",
        "正在执行…" => "Executing…",
        "正在运行测试验证…" => "Running tests…",
        "正在构建验证…" => "Building…",
        "正在更新长期记忆…" => "Updating long-term memory…",
        "正在检索技能…" => "Checking skills…",
        "正在调用技能库…" => "Using skills…",
        "正在浏览网页…" => "Browsing webpage…",
        "正在操作浏览器…" => "Operating browser…",
        "正在查资料…" => "Researching…",
        "正在配置定时例程…" => "Configuring schedule…",
        "正在恢复工作区快照…" => "Restoring snapshot…",
        "正在生成配图…" => "Generating image…",
        "正在调用扩展工具…" => "Running extension tool…",
        "正在读取本机信息…" => "Reading local info…",
        "正在汇集全员团队情报…" => "Gathering team intelligence…",
        "正在调整主动脉搏…" => "Adjusting proactive pulse…",
        "已就绪 · 等待下次检查" => "Ready · awaiting next check",
        "静默：侦察结果格式无法解析" => "Silent: scout output unparseable",
        "静默：暂无高价值话题" => "Silent: no high-value topic yet",
        "全局雷达" => "Radar",
        "记忆回响" => "Follow-up",
        "灵感火花" => "Discovery",
        "读取网页正文" => "Read webpage",
        "已拒绝该操作，正在继续…" => "Operation rejected, continuing…",
        "等待你确认" => "Awaiting approval",
        "等待你选择" => "Awaiting your choice",
        "等待你接管" => "Awaiting takeover",
        "架构师" => "Architect",
        "PR 审查官" => "PR Reviewer",
        "全栈工程师" => "Full-Stack Dev",
        "星标助手" => "Starred",
        "研发专家" => "Engineering",
        "每天 09:30 晨间简报" => "Daily 09:30 Morning Brief",
        "每天 18:00 日终总结" => "Daily 18:00 EOD Summary",
        "每 4 小时健康巡检" => "Every 4h Health Check",
        "工作日 09:30 晨间拆解" => "Weekdays 09:30 Standup",
        "专职助手" => "Specialist Bot",
        "效率" => "Productivity",
        "开发" => "Development",
        "设计" => "Design",
        "研发" => "Engineering",
        "运维" => "DevOps",
        "分析" => "Analytics",
        "创作" => "Creative",
        "搜索" => "Search",
        "知识库" => "Knowledge",
        "自动化" => "Automation",
        "协作" => "Collaboration",
        "默认分组" => "Default",
        "全部项目" => "All Projects",
        "全部频道" => "All Channels",
        "每天" => "Daily",
        "每周" => "Weekly",
        "工作日" => "Weekdays",
        "每小时" => "Hourly",
        "每 4 小时" | "每4小时" => "Every 4h",
        "单次" | "一次性" => "Once",
        "DAILY" => "Daily",
        "WEEKLY" => "Weekly",
        "WEEKDAYS" => "Weekdays",
        "HOURLY" => "Hourly",
        "FOUR_HOURS" => "Every 4h",
        "ONCE" => "Once",
        "APPROVED" => "Approved",
        "PENDING" => "Pending",
        "REVOKED" => "Revoked",
        "running" | "RUNNING" => "Running",
        "starting" | "STARTING" => "Starting",
        "stopped" | "STOPPED" => "Stopped",
        "error" | "ERROR" => "Error",
        "中继节点" => "Relay Node",
        "压缩上下文" => "Compact Context",
        "分叉对话" => "Fork Conversation",
        "清空消息" => "Clear Messages",
        "Fast 模式" => "Fast Mode",
        "全局搜索" => "Global Search",
        _ => return None,
    };
    Some(translated)
}

fn parse_single_number_suffix<'a>(s: &'a str, suffix: &str) -> Option<&'a str> {
    let head = s.trim().strip_suffix(suffix)?.trim();
    if !head.is_empty() && head.bytes().all(|b| b.is_ascii_digit()) {
        Some(head)
    } else {
        None
    }
}

fn parse_two_numbers<'a>(s: &'a str, mid: &str, suffix: &str) -> Option<(&'a str, &'a str)> {
    let body = s.trim().strip_suffix(suffix)?;
    let (left, right) = body.split_once(mid)?;
    let a = left.trim();
    let b = right.trim();
    if !a.is_empty()
        && !b.is_empty()
        && a.bytes().all(|b| b.is_ascii_digit())
        && b.bytes().all(|b| b.is_ascii_digit())
    {
        Some((a, b))
    } else {
        None
    }
}

fn localize_patterns(raw: &str) -> String {
    let trimmed = raw.trim();

    if let Some(n) = parse_single_number_suffix(trimmed, "分钟后重置") {
        return format!("Resets in {n}m");
    }
    if let Some(n) = parse_single_number_suffix(trimmed, "小时后重置") {
        return format!("Resets in {n}h");
    }
    if let Some((h, m)) = parse_two_numbers(trimmed, "小时", "分钟后重置")
        .or_else(|| parse_two_numbers(trimmed, "小时", "分后重置"))
    {
        return format!("Resets in {h}h {m}m");
    }
    if let Some(n) = parse_single_number_suffix(trimmed, "天后重置") {
        return format!("Resets in {n}d");
    }
    if let Some((d, h)) = parse_two_numbers(trimmed, "天", "小时后重置") {
        return format!("Resets in {d}d {h}h");
    }
    if let Some(n) = parse_single_number_suffix(trimmed, "分钟前") {
        return format!("{n}m ago");
    }
    if let Some(n) = parse_single_number_suffix(trimmed, "小时前") {
        return format!("{n}h ago");
    }
    if let Some(n) = parse_single_number_suffix(trimmed, "天前") {
        return format!("{n}d ago");
    }
    if let Some(rest) = trimmed.strip_prefix("OpenCode 免费按需 · 输入 ") {
        if let Some((in_v, out_v)) = rest.split_once(" / 输出 ") {
            return format!("OpenCode Free · In {} / Out {}", in_v.trim(), out_v.trim());
        }
    }
    if let Some(inner) = trimmed.strip_prefix("Ollama (").and_then(|s| s.strip_suffix(")")) {
        if let Some(n) = parse_single_number_suffix(inner, "个本地模型") {
            let suffix = if n == "1" { "" } else { "s" };
            return format!("Ollama ({n} local model{suffix})");
        }
    }
    if let Some(n) = parse_single_number_suffix(trimmed, "个订阅") {
        let suffix = if n == "1" { "" } else { "s" };
        return format!("{n} plan{suffix}");
    }
    if let Some(n) = parse_single_number_suffix(trimmed, "位队友正在思考…") {
        return format!("{n} bots thinking…");
    }
    if let Some(body) = trimmed.strip_prefix("已消耗 ").and_then(|s| s.strip_suffix(" thought tokens")) {
        let n = body.trim();
        if !n.is_empty() && n.bytes().all(|b| b.is_ascii_digit()) {
            return format!("Used {n} thought tokens");
        }
    }
    if let Some(n) = parse_single_number_suffix(trimmed, "步") {
        let suffix = if n == "1" { "" } else { "s" };
        return format!("{n} step{suffix}");
    }
    if let Some(amount) = trimmed.strip_prefix("账户余额 ") {
        return format!("Balance {}", amount.trim());
    }
    if let Some(mid) = trimmed.strip_prefix("明天 ").and_then(|s| s.strip_suffix(" 重置")) {
        return format!("Resets tomorrow {}", mid.trim());
    }
    if let Some(mid) = trimmed.strip_prefix("今天 ").and_then(|s| s.strip_suffix(" 重置")) {
        return format!("Resets today {}", mid.trim());
    }
    if let Some(rest) = trimmed.strip_prefix("调用工具 · ") {
        return format!("Tool · {rest}");
    }
    if let Some(rest) = trimmed.strip_prefix("内置工具 · ") {
        return format!("Built-in Tool · {rest}");
    }
    if let Some(rest) = trimmed.strip_prefix("已阻止重复调用 · ") {
        return format!("Blocked duplicate call · {rest}");
    }
    if let Some(rest) = trimmed.strip_prefix("多阶段编排 · ") {
        return format!("Workflow · {rest}");
    }
    if let Some(who) = trimmed.strip_prefix("正在协作 · ").and_then(|s| s.strip_suffix(" 推进中…")) {
        let w = who.trim();
        let mapped = lookup_exact(w).unwrap_or(w);
        return format!("Collaborating · {mapped} working…");
    }
    if let Some(who) = trimmed.strip_suffix(" 正在输入…") {
        let w = who.trim();
        if !w.is_empty() {
            let mapped = lookup_exact(w).unwrap_or(w);
            return format!("{mapped} is typing…");
        }
    }
    if let Some(who_raw) = trimmed.strip_suffix(" 正在思考…") {
        let w = who_raw.trim();
        if !w.is_empty() {
            let mapped: Vec<&str> = w
                .split('、')
                .map(|p| {
                    let pt = p.trim();
                    lookup_exact(pt).unwrap_or(pt)
                })
                .collect();
            let joined = mapped.join(", ");
            return if w.contains('、') {
                format!("{joined} thinking…")
            } else {
                format!("{joined} is thinking…")
            };
        }
    }
    if let Some(who) = trimmed.strip_suffix(" 已读") {
        let w = who.trim();
        if !w.is_empty() {
            let mapped = lookup_exact(w).unwrap_or(w);
            return format!("{mapped} seen");
        }
    }
    if let Some(hint) = trimmed.strip_prefix("正在修改 ").and_then(|s| s.strip_suffix("…")) {
        return format!("Editing {}…", hint.trim());
    }
    if let Some(hint) = trimmed.strip_prefix("正在翻看 ").and_then(|s| s.strip_suffix("…")) {
        return format!("Reading {}…", hint.trim());
    }
    if let Some(hint) = trimmed.strip_prefix("正在处理 ").and_then(|s| s.strip_suffix("…")) {
        return format!("Working on {}…", hint.trim());
    }

    if trimmed.contains("余 ") && trimmed.contains('%') {
        let mut s = trimmed
            .replace("Gemini 周余 ", "Gemini Weekly ")
            .replace("Claude/GPT 周余 ", "Claude/GPT Weekly ")
            .replace("Gemini 5h 余 ", "Gemini 5h ")
            .replace("周余 ", "Weekly ")
            .replace("5h 余 ", "5h ")
            .replace(" 余 ", " ");
        // Localize any parenthesized countdowns like "(3 小时 3 分后重置)"
        let mut out = String::with_capacity(s.len());
        let mut rest = s.as_str();
        while let Some(open) = rest.find('(') {
            out.push_str(&rest[..open]);
            let after_open = &rest[open + 1..];
            if let Some(close) = after_open.find(')') {
                let inner = &after_open[..close];
                out.push('(');
                out.push_str(&localize_dynamic(inner));
                out.push(')');
                rest = &after_open[close + 1..];
            } else {
                out.push('(');
                rest = after_open;
            }
        }
        out.push_str(rest);
        s = out;
        if s != trimmed {
            return s;
        }
    }

    if let Some(rest) = trimmed.strip_prefix("已拦截：") {
        return format!("Blocked: {rest}");
    }
    if let Some(rest) = trimmed.strip_prefix("沙盒执行 · ") {
        return format!("Sandbox · {rest}");
    }
    if let Some(tail) = trimmed.strip_prefix("思考 · ") {
        let mapped = lookup_exact(tail).unwrap_or(tail);
        return format!("Thinking · {mapped}");
    }
    if let Some(rest) = trimmed.strip_prefix("需先登录 ") {
        return format!("Sign in to {rest}");
    }
    if let Some(tail) = trimmed.strip_prefix("已连接 · ") {
        let mapped = lookup_exact(tail).unwrap_or(tail);
        return format!("Connected · {mapped}");
    }
    if let Some(tail) = trimmed.strip_prefix("连接中 · ") {
        let mapped = lookup_exact(tail).unwrap_or(tail);
        return format!("Connecting · {mapped}");
    }
    if let Some(tail) = trimmed.strip_prefix("分离自 · ") {
        let mapped = lookup_exact(tail).unwrap_or(tail);
        return format!("Detached from · {mapped}");
    }
    if let Some(tail) = trimmed.strip_prefix("分叉自 ") {
        let mapped = lookup_exact(tail).unwrap_or(tail);
        return format!("Forked from {mapped}");
    }
    if let Some(rest) = trimmed.strip_prefix("项目快捷入口 · ") {
        return format!("Project shortcut · {rest}");
    }
    if let Some(head) = trimmed.strip_suffix(" · 分叉") {
        return format!("{head} · Fork");
    }

    if trimmed.contains(" · ") {
        let mut changed = false;
        let parts: Vec<&str> = trimmed
            .split(" · ")
            .map(|part| {
                let pt = part.trim();
                if let Some(tr) = lookup_exact(pt) {
                    changed = true;
                    tr
                } else {
                    part
                }
            })
            .collect();
        if changed {
            return parts.join(" · ");
        }
    }

    raw.to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn locale_detection_handles_zh_en_posix_and_empty() {
        assert!(!locale_is_english(""));
        assert!(!locale_is_english("   "));
        assert!(!locale_is_english("C"));
        assert!(!locale_is_english("c"));
        assert!(!locale_is_english("POSIX"));
        assert!(!locale_is_english("posix.UTF-8"));
        assert!(!locale_is_english("zh_CN.UTF-8"));
        assert!(!locale_is_english("zh-Hans-CN"));
        assert!(!locale_is_english("ZH_TW"));
        assert!(locale_is_english("en_US.UTF-8"));
        assert!(locale_is_english("en_GB"));
        assert!(locale_is_english("fr_FR.UTF-8"));
    }

    #[test]
    fn resolve_is_english_respects_override_and_system() {
        assert!(!resolve_is_english(AppLanguage::ZH_CN, true));
        assert!(!resolve_is_english(AppLanguage::ZH_CN, false));
        assert!(resolve_is_english(AppLanguage::EN, true));
        assert!(resolve_is_english(AppLanguage::EN, false));
        assert!(resolve_is_english(AppLanguage::SYSTEM, true));
        assert!(!resolve_is_english(AppLanguage::SYSTEM, false));
    }

    #[test]
    fn global_toggle_and_t_helper() {
        let _guard = TEST_I18N_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        set_english(false);
        assert!(!is_english());
        assert_eq!(t("对话", "Chat"), "对话");

        set_english(true);
        assert!(is_english());
        assert_eq!(t("对话", "Chat"), "Chat");

        sync_from_pref(AppLanguage::ZH_CN);
        assert!(!is_english());
    }

    #[test]
    fn localize_dynamic_translates_exact_and_patterns_in_english_only() {
        let _guard = TEST_I18N_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        set_english(false);
        assert_eq!(localize_dynamic("进行中"), "进行中");
        assert_eq!(localize_dynamic("15 分钟后重置"), "15 分钟后重置");

        set_english(true);
        assert_eq!(localize_dynamic("会话"), "Chat");
        assert_eq!(localize_dynamic("面板"), "Panel");
        assert_eq!(localize_dynamic("进行中"), "Running");
        assert_eq!(localize_dynamic("刚刚"), "Just now");
        assert_eq!(localize_dynamic("今天"), "Today");
        assert_eq!(localize_dynamic("昨天"), "Yesterday");
        assert_eq!(localize_dynamic("已完成"), "Completed");
        assert_eq!(localize_dynamic("已中断"), "Interrupted");
        assert_eq!(localize_dynamic("排队中"), "Queued");
        assert_eq!(localize_dynamic("执行中"), "Running");
        assert_eq!(localize_dynamic("已失败"), "Failed");
        assert_eq!(localize_dynamic("旗舰推理"), "Flagship Reasoning");
        assert_eq!(localize_dynamic("待刷新"), "Pending Refresh");
        assert_eq!(localize_dynamic("即将重置"), "Resetting soon");

        // Dynamic numeric patterns
        assert_eq!(localize_dynamic("15 分钟后重置"), "Resets in 15m");
        assert_eq!(localize_dynamic("3 小时后重置"), "Resets in 3h");
        assert_eq!(localize_dynamic("2 小时 30 分后重置"), "Resets in 2h 30m");
        assert_eq!(localize_dynamic("2 小时 30 分钟后重置"), "Resets in 2h 30m");
        assert_eq!(localize_dynamic("4 天后重置"), "Resets in 4d");
        assert_eq!(localize_dynamic("1 天 6 小时后重置"), "Resets in 1d 6h");
        assert_eq!(localize_dynamic("5 分钟前"), "5m ago");
        assert_eq!(localize_dynamic("2 小时前"), "2h ago");
        assert_eq!(localize_dynamic("3 天前"), "3d ago");

        // Prefixes & compound labels
        assert_eq!(localize_dynamic("已拦截：rm -rf /"), "Blocked: rm -rf /");
        assert_eq!(localize_dynamic("沙盒执行 · python"), "Sandbox · python");
        assert_eq!(localize_dynamic("思考 · 高"), "Thinking · High");
        assert_eq!(localize_dynamic("需先登录 Claude"), "Sign in to Claude");
        assert_eq!(
            localize_dynamic("已连接 · 本机守护进程"),
            "Connected · Local Daemon"
        );
        assert_eq!(
            localize_dynamic("Gemini 3 Pro · 旗舰推理"),
            "Gemini 3 Pro · Flagship Reasoning"
        );

        // Host transport, quota windows, usage notes, panel cards, daemon plugins & bot presence
        assert_eq!(localize_dynamic("1ms · USB 直连"), "1ms · USB Direct");
        assert_eq!(localize_dynamic("连接中 · SSH 隧道"), "Connecting · SSH Tunnel");
        assert_eq!(localize_dynamic("秒切就绪 · 1ms"), "Instant Switch · 1ms");
        assert_eq!(localize_dynamic("5 小时余量"), "5h Remaining");
        assert_eq!(localize_dynamic("周余量"), "Weekly Remaining");
        assert_eq!(localize_dynamic("Gemini 5 小时"), "Gemini 5h");
        assert_eq!(localize_dynamic("Gemini 周余量"), "Gemini Weekly");
        assert_eq!(localize_dynamic("Claude/GPT 周余量"), "Claude/GPT Weekly");
        assert_eq!(localize_dynamic("OpenCode 免费"), "OpenCode Free");
        assert_eq!(
            localize_dynamic("OpenCode 免费按需 · 输入 225.2K / 输出 1.7K"),
            "OpenCode Free · In 225.2K / Out 1.7K"
        );
        assert_eq!(localize_dynamic("API Key 按需"), "API Key On-Demand");
        assert_eq!(localize_dynamic("账户余额 $42.80"), "Balance $42.80");
        assert_eq!(
            localize_dynamic("Ollama (3 个本地模型)"),
            "Ollama (3 local models)"
        );
        assert_eq!(
            localize_dynamic("5h 余 99% (3 小时 3 分后重置) · 周余 98%"),
            "5h 99% (Resets in 3h 3m) · Weekly 98%"
        );
        assert_eq!(
            localize_dynamic("正在汇集全员团队情报…"),
            "Gathering team intelligence…"
        );
        assert_eq!(
            localize_dynamic("正在调整主动脉搏…"),
            "Adjusting proactive pulse…"
        );
        assert_eq!(
            localize_dynamic("已就绪 · 等待下次检查"),
            "Ready · awaiting next check"
        );
        assert_eq!(
            localize_dynamic("静默：侦察结果格式无法解析"),
            "Silent: scout output unparseable"
        );
        assert_eq!(localize_dynamic("灵感火花"), "Discovery");
        assert_eq!(
            localize_dynamic("读取网页正文"),
            "Read webpage"
        );
        assert_eq!(
            localize_dynamic("内置工具 · read_file"),
            "Built-in Tool · read_file"
        );
        assert_eq!(
            localize_dynamic("已阻止重复调用 · run_shell"),
            "Blocked duplicate call · run_shell"
        );
        assert_eq!(localize_dynamic("自动编辑"), "Auto Edit");
        assert_eq!(localize_dynamic("完全访问"), "Full Access");
        assert_eq!(localize_dynamic("GitHub 连接器"), "GitHub Connector");
        assert_eq!(
            localize_dynamic("关联仓库 PR、Issues 与 CI 状态"),
            "Link repo PRs, issues, and CI status"
        );
        assert_eq!(
            localize_dynamic("挂载本地或远程 Model Context Protocol 工具"),
            "Mount local or remote MCP tools"
        );
        assert_eq!(localize_dynamic("MacBook Pro · 就绪"), "MacBook Pro · Ready");
        assert_eq!(localize_dynamic("3 位队友正在思考…"), "3 bots thinking…");
        assert_eq!(
            localize_dynamic("Architect、Chief of Staff 正在思考…"),
            "Architect, Chief of Staff thinking…"
        );
        assert_eq!(localize_dynamic("Architect 正在输入…"), "Architect is typing…");
        assert_eq!(
            localize_dynamic("Architect 正在思考…"),
            "Architect is thinking…"
        );

        // User-authored text stays untouched
        assert_eq!(
            localize_dynamic("帮我重构一下数据库查询"),
            "帮我重构一下数据库查询"
        );

        set_english(false);
    }
}
