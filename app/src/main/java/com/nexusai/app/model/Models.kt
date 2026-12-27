package com.nexusai.app.model

import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.NotificationTextSanitizer
import com.nexusai.app.core.ResolvedLanguage
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

enum class DockItemKind {
    CORE_CHAT,
    CORE_BOT,
    CORE_PANEL,
    PINNED_FEATURE,
    PINNED_PROJECT,
}

data class DockBarItem(
    val id: String,
    val title: String,
    val icon: AppIcon,
    val kind: DockItemKind,
    val accentColor: Int,
    val targetId: String = "",
    val badgeCount: Int = 0,
) {
    val isCore: Boolean
        get() = kind == DockItemKind.CORE_CHAT || kind == DockItemKind.CORE_BOT || kind == DockItemKind.CORE_PANEL
}

enum class BotSubTab {
    MESSAGES,
    CONTACTS,
}

enum class BotOverlayForm {
    CREATE_BOT,
    CREATE_GROUP,
}

enum class BotRoleKind(
    private val labelZh: String,
    private val labelEn: String,
    private val badgeZh: String,
    private val badgeEn: String,
    private val hintZh: String,
    private val hintEn: String,
) {
    SPECIALIST(
        "专职队友", "Specialist",
        "专职", "Spec",
        "绑定单台宿主机与引擎 CLI，专注单一职责或协同配合",
        "Bound to a single host & CLI engine for focused tasks or teamwork",
    ),
    DISPATCHER(
        "幕僚长", "Chief of Staff",
        "总控", "Chief",
        "将复杂目标自动拆解为可见工单，派发本机多引擎协同交付",
        "Breaks complex goals into visible tickets and dispatches multiple engines",
    );

    val label: String get() = L(labelZh, labelEn)
    val badge: String get() = L(badgeZh, badgeEn)
    val hint: String get() = L(hintZh, hintEn)
}

enum class BotRunState(
    val code: Int,
    private val labelZh: String,
    private val labelEn: String,
) {
    IDLE(0, "空闲", "Idle"),
    SCHEDULED_WATCH(1, "值守中", "Watching"),
    RUNNING(2, "执行中", "Running"),
    QUESTION_PENDING(3, "待回答", "Question"),
    APPROVAL_PAUSED(4, "待批准", "Approval"),
    TAKEOVER_REQUIRED(5, "需接管", "Takeover");

    val canStop: Boolean get() = this == RUNNING || this == APPROVAL_PAUSED

    val label: String get() = L(labelZh, labelEn)
}

enum class BotListFilter(private val labelZh: String, private val labelEn: String) {
    ALL("最新", "Recent"),
    BY_HOST("主机", "Host"),
    ACTION_NEEDED("待办", "Action"),
    GROUPS("群组", "Groups");

    val label: String get() = L(labelZh, labelEn)
}

enum class BotConvKind {
    DIRECT,
    DISPATCHER,
    GROUP,
}

enum class GroupDiscussionMode(
    private val labelZh: String,
    private val labelEn: String,
    private val shortLabelZh: String,
    private val shortLabelEn: String,
    private val descZh: String,
    private val descEn: String,
) {
    MENTION_ONLY(
        "指定回应", "Mention Only",
        "指定", "Mention",
        "仅被 @ 或点选的队友回应，不点名仅记录消息",
        "Only @mentioned or selected teammates respond",
    ),
    PARALLEL(
        "并行会诊", "Parallel",
        "并行", "Parallel",
        "全员各自独立输出视角方案，适合同题横向对比",
        "Everyone responds independently for side-by-side comparison",
    ),
    ROUNDTABLE(
        "圆桌轮流", "Roundtable",
        "圆桌", "Roundtable",
        "按顺序接力讨论并引用前序结论，持续推进共识",
        "Take turns building on earlier conclusions toward consensus",
    ),
    BLIND_REVIEW(
        "独立盲评", "Blind Review",
        "盲评", "Blind",
        "首轮各自独立审阅互不可见，完成后再交叉复核",
        "Independent first pass hidden from peers, then cross-review",
    );

    val label: String get() = L(labelZh, labelEn)
    val shortLabel: String get() = L(shortLabelZh, shortLabelEn)
    val description: String get() = L(descZh, descEn)
}

enum class BotDeliveryStatus(private val labelZh: String, private val labelEn: String) {
    SENDING("发送中", "Sending"),
    SENT("已送达", "Sent"),
    READ("已读", "Read"),
    QUEUED("排队中", "Queued"),
    REPLYING("回复中", "Replying"),
    REPLIED("已回复", "Replied"),
    INTERRUPTED("已中断", "Interrupted"),
    FAILED("失败", "Failed");

    val label: String get() = L(labelZh, labelEn)
}

enum class BotReplyRhythm(
    private val labelZh: String,
    private val labelEn: String,
    private val hintZh: String,
    private val hintEn: String,
) {
    EFFICIENT(
        "高效直出", "Efficient",
        "依赖实时在场状态与轻量表情反馈，正文直截了当给出结果",
        "Rely on live presence & light reactions for direct, concise replies",
    ),
    NATURAL(
        "自然队友", "Natural Teammate",
        "复杂任务先给一句自然短承接，段落更轻盈，贴近真人队友沟通节奏",
        "Start complex tasks with a brief acknowledgment and conversational paragraphs",
    );

    val label: String get() = L(labelZh, labelEn)
    val hint: String get() = L(hintZh, hintEn)
}

data class BotBubbleReaction(
    val emoji: String,
    val actorId: String,
    val isFromUser: Boolean,
    val createdAtMs: Long = System.currentTimeMillis(),
)

enum class ApprovalDecision {
    PENDING,
    APPROVED,
    REJECTED,
}

enum class BotTicketStatus(private val labelZh: String, private val labelEn: String) {
    QUEUED("排队", "Queued"),
    RUNNING("进行中", "Running"),
    WAITING_ACCEPTANCE("待验收", "Pending Review"),
    DONE("已完成", "Done"),
    FAILED("已失败", "Failed");

    val label: String get() = L(labelZh, labelEn)
}

data class ProcessStepArg(
    val key: String,
    val value: String,
)

data class BotProcessStep(
    val title: String,
    val command: String,
    val durationLabel: String,
    val outputLog: String,
    val isWarning: Boolean = false,
    val uid: String = "",
    val status: String = "",
    val toolKind: String = "",
    val toolName: String = "",
    val target: String = "",
    val argsSummary: List<ProcessStepArg> = emptyList(),
    val startedAtMs: Long = 0L,
    val durationMs: Long = 0L,
    val afterTextOffset: Int? = null,
)

data class BotApprovalCard(
    val id: String,
    val title: String,
    val hostName: String,
    val commandPreview: String,
    val riskLabel: String,
    var decision: ApprovalDecision = ApprovalDecision.PENDING,
)

data class BotQuestionCard(
    val id: String,
    val question: String,
    val options: List<String>,
    var selectedOption: String? = null,
)

data class BotDiffFile(
    val path: String,
    val additions: Int,
    val deletions: Int,
    val diffSnippet: String,
)

data class BotRunDiffCard(
    val summary: String,
    val files: List<BotDiffFile>,
)

data class BotTakeoverCard(
    val id: String,
    val title: String,
    val hostName: String,
    val detail: String,
    var isResolved: Boolean = false,
    val kind: String = "",
    val sessionId: String = "",
    val pageUrl: String = "",
    val pageTitle: String = "",
    val viewportMode: String = "MOBILE",
    val viewportWidth: Int = 390,
    val viewportHeight: Int = 760,
    val previewBase64: String = "",
) {
    val isBrowserTakeover: Boolean
        get() = kind.equals("BROWSER", ignoreCase = true) ||
            sessionId.isNotBlank() ||
            pageUrl.isNotBlank() ||
            previewBase64.isNotBlank()
}

data class BotQueuedPrompt(
    val id: String,
    var text: String,
    val createdAt: String,
    val isLockedDispatched: Boolean = false,
    val bubbleId: String? = null,
    val topicId: String? = null,
    val sideChatId: String? = null,
    val attachments: List<ComposerAttachment> = emptyList(),
    val replyQuote: BotReplyQuote? = null,
)

data class BotTicketItem(
    val id: String,
    val title: String,
    val engineName: String,
    var status: BotTicketStatus,
    val summary: String,
)

data class BotGroupTopic(
    val id: String,
    var title: String,
    val messages: MutableList<BotChatBubble>,
    var draftText: String = "",
    var hasUnread: Boolean = false,
)

data class BotSideChat(
    val id: String,
    var title: String,
    val messages: MutableList<BotChatBubble>,
    var draftText: String = "",
    var soulPrompt: String = "",
    var hasUnread: Boolean = false,
)

enum class MiniProgramScheme(
    private val labelZh: String,
    private val labelEn: String,
    private val descZh: String,
    private val descEn: String,
) {
    DUAL_ACTIVE("双入口", "Dual Entry", "Bot 消息下拉与面板小程序卡片均可唤起", "Launch from both Bot pull-down shelf and Panel cards"),
    SCHEME_1_BOT_PULL("Bot 下拉", "Bot Pull-Down", "在 Bot 消息页下拉唤出小程序，面板保持极简", "Open mini-apps via Bot pull-down; keep Panel minimal"),
    SCHEME_2_PANEL_FIXED("面板常驻", "Panel Pinned", "面板小程序卡片常驻，关闭 Bot 下拉入口", "Pin mini-apps in Panel; disable Bot pull-down"),
    ;

    val label: String get() = L(labelZh, labelEn)
    val description: String get() = L(descZh, descEn)
}

enum class ReasoningEffort(
    val levelIndex: Int,
    private val labelZh: String,
    private val labelEn: String,
    private val hintZh: String,
    private val hintEn: String,
) {
    NONE(0, "无思考", "Off", "关闭扩展思考，直出即时响应", "Skip extended thinking for instant answers"),
    MINIMAL(1, "极简", "Minimal", "极轻量思考预算，优先毫秒级首字延迟", "Minimal budget prioritizing fastest first token"),
    LOW(2, "低", "Low", "轻量思考链，适合日常问答与快速修改", "Light reasoning for quick Q&A and small edits"),
    MEDIUM(3, "中", "Medium", "均衡思考深度，兼顾响应速度与推理质量", "Balanced speed and reasoning quality"),
    HIGH(4, "高", "High", "深度多步思考，适合复杂工程分析与调试", "Deep multi-step reasoning for complex engineering"),
    XHIGH(5, "超高", "Extra High", "超深推理预算，系统级架构推演与多步长程验证", "Extra-deep reasoning for system architecture & verification"),
    MAX(6, "最高", "Max", "最大思考预算，全面审查复杂依赖与并发路径", "Maximum budget for complex dependencies & concurrency"),
    ULTRA(7, "极限", "Ultra", "突破常规限制的极致思考预算，全力攻克高难度推理", "Extreme thinking budget for the toughest problems");

    val label: String get() = L(labelZh, labelEn)
    val hint: String get() = L(hintZh, hintEn)

    fun labelForProvider(provider: String): String = label
}

enum class ModelPermission(
    private val labelZh: String,
    private val labelEn: String,
    private val shortLabelZh: String,
    private val shortLabelEn: String,
    private val hintZh: String,
    private val hintEn: String,
) {
    READ_ONLY("只读", "Read-Only", "只读", "Read", "仅阅读，不改文件或执行命令", "Read only; no edits or shell"),
    APPROVAL("需审批", "Ask Approval", "审批", "Ask", "改文件或执行命令前先确认", "Ask before editing files or running shell"),
    AUTO_EDIT("自动编辑", "Auto Edit", "自动", "Auto", "仅读改文件，不执行命令", "Edit files only; no shell"),
    FULL_ACCESS("完全访问", "Full Access", "完全", "Full", "允许读写文件与执行命令", "Allow file edits and shell commands");

    val label: String get() = L(labelZh, labelEn)
    val shortLabel: String get() = L(shortLabelZh, shortLabelEn)
    val hint: String get() = L(hintZh, hintEn)
}

data class SessionModelConfig(
    val providerName: String,
    val modelName: String,
    val reasoningEffort: ReasoningEffort,
    val permission: ModelPermission = ModelPermission.AUTO_EDIT,
    val fastMode: Boolean = false,
    val planMode: Boolean = false,
    val multiAgentMode: Boolean = false,
)

data class ModelOption(
    val provider: String,
    val name: String,
    val tag: String,
    val contextWindowTokens: Int = 200_000,
    val supportedEfforts: List<ReasoningEffort> = listOf(
        ReasoningEffort.LOW,
        ReasoningEffort.MEDIUM,
        ReasoningEffort.HIGH,
    ),
    val defaultEffort: ReasoningEffort = ReasoningEffort.HIGH,
    val supportsFastMode: Boolean = false,
    val fastModeHint: String = "",
    val slug: String? = null,
) {
    fun sanitized(preserveExplicitEmpty: Boolean = true): ModelOption {
        val cleaned = supportedEfforts
            .distinct()
            .sortedBy { it.levelIndex }
        if (cleaned.isEmpty()) {
            if (preserveExplicitEmpty && !isLegacyAgyPoisonedTunableModel(provider, slug, name)) {
                return copy(
                    supportedEfforts = emptyList(),
                    defaultEffort = ReasoningEffort.NONE,
                )
            }
            val (fbEfforts, fbDef) = fallbackSupportedEfforts(provider, slug, name)
            if (fbEfforts.isEmpty()) {
                return copy(
                    supportedEfforts = emptyList(),
                    defaultEffort = ReasoningEffort.NONE,
                )
            }
            val resolvedDefault = when {
                defaultEffort in fbEfforts -> defaultEffort
                fbDef in fbEfforts -> fbDef
                else -> fbEfforts.last()
            }
            return copy(
                supportedEfforts = fbEfforts,
                defaultEffort = resolvedDefault,
            )
        }
        val (_, fbDef) = fallbackSupportedEfforts(provider, slug, name)
        val resolvedDefault = when {
            defaultEffort in cleaned -> defaultEffort
            fbDef in cleaned -> fbDef
            else -> cleaned.last()
        }
        return copy(
            supportedEfforts = cleaned,
            defaultEffort = resolvedDefault,
        )
    }

    companion object {
        fun isLegacyAgyPoisonedTunableModel(provider: String, slug: String?, name: String): Boolean {
            if (!provider.trim().equals("Antigravity", ignoreCase = true)) return false
            return !hasDefaultNoEffortFallback(provider, slug, name)
        }

        fun hasDefaultNoEffortFallback(provider: String, slug: String?, name: String): Boolean {
            val ls = slug?.trim()?.lowercase().orEmpty()
            val ln = name.trim().lowercase()
            if ("orchestrator" in ls || "orchestrator" in ln) return true
            if ("gpt-oss-120b" in ls || "gpt-oss 120b" in ln) return true
            if (provider.equals("Claude", ignoreCase = true) &&
                ("haiku-4-5" in ls || "haiku-4.5" in ls || ln == "claude haiku 4.5")
            ) {
                return true
            }
            return false
        }

        fun fallbackSupportedEfforts(
            provider: String,
            slug: String?,
            name: String,
        ): Pair<List<ReasoningEffort>, ReasoningEffort> {
            if (hasDefaultNoEffortFallback(provider, slug, name)) {
                return emptyList<ReasoningEffort>() to ReasoningEffort.NONE
            }
            val ls = slug?.trim()?.lowercase().orEmpty()
            val ln = name.trim().lowercase()
            fun has(sub: String): Boolean = sub in ls || sub in ln
            return when (provider.trim()) {
                "Antigravity" -> when {
                    has("neon") -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH) to ReasoningEffort.HIGH
                    has("hydrogen") -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH) to ReasoningEffort.MEDIUM
                    has("3.1-flash") || has("3.1 flash") -> listOf(ReasoningEffort.NONE, ReasoningEffort.MINIMAL, ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH) to ReasoningEffort.LOW
                    has("flash") || has("claude") || has("opus") || has("sonnet") -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH) to ReasoningEffort.MEDIUM
                    else -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH) to ReasoningEffort.HIGH
                }
                "Claude" -> when {
                    has("opus-5") || has("opus 5") || has("fable") -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH, ReasoningEffort.MAX) to ReasoningEffort.MEDIUM
                    has("sonnet-5") || has("sonnet 5") || has("haiku-5") || has("haiku 5") || has("4-7") || has("4.7") || has("4-8") || has("4.8") -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH, ReasoningEffort.MAX) to ReasoningEffort.HIGH
                    has("sonnet-4-6") || has("sonnet 4.6") -> listOf(ReasoningEffort.NONE, ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.MAX) to ReasoningEffort.HIGH
                    has("4.6 sonnet") -> listOf(ReasoningEffort.NONE, ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH) to ReasoningEffort.MEDIUM
                    has("4.5 haiku") -> listOf(ReasoningEffort.NONE, ReasoningEffort.LOW, ReasoningEffort.MEDIUM) to ReasoningEffort.LOW
                    else -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.MAX) to ReasoningEffort.HIGH
                }
                "ChatGPT" -> when {
                    has("gpt-6") || has("gpt-5.6") -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH, ReasoningEffort.MAX, ReasoningEffort.ULTRA) to ReasoningEffort.MEDIUM
                    has("gpt-5") -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.MAX) to ReasoningEffort.HIGH
                    else -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH) to ReasoningEffort.HIGH
                }
                "OpenCode" -> listOf(ReasoningEffort.NONE, ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH) to ReasoningEffort.MEDIUM
                "DeepSeek" -> if (has("chat") || has("v3")) {
                    listOf(ReasoningEffort.NONE, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH) to ReasoningEffort.MEDIUM
                } else {
                    listOf(ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.MAX) to ReasoningEffort.HIGH
                }
                else -> listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH) to ReasoningEffort.MEDIUM
            }
        }
    }
}

data class ContextWindowBreakdown(
    val systemAndProjectTokens: Int,
    val historyTokens: Int,
    val draftTokens: Int,
    val usedTokens: Int,
    val maxTokens: Int,
) {
    val remainingTokens: Int
        get() = (maxTokens - usedTokens).coerceAtLeast(0)
    val usageFraction: Float
        get() = if (maxTokens > 0) (usedTokens.toFloat() / maxTokens.toFloat()).coerceIn(0f, 1f) else 0f
    val usagePercent: Int
        get() = (usageFraction * 100f).toInt()
}

data class ProjectItem(
    val id: String,
    val name: String,
    val branch: String,
    val subtitle: String,
    val accentColor: Int,
    val isPinned: Boolean = false,
    val workspacePath: String = "",
    val sectionName: String? = null,
)

enum class WorktreeLocationMode(
    private val labelZh: String,
    private val labelEn: String,
    val pathHint: String,
    private val descZh: String,
    private val descEn: String,
) {
    CENTRAL_CACHE(
        "独立缓存目录", "Central Cache",
        "~/.milo/worktrees/<project>",
        "集中存放在用户隐藏缓存目录，保持主工作区目录整洁",
        "Store centrally in a hidden cache directory to keep your workspace clean",
    ),
    SIBLING_DIR(
        "项目同级目录", "Sibling Directory",
        "../<project>-worktrees",
        "在项目文件夹旁创建同级目录，便于宿主机终端就近切换",
        "Create sibling directories next to your project for easy IDE comparison",
    ),
    REPO_HIDDEN(
        "仓库内子目录", "Hidden Repo Subdir",
        "<project>/.worktrees",
        "收纳在仓库内部隐藏子目录并自动写入本地忽略规则",
        "Keep inside a hidden repo subfolder with automatic gitignore rules",
    );

    val label: String get() = L(labelZh, labelEn)
    val description: String get() = L(descZh, descEn)
}

enum class ChatSubPage {
    CHAT,
    PROJECTS_HUB,
    PROJECT_OVERVIEW,
    SCHEDULED_TASKS,
    SETTINGS,
}

enum class SettingsRoute(private val titleZh: String, private val titleEn: String, val parent: SettingsRoute?) {
    ROOT("设置", "Settings", null),
    HOSTS("连接电脑", "Connect Computer", ROOT),
    SUBSCRIPTIONS("提供商与用量", "Providers & Usage", ROOT),
    PROJECT_MANAGEMENT("项目管理", "Projects", ROOT),
    WORKTREE_LOCATION("Worktree 目录位置", "Worktree Location", PROJECT_MANAGEMENT),
    PROJECT_DETAIL("项目配置", "Project Settings", PROJECT_MANAGEMENT),
    EXECUTION("默认模型与执行偏好", "Models & Execution", ROOT),
    DEFAULT_MODEL("默认模型与推理", "Default Model & Reasoning", EXECUTION),
    DEFAULT_PERMISSION("新会话默认权限", "Default Permission", EXECUTION),
    APPEARANCE("外观与排版", "Appearance & Typography", ROOT),
    LANGUAGE("语言", "Language", ROOT),
    NOTIFICATIONS("通知与后台连接", "Notifications & Background", ROOT),
    INTERACTION("触感与功能入口", "Haptics & Shortcuts", ROOT),
    DATA_STORAGE("数据、归档与缓存", "Data, Archive & Cache", ROOT),
    ARCHIVED_SESSIONS("已归档对话", "Archived Chats", DATA_STORAGE),
    ABOUT("关于 Milo", "About Milo", ROOT);

    val title: String get() = L(titleZh, titleEn)

    val depth: Int
        get() = if (parent == null) 0 else parent.depth + 1
}

enum class AppLanguage {
    SYSTEM,
    ZH_CN,
    EN;

    fun resolve(system: ResolvedLanguage): ResolvedLanguage = when (this) {
        ZH_CN -> ResolvedLanguage.ZH_CN
        EN -> ResolvedLanguage.EN
        SYSTEM -> system
    }

    val label: String
        get() = when (this) {
            SYSTEM -> L("跟随系统", "Follow System")
            ZH_CN -> "简体中文"
            EN -> "English"
        }

    val description: String
        get() = when (this) {
            SYSTEM -> L("自动跟随设备系统语言切换中英文", "Automatically match your device system language")
            ZH_CN -> "Simplified Chinese · 简体中文界面"
            EN -> "Switch the entire interface to English"
        }
}

enum class ThemeMode(private val labelZh: String, private val labelEn: String) {
    SYSTEM("跟随系统", "Follow System"),
    LIGHT("浅色", "Light"),
    DARK("深色", "Dark");

    val label: String get() = L(labelZh, labelEn)
}

enum class ChatFontScale(private val labelZh: String, private val labelEn: String, val scaleFactor: Float) {
    COMPACT("紧凑", "Compact", 0.92f),
    STANDARD("标准", "Standard", 1.0f),
    LARGE("大号", "Large", 1.09f);

    val label: String get() = L(labelZh, labelEn)
}

enum class HapticConnectStyle(private val labelZh: String, private val labelEn: String) {
    MAGNETIC("磁吸", "Magnetic"),
    WARM_PULSE("温润", "Warm"),
    CHARGE_LOCK("蓄力", "Surge");

    val label: String get() = L(labelZh, labelEn)
}

enum class UserBubblePreset(private val labelZh: String, private val labelEn: String, val lightFill: Int, val darkFill: Int) {
    OBSIDIAN("曜石黑", "Obsidian", 0xFF171717.toInt(), 0xFF2F2F2F.toInt()),
    OCEAN_BLUE("深海蓝", "Ocean Blue", 0xFF1A56DB.toInt(), 0xFF2563EB.toInt()),
    EMERALD("松石绿", "Emerald", 0xFF0F8A68.toInt(), 0xFF109872.toInt()),
    TWILIGHT_PURPLE("暮光紫", "Twilight", 0xFF5B46E5.toInt(), 0xFF6350EC.toInt()),
    WARM_AMBER("琥珀橙", "Amber", 0xFFB45309.toInt(), 0xFFC25E0E.toInt()),
    CRIMSON_ROSE("绯红", "Crimson", 0xFFBE123C.toInt(), 0xFFCA1B46.toInt()),
    MIST_SLATE("雾岩灰", "Mist Slate", 0xFFE8E8E8.toInt(), 0xFF3A3A3A.toInt()),
    CUSTOM("自定义", "Custom", 0xFF171717.toInt(), 0xFF2F2F2F.toInt());

    val label: String get() = L(labelZh, labelEn)
}

fun computeBubbleRelativeLuminance(argb: Int): Double {
    fun linearize(channel: Int): Double {
        val v = (channel and 0xFF) / 255.0
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }
    val r = linearize(argb shr 16)
    val g = linearize(argb shr 8)
    val b = linearize(argb)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

fun computeContrastingBubbleTextColor(fillArgb: Int): Int =
    if (computeBubbleRelativeLuminance(fillArgb) > 0.42) {
        0xFF0D0D0D.toInt()
    } else {
        0xFFFFFFFF.toInt()
    }

fun parseBubbleHexColor(raw: String): Int? {
    val clean = raw.trim().removePrefix("#")
    if (clean.length != 6 || clean.any { !it.isDigit() && it !in 'a'..'f' && it !in 'A'..'F' }) {
        return null
    }
    val rgb = clean.toIntOrNull(16) ?: return null
    return (0xFF000000.toInt() or rgb)
}

fun formatBubbleHexColor(argb: Int): String =
    String.format(Locale.US, "#%06X", argb and 0x00FFFFFF)

fun withAlphaArgb(argb: Int, alpha: Int): Int =
    (argb and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

fun ensureReadableAccentArgb(rawArgb: Int, isDarkTheme: Boolean): Int {
    val opaque = rawArgb or 0xFF000000.toInt()
    val r = (opaque ushr 16) and 0xFF
    val g = (opaque ushr 8) and 0xFF
    val b = opaque and 0xFF
    val lum = computeBubbleRelativeLuminance(opaque)
    if (isDarkTheme) {
        if (lum >= 0.22) return opaque
        // Blend toward pure neutral off-white until contrast on dark canvas is >= 4.5:1
        for (step in 1..20) {
            val t = step / 20.0
            val nr = (r + (236 - r) * t).toInt().coerceIn(0, 255)
            val ng = (g + (236 - g) * t).toInt().coerceIn(0, 255)
            val nb = (b + (236 - b) * t).toInt().coerceIn(0, 255)
            val candidate = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            if (computeBubbleRelativeLuminance(candidate) >= 0.24) return candidate
        }
        return 0xFFECECEC.toInt()
    } else {
        if (lum <= 0.36) return opaque
        // Blend toward pure neutral deep ink until contrast on light canvas is crisp
        for (step in 1..20) {
            val t = step / 20.0
            val nr = (r + (13 - r) * t).toInt().coerceIn(0, 255)
            val ng = (g + (13 - g) * t).toInt().coerceIn(0, 255)
            val nb = (b + (13 - b) * t).toInt().coerceIn(0, 255)
            val candidate = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            if (computeBubbleRelativeLuminance(candidate) <= 0.34) return candidate
        }
        return 0xFF0D0D0D.toInt()
    }
}

fun resolveThemeAccentColor(
    preset: UserBubblePreset,
    customColor: Int,
    isDarkTheme: Boolean,
): Int = when (preset) {
    UserBubblePreset.OBSIDIAN -> if (isDarkTheme) 0xFFECECEC.toInt() else 0xFF0D0D0D.toInt()
    UserBubblePreset.OCEAN_BLUE -> if (isDarkTheme) 0xFF5B9BFF.toInt() else 0xFF1A56DB.toInt()
    UserBubblePreset.EMERALD -> if (isDarkTheme) 0xFF19C396.toInt() else 0xFF0F8A68.toInt()
    UserBubblePreset.TWILIGHT_PURPLE -> if (isDarkTheme) 0xFF8B7CFF.toInt() else 0xFF5B46E5.toInt()
    UserBubblePreset.WARM_AMBER -> if (isDarkTheme) 0xFFF59E0B.toInt() else 0xFFB45309.toInt()
    UserBubblePreset.CRIMSON_ROSE -> if (isDarkTheme) 0xFFFB4D70.toInt() else 0xFFBE123C.toInt()
    UserBubblePreset.MIST_SLATE -> if (isDarkTheme) 0xFFA3A3A3.toInt() else 0xFF5D5D5D.toInt()
    UserBubblePreset.CUSTOM -> ensureReadableAccentArgb(customColor, isDarkTheme)
}

fun resolveUserBubbleColors(
    preset: UserBubblePreset,
    customColor: Int,
    isDarkTheme: Boolean,
): Pair<Int, Int> {
    val fill = when (preset) {
        UserBubblePreset.CUSTOM -> customColor or 0xFF000000.toInt()
        else -> if (isDarkTheme) preset.darkFill else preset.lightFill
    }
    return fill to computeContrastingBubbleTextColor(fill)
}

fun bubbleNeedsContrastOutline(bubbleFill: Int, canvasBg: Int): Boolean =
    abs(computeBubbleRelativeLuminance(bubbleFill) - computeBubbleRelativeLuminance(canvasBg)) < 0.06

enum class WorkspaceIsolationMode(private val labelZh: String, private val labelEn: String) {
    LOCAL("本地分支", "Local Branch"),
    WORKTREE("Git Worktree", "Git Worktree");

    val label: String get() = L(labelZh, labelEn)
}

enum class MidTurnSendMode(
    private val labelZh: String,
    private val labelEn: String,
    private val hintZh: String,
    private val hintEn: String,
) {
    QUEUE(
        "加入队列", "Queue",
        "当前会话运行中点击发送时，将新消息排入待执行队列，待当前轮次完成后自动依次执行",
        "Queue new messages while running and execute them in order once the current turn ends",
    ),
    STEER(
        "实时引导", "Steer",
        "当前会话运行中点击发送时，立即打断并注入新引导方向，在保留上下文前提下无缝切换推进",
        "Inject new guidance immediately into the running turn while preserving context",
    );

    val label: String get() = L(labelZh, labelEn)
    val hint: String get() = L(hintZh, hintEn)
}

data class QuotaWindowItem(
    val id: String,
    val label: String,
    val shortLabel: String = "",
    val remainingPercent: Int,
    val resetLabel: String = "",
)

enum class UsageStatsPeriod(private val labelZh: String, private val labelEn: String) {
    TODAY("今日", "Today"),
    WEEK("本周", "This Week"),
    MONTH("本月", "This Month"),
    TOTAL("累计", "All Time");

    val label: String get() = L(labelZh, labelEn)
}

data class UsagePeriodMetrics(
    val tokens: Long = 0L,
    val costUsd: Double = 0.0,
)

data class ProviderUsageStats(
    val today: UsagePeriodMetrics = UsagePeriodMetrics(),
    val week: UsagePeriodMetrics = UsagePeriodMetrics(),
    val month: UsagePeriodMetrics = UsagePeriodMetrics(),
    val total: UsagePeriodMetrics = UsagePeriodMetrics(),
) {
    fun metrics(period: UsageStatsPeriod): UsagePeriodMetrics = when (period) {
        UsageStatsPeriod.TODAY -> today
        UsageStatsPeriod.WEEK -> week
        UsageStatsPeriod.MONTH -> month
        UsageStatsPeriod.TOTAL -> total
    }
}

data class OpenCodeModelConfig(
    val configPath: String = "",
    val model: String = "",
    val smallModel: String = "",
    val availableModels: List<String> = emptyList(),
)

data class ProviderUpdateCheckResult(
    val ok: Boolean,
    val provider: String,
    val currentVersion: String = "",
    val latestVersion: String = "",
    val updateStatus: String = "unchecked",
    val error: String? = null,
)

data class ProviderAuthActionResult(
    val ok: Boolean,
    val provider: String,
    val action: String,
    val started: Boolean = false,
    val authUrl: String = "",
    val command: String = "",
    val message: String = "",
    val error: String? = null,
)

data class ProviderSubscriptionState(
    val provider: String,
    val cliLabel: String,
    val planLabel: String,
    val windowRemainingPercent: Int,
    val windowResetLabel: String,
    val isEnabled: Boolean = true,
    val authenticated: Boolean = true,
    val hasQuotaWindow: Boolean = false,
    val versionLabel: String = "",
    val authDetail: String = "",
    val quotaWindows: List<QuotaWindowItem> = emptyList(),
    val hasApiKey: Boolean = false,
    val baseUrl: String = "",
    val authMode: String = "",
    val cliDisplayName: String = "",
    val latestVersion: String = "",
    val updateStatus: String = "",
    val usageStats: ProviderUsageStats? = null,
    val balanceLabel: String = "",
)

data class ProviderUserConfig(
    val provider: String,
    val baseUrl: String = "",
    val defaultModel: String = "",
    val customModels: List<String> = emptyList(),
    val hasApiKey: Boolean = false,
)

data class WorkspaceScript(
    val id: String,
    val name: String,
    val command: String,
    val category: String = "dev",
    val isRunning: Boolean = false,
    val pid: Int = 0,
    val lastOutput: String = "",
)

data class GitStatusSummary(
    val branch: String = "main",
    val ahead: Int = 0,
    val behind: Int = 0,
    val dirtyCount: Int = 0,
    val branches: List<String> = emptyList(),
    val hasGhCli: Boolean = false,
)

data class PullRequestSummary(
    val number: Int,
    val title: String,
    val state: String,
    val headRefName: String,
    val url: String,
    val author: String = "",
)

enum class SearchCategory(private val labelZh: String, private val labelEn: String) {
    ALL("全部", "All"),
    CHATS("聊天", "Chats"),
    BOTS("Bot", "Bots"),
    IMAGES("图像", "Images"),
    DOCUMENTS("文档", "Documents"),
    PROJECTS("项目", "Projects"),
    TASKS("任务", "Tasks"),
    MINI_PROGRAMS("小程序", "Mini Apps"),
    TOOLS("工具", "Tools");

    val label: String get() = L(labelZh, labelEn)
}

data class StudioArtwork(
    val id: String,
    val prompt: String,
    val style: String,
    val ratio: String,
    val fileName: String,
    val downloadPath: String,
    val localPath: String? = null,
    val providerUsed: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

enum class SearchImageSource {
    STUDIO_ARTWORK,
    CHAT_ATTACHMENT,
    BOT_ATTACHMENT,
}

enum class SearchImageScopeFilter {
    ALL,
    STUDIO_ONLY,
    CONVERSATION_ONLY,
}

enum class SearchBotScopeFilter {
    ALL,
    CONTACTS_ONLY,
    MESSAGES_ONLY,
}

enum class SearchToolScopeFilter {
    ALL,
    STUDIOS_ONLY,
    ENABLED_PLUGINS_ONLY,
}

data class SearchFilterOptions(
    val includeArchivedChats: Boolean = true,
    val imageScope: SearchImageScopeFilter = SearchImageScopeFilter.ALL,
    val botScope: SearchBotScopeFilter = SearchBotScopeFilter.ALL,
    val toolScope: SearchToolScopeFilter = SearchToolScopeFilter.ALL,
) {
    fun hasActiveFilterFor(category: SearchCategory): Boolean = when (category) {
        SearchCategory.ALL, SearchCategory.CHATS -> !includeArchivedChats
        SearchCategory.BOTS -> botScope != SearchBotScopeFilter.ALL
        SearchCategory.IMAGES -> imageScope != SearchImageScopeFilter.ALL
        SearchCategory.TOOLS -> toolScope != SearchToolScopeFilter.ALL
        else -> false
    }
}

data class SearchImageHit(
    val id: String,
    val title: String,
    val subtitle: String,
    val source: SearchImageSource,
    val attachment: ComposerAttachment,
    val artwork: StudioArtwork? = null,
    val sessionId: String? = null,
    val botConversationId: String? = null,
    val botTopicId: String? = null,
    val botBubbleId: String? = null,
    val createdAtMs: Long = 0L,
)

data class SearchDocumentHit(
    val id: String,
    val title: String,
    val subtitle: String,
    val extensionBadge: String,
    val attachment: ComposerAttachment? = null,
    val diffPath: String? = null,
    val sessionId: String? = null,
    val botConversationId: String? = null,
    val botTopicId: String? = null,
    val botBubbleId: String? = null,
    val createdAtMs: Long = 0L,
)

data class SearchBotMessageHit(
    val id: String,
    val conversationId: String,
    val conversationTitle: String,
    val isGroup: Boolean,
    val topicId: String? = null,
    val topicTitle: String? = null,
    val sideChatId: String? = null,
    val sideChatTitle: String? = null,
    val bubbleId: String,
    val senderName: String,
    val speakerBot: BotContact? = null,
    val snippet: String,
    val timestamp: String,
    val createdAtMs: Long = 0L,
)

enum class SearchToolKind {
    STUDIO,
    PLUGIN,
}

data class SearchToolHit(
    val id: String,
    val kind: SearchToolKind,
    val title: String,
    val subtitle: String,
    val badge: String,
    val icon: AppIcon,
    val accentColor: Int,
    val tile: PinnableTile? = null,
    val plugin: PluginExtension? = null,
)

sealed class RecentMediaCardItem {
    abstract val id: String
    abstract val createdAtMs: Long

    data class ImageCard(val hit: SearchImageHit) : RecentMediaCardItem() {
        override val id: String get() = hit.id
        override val createdAtMs: Long get() = hit.createdAtMs
    }

    data class DocumentCard(val hit: SearchDocumentHit) : RecentMediaCardItem() {
        override val id: String get() = hit.id
        override val createdAtMs: Long get() = hit.createdAtMs
    }
}

data class WorkspaceSearchResult(
    val projects: List<ProjectItem> = emptyList(),
    val scheduledTasks: List<ScheduledTaskItem> = emptyList(),
    val sessions: List<ChatSession> = emptyList(),
    val sessionSnippets: Map<String, String> = emptyMap(),
    val bots: List<BotContact> = emptyList(),
    val botMessages: List<SearchBotMessageHit> = emptyList(),
    val images: List<SearchImageHit> = emptyList(),
    val documents: List<SearchDocumentHit> = emptyList(),
    val miniPrograms: List<MiniProgramItem> = emptyList(),
    val tools: List<SearchToolHit> = emptyList(),
) {
    val isEmpty: Boolean
        get() = projects.isEmpty() &&
            scheduledTasks.isEmpty() &&
            sessions.isEmpty() &&
            bots.isEmpty() &&
            botMessages.isEmpty() &&
            images.isEmpty() &&
            documents.isEmpty() &&
            miniPrograms.isEmpty() &&
            tools.isEmpty()
}

enum class TaskRepeatCadence(private val labelZh: String, private val labelEn: String) {
    DAILY("每天", "Daily"),
    WEEKDAYS("工作日", "Weekdays"),
    WEEKLY("每周一", "Weekly (Mon)"),
    FOUR_HOURS("每 4 小时", "Every 4h"),
    ONCE("单次定时", "Once");

    val label: String get() = L(labelZh, labelEn)
}

data class ScheduledTaskItem(
    val id: String,
    val sessionId: String,
    val title: String,
    val prompt: String,
    val cadence: TaskRepeatCadence,
    val timeLabel: String,
    val modelName: String,
    val isEnabled: Boolean = true,
    val nextRunLabel: String,
    val lastRunLabel: String? = null,
)

enum class SlashCommandId(
    val command: String,
    private val titleZh: String,
    private val titleEn: String,
    val icon: AppIcon,
    val keywords: String,
) {
    PLAN("/plan", "计划模式", "Plan Mode", AppIcon.PLAN, "plan 计划 规划 步骤"),
    AGENTS("/agents", "多 Agent 协同", "Multi-Agent", AppIcon.USERS, "agents swarm teamwork 协同 多agent 并行 子代理 分工"),
    COMPACT("/compact", "压缩上下文", "Compact Context", AppIcon.SPARKLE, "compact 压缩 精简 token 上下文"),
    NEW("/new", "新建对话", "New Chat", AppIcon.NEW_CHAT, "new 新建 新对话 开启"),
    MODEL("/model", "切换模型", "Switch Model", AppIcon.SETTINGS, "model 模型 权限 思考 推理"),
    FAST("/fast", "Fast 模式", "Fast Mode", AppIcon.ZAP, "fast 极速 加速 速度"),
    SCHEDULE("/schedule", "定时任务", "Schedule Task", AppIcon.CLOCK, "schedule 定时 周期 每天 提醒"),
    FORK("/fork", "分叉对话", "Fork Thread", AppIcon.FORK, "fork 分叉 分支"),
    CLEAR("/clear", "清空消息", "Clear Messages", AppIcon.TRASH, "clear 清空 重置 清除");

    val title: String get() = L(titleZh, titleEn)
}

data class SlashCommandOutcome(
    val commandId: SlashCommandId,
    val feedback: String? = null,
    val openModelSheet: Boolean = false,
    val openScheduleDialog: Boolean = false,
)

enum class ComposerMediaAction {
    PICK_IMAGE,
    PICK_FILE,
    PICK_VIDEO,
    TAKE_PHOTO,
}

enum class AttachmentKind(private val labelZh: String, private val labelEn: String) {
    IMAGE("图片", "Image"),
    FILE("文件", "File"),
    VIDEO("视频", "Video"),
    CAMERA_PHOTO("拍照", "Photo");

    val label: String get() = L(labelZh, labelEn)
}

enum class AttachmentUploadStatus {
    IDLE,
    PREPARING,
    UPLOADING,
    UPLOADED,
    FAILED,
}

data class ComposerAttachment(
    val id: String,
    val kind: AttachmentKind,
    val name: String,
    val uriString: String? = null,
    val remotePath: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    // Local-only transient upload progress fields (never serialized over the wire protocol).
    val uploadStatus: AttachmentUploadStatus = AttachmentUploadStatus.IDLE,
    val uploadProgress: Float = 0f,
    val uploadedBytes: Long = 0L,
    val uploadError: String? = null,
    val uploadId: String? = null,
) {
    val isUploadedToDaemon: Boolean
        get() = uploadStatus == AttachmentUploadStatus.UPLOADED ||
            !remotePath.isNullOrBlank() ||
            uriString?.startsWith("/v1/attachments/") == true

    fun formattedSizeLabel(): String? {
        val bytes = sizeBytes ?: return null
        if (bytes <= 0L) return null
        return formatByteCount(bytes)
    }

    fun formattedUploadProgressLabel(): String? = when (uploadStatus) {
        AttachmentUploadStatus.IDLE -> null
        AttachmentUploadStatus.PREPARING -> L("准备中…", "Preparing…")
        AttachmentUploadStatus.UPLOADING -> {
            val pct = (uploadProgress.coerceIn(0f, 1f) * 100f).toInt()
            val total = sizeBytes ?: 0L
            if (total <= 0L) {
                if (uploadedBytes > 0L) L("已传 ${formatByteCount(uploadedBytes)}", "Sent ${formatByteCount(uploadedBytes)}")
                else L("上传中…", "Uploading…")
            } else if (uploadedBytes > 0L) {
                "$pct% · ${formatByteCount(uploadedBytes)}/${formatByteCount(total)}"
            } else {
                L("上传中 $pct%", "Uploading $pct%")
            }
        }
        AttachmentUploadStatus.UPLOADED -> L("已上传", "Uploaded")
        AttachmentUploadStatus.FAILED -> uploadError?.trim()?.takeIf { it.isNotEmpty() } ?: L("上传失败", "Upload failed")
    }

    fun inferredExtension(): String {
        val fromName = name.trim().substringAfterLast('.', "").trim()
        if (fromName.isNotEmpty() && fromName != name.trim() && fromName.length <= 10) {
            return fromName.uppercase(java.util.Locale.US)
        }
        val fromRemote = remotePath?.substringBefore('?')?.substringAfterLast('/')?.substringAfterLast('.', "")?.trim().orEmpty()
        if (fromRemote.isNotEmpty() && !fromRemote.contains('/') && fromRemote.length <= 10) {
            return fromRemote.uppercase(java.util.Locale.US)
        }
        val fromUri = uriString?.substringBefore('?')?.substringAfterLast('/')?.substringAfterLast('.', "")?.trim().orEmpty()
        if (fromUri.isNotEmpty() && !fromUri.contains('/') && fromUri.length <= 10) {
            return fromUri.uppercase(java.util.Locale.US)
        }
        val fromMime = mimeType?.trim()?.lowercase(java.util.Locale.US)?.substringAfter('/', "")?.substringBefore(';')?.trim().orEmpty()
        if (fromMime.isNotEmpty()) {
            val mapped = when (fromMime) {
                "jpeg" -> "JPG"
                "quicktime" -> "MOV"
                "x-matroska" -> "MKV"
                "plain" -> "TXT"
                "mpeg" -> "MP3"
                "svg+xml" -> "SVG"
                "octet-stream" -> ""
                else -> fromMime.filter { it.isLetterOrDigit() }.take(8).uppercase(java.util.Locale.US)
            }
            if (mapped.isNotEmpty()) return mapped
        }
        return when (kind) {
            AttachmentKind.VIDEO -> "VIDEO"
            AttachmentKind.IMAGE, AttachmentKind.CAMERA_PHOTO -> "IMG"
            AttachmentKind.FILE -> "FILE"
        }
    }

    companion object {
        fun formatByteCount(bytes: Long): String = when {
            bytes < 1024L -> "${bytes} B"
            bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
            bytes < 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }
}

enum class ActivityIndicatorState {
    NONE,
    COMPLETED_DOT,
    NEEDS_INPUT,
    FAILED,
    RUNNING,
}

enum class SubAgentStatus(private val labelZh: String, private val labelEn: String) {
    RUNNING("运行中", "Running"),
    NEEDS_INPUT("需要输入", "Needs Input"),
    NEEDS_REVIEW("待查看", "Needs Review"),
    COMPLETED("已完成", "Completed"),
    FAILED("失败", "Failed");

    val label: String get() = L(labelZh, labelEn)

    val isFinished: Boolean
        get() = this == COMPLETED || this == FAILED

    fun toActivityState(): ActivityIndicatorState = when (this) {
        RUNNING -> ActivityIndicatorState.RUNNING
        NEEDS_INPUT -> ActivityIndicatorState.NEEDS_INPUT
        NEEDS_REVIEW -> ActivityIndicatorState.COMPLETED_DOT
        FAILED -> ActivityIndicatorState.FAILED
        COMPLETED -> ActivityIndicatorState.NONE
    }
}

data class ComposerTrackSegment(
    val status: SubAgentStatus?,
    val text: String,
)

data class ChatMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val timestamp: String,
    val codeSnippet: String? = null,
    val codeLanguage: String? = null,
    val modelTag: String? = null,
    val attachments: List<ComposerAttachment> = emptyList(),
    val providerName: String? = null,
    val modelName: String? = null,
    val effortLabel: String? = null,
    val processSteps: List<BotProcessStep> = emptyList(),
    val approvalCard: BotApprovalCard? = null,
    val runDiffCard: BotRunDiffCard? = null,
    val thinkingText: String? = null,
)

data class ChatSession(
    val id: String,
    val title: String,
    val projectId: String?,
    val groupLabel: String,
    val modelName: String,
    val updatedAt: String,
    val updatedAtMs: Long = 0L,
    val messages: MutableList<ChatMessage>,
    val providerName: String = "Claude",
    val reasoningEffort: ReasoningEffort = ReasoningEffort.HIGH,
    val permission: ModelPermission = ModelPermission.AUTO_EDIT,
    val fastMode: Boolean = false,
    val planMode: Boolean = false,
    val multiAgentMode: Boolean = false,
    val forkedFromLabel: String? = null,
    val compactedTokensSaved: Int = 0,
    val isPinned: Boolean = false,
    val isArchived: Boolean = false,
    val isLocked: Boolean = false,
    val isRunning: Boolean = false,
    val activeMessageId: String? = null,
    val hasUnreadCompletion: Boolean = false,
    val parentSessionId: String? = null,
    val subagentStatus: SubAgentStatus = SubAgentStatus.COMPLETED,
    val subagentRoleBadge: String? = null,
    val isolationBadge: String? = null,
    val diffAdded: Int = 0,
    val diffRemoved: Int = 0,
    val durationLabel: String? = null,
    val draftText: String = "",
    val stagedAttachments: List<ComposerAttachment> = emptyList(),
    val hasCustomTitle: Boolean = false,
    val messageSeq: Int = 0,
    val worktreeStrategy: String? = null,
    val queuedPrompts: List<BotQueuedPrompt> = emptyList(),
    val providerSessionId: String? = null,
    val sectionName: String? = null,
    // Local render invalidation only. messageSeq belongs to the daemon and is persisted verbatim.
    val renderRevision: Long = 0L,
) {
    fun canRegenerateAt(index: Int): Boolean {
        if (isLocked || isArchived || index !in 1 until messages.size) return false
        val prompt = messages[index - 1]
        return !messages[index].isUser && prompt.isUser &&
            (prompt.text.isNotBlank() || prompt.attachments.isNotEmpty())
    }
}

enum class BotAvatarCategory(private val labelZh: String, private val labelEn: String) {
    WOODLAND("萌宠森林", "Woodland"),
    OCEAN("极地海洋", "Ocean"),
    SKY("飞羽天空", "Sky"),
    SAVANNA("草原牧场", "Savanna"),
    CRITTER("奇趣灵兽", "Critters");

    val label: String get() = L(labelZh, labelEn)
}

enum class BotAvatarStyle(
    private val labelZh: String,
    private val labelEn: String,
    val category: BotAvatarCategory,
    val defaultColor: Int,
) {
    KITSUNE_FOX("小狐狸", "Fox", BotAvatarCategory.WOODLAND, 0xFF7357FF.toInt()),
    MOCHI_BUNNY("糯米兔", "Bunny", BotAvatarCategory.WOODLAND, 0xFFDC477D.toInt()),
    SHIBA_INU("柴犬", "Shiba", BotAvatarCategory.WOODLAND, 0xFFE68A15.toInt()),
    NEKO_CAT("小黑猫", "Black Cat", BotAvatarCategory.WOODLAND, 0xFF171922.toInt()),
    BAMBOO_PANDA("圆滚熊猫", "Panda", BotAvatarCategory.WOODLAND, 0xFF2563EB.toInt()),
    RED_PANDA("小熊猫", "Red Panda", BotAvatarCategory.WOODLAND, 0xFFEA580C.toInt()),
    RACCOON_BANDIT("小浣熊", "Raccoon", BotAvatarCategory.WOODLAND, 0xFF129E68.toInt()),
    TEDDY_BEAR("泰迪熊", "Teddy Bear", BotAvatarCategory.WOODLAND, 0xFFB45334.toInt()),
    KOALA_NAP("树袋熊", "Koala", BotAvatarCategory.WOODLAND, 0xFF6366F1.toInt()),
    CHIPMUNK_PUFF("花栗鼠", "Chipmunk", BotAvatarCategory.WOODLAND, 0xFFD97706.toInt()),

    PENGUIN_PIP("小企鹅", "Penguin", BotAvatarCategory.OCEAN, 0xFF26355E.toInt()),
    BABY_SEAL("海豹宝宝", "Baby Seal", BotAvatarCategory.OCEAN, 0xFF0891B2.toInt()),
    SEA_OTTER("小海獭", "Sea Otter", BotAvatarCategory.OCEAN, 0xFFA84B36.toInt()),
    ORCA_WHALE("虎鲸宝宝", "Orca", BotAvatarCategory.OCEAN, 0xFF0E94A6.toInt()),
    NARWHAL_STAR("独角鲸", "Narwhal", BotAvatarCategory.OCEAN, 0xFF4F46E5.toInt()),
    AXOLOTL_GILL("六角恐龙", "Axolotl", BotAvatarCategory.OCEAN, 0xFFF05A43.toInt()),
    PUFFER_ROUND("小河豚", "Pufferfish", BotAvatarCategory.OCEAN, 0xFFD97706.toInt()),
    OCTO_TAKOYAKI("小章鱼", "Octopus", BotAvatarCategory.OCEAN, 0xFFE11D48.toInt()),
    JELLY_FLOAT("水母宝宝", "Jellyfish", BotAvatarCategory.OCEAN, 0xFF9333EA.toInt()),
    DOLPHIN_WAVE("小海豚", "Dolphin", BotAvatarCategory.OCEAN, 0xFF0284C7.toInt()),

    WISE_OWL("猫头鹰", "Wise Owl", BotAvatarCategory.SKY, 0xFF171922.toInt()),
    DUCKLING_QUACK("小黄鸭", "Duckling", BotAvatarCategory.SKY, 0xFFCA7109.toInt()),
    COCKATIEL_CREST("玄凤鹦鹉", "Cockatiel", BotAvatarCategory.SKY, 0xFFEA580C.toInt()),
    SWAN_CROWN("小天鹅", "Swan", BotAvatarCategory.SKY, 0xFF4F46E5.toInt()),
    TOUCAN_TROPIC("大嘴鸟", "Toucan", BotAvatarCategory.SKY, 0xFF243047.toInt()),
    KIWI_BERRY("奇异鸟", "Kiwi", BotAvatarCategory.SKY, 0xFF4D7C0F.toInt()),
    BAT_ECHO("小蝙蝠", "Bat", BotAvatarCategory.SKY, 0xFF5B21B6.toInt()),
    HUMMING_ZIP("小蜂鸟", "Hummingbird", BotAvatarCategory.SKY, 0xFF059669.toInt()),
    FLAMINGO_PINK("火烈鸟", "Flamingo", BotAvatarCategory.SKY, 0xFFDB2777.toInt()),
    CROW_SHADOW("小乌鸦", "Crow", BotAvatarCategory.SKY, 0xFF25263C.toInt()),

    CAPYBARA_ZEN("卡皮巴拉", "Capybara", BotAvatarCategory.SAVANNA, 0xFF2B6BE6.toInt()),
    CORGI_LOAF("小柯基", "Corgi", BotAvatarCategory.SAVANNA, 0xFFD55315.toInt()),
    LOP_LAMB("小绵羊", "Lamb", BotAvatarCategory.SAVANNA, 0xFF7C3AED.toInt()),
    HIGHLAND_CALF("小奶牛", "Calf", BotAvatarCategory.SAVANNA, 0xFF9A452F.toInt()),
    PIGLET_BOOP("小粉猪", "Piglet", BotAvatarCategory.SAVANNA, 0xFFE83C73.toInt()),
    GIRAFFE_SPOT("长颈鹿", "Giraffe", BotAvatarCategory.SAVANNA, 0xFFCB7309.toInt()),
    LION_MANE("小狮子", "Lion Cub", BotAvatarCategory.SAVANNA, 0xFFC4580B.toInt()),
    ELEPHANT_TRUNK("小象", "Elephant", BotAvatarCategory.SAVANNA, 0xFF2563EB.toInt()),
    FENNEC_RADAR("耳廓狐", "Fennec", BotAvatarCategory.SAVANNA, 0xFFEF6430.toInt()),
    DEER_FAWN("梅花鹿", "Fawn", BotAvatarCategory.SAVANNA, 0xFFA4511B.toInt()),

    FROG_RIBBIT("小青蛙", "Frog", BotAvatarCategory.CRITTER, 0xFF16863D.toInt()),
    CHAMELEON_CURL("变色龙", "Chameleon", BotAvatarCategory.CRITTER, 0xFF059669.toInt()),
    TURTLE_SHELL("小乌龟", "Turtle", BotAvatarCategory.CRITTER, 0xFF08776D.toInt()),
    HONEY_BEE("小蜜蜂", "Honey Bee", BotAvatarCategory.CRITTER, 0xFFCA7109.toInt()),
    LADYBUG_DOT("小瓢虫", "Ladybug", BotAvatarCategory.CRITTER, 0xFFE11D48.toInt()),
    SNAIL_COZY("小蜗牛", "Snail", BotAvatarCategory.CRITTER, 0xFF9333EA.toInt()),
    BABY_DINO("小恐龙", "Baby Dino", BotAvatarCategory.CRITTER, 0xFF0E8A66.toInt()),
    TRICERA_HORN("三角龙", "Triceratops", BotAvatarCategory.CRITTER, 0xFF0891B2.toInt()),
    BABY_DRAGON("小奶龙", "Baby Dragon", BotAvatarCategory.CRITTER, 0xFF4F46E5.toInt()),
    UNICORN_PUFF("独角兽", "Unicorn", BotAvatarCategory.CRITTER, 0xFFBE32AA.toInt());

    val label: String get() = L(labelZh, labelEn)
}

enum class BotProactiveMode {
    OFF,
    IMPORTANT_ONLY,
    SMART;

    fun localizedLabel(): String = when (this) {
        OFF -> L("关闭", "Off")
        IMPORTANT_ONLY -> L("仅重要", "Important")
        SMART -> L("智能推荐", "Smart")
    }

    fun localizedHint(): String = when (this) {
        OFF -> L("不主动发言，仅在提问时回复", "Only replies when you message")
        IMPORTANT_ONLY -> L("仅在发现进展冲突、风险或待办时提醒", "Alerts only for blockers, risks, or follow-ups")
        SMART -> L("结合记忆、进展与检索，主动分享有用内容", "Shares timely insights from memory, workspace & web")
    }
}

fun proactiveEffectiveTodaySent(count: Int, lastSentAtMs: Long, nowMs: Long = System.currentTimeMillis()): Int {
    if (count <= 0 || lastSentAtMs <= 0L) return 0
    val calNow = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
    val calSent = java.util.Calendar.getInstance().apply { timeInMillis = lastSentAtMs }
    val sameDay = calNow.get(java.util.Calendar.YEAR) == calSent.get(java.util.Calendar.YEAR) &&
        calNow.get(java.util.Calendar.DAY_OF_YEAR) == calSent.get(java.util.Calendar.DAY_OF_YEAR)
    return if (sameDay) count else 0
}

fun proactiveEstimatedGapLabel(dailyLimit: Int, quietHours: String): String {
    val limit = dailyLimit.coerceIn(1, 12)
    var activeMin = 24 * 60
    val trimmed = quietHours.trim()
    if (trimmed.isNotEmpty() && !trimmed.equals("OFF", ignoreCase = true) &&
        !trimmed.equals("NONE", ignoreCase = true) && trimmed != "关闭"
    ) {
        val parts = trimmed.split("-")
        if (parts.size == 2) {
            fun parseHM(raw: String): Int? {
                val p = raw.trim().split(":")
                if (p.size != 2) return null
                val h = p[0].trim().toIntOrNull() ?: return null
                val m = p[1].trim().toIntOrNull() ?: return null
                if (h !in 0..23 || m !in 0..59) return null
                return h * 60 + m
            }
            val sm = parseHM(parts[0])
            val em = parseHM(parts[1])
            if (sm != null && em != null && sm != em) {
                val quiet = if (sm < em) (em - sm) else (24 * 60 - sm + em)
                activeMin = (24 * 60 - quiet).coerceAtLeast(120)
            }
        }
    }
    val gapMin = ((activeMin.toDouble() / limit.toDouble()) * 0.65).toInt().coerceIn(30, 360)
    if (gapMin < 60) {
        return L("约每 ${gapMin} 分钟", "~${gapMin}m gap")
    }
    val h = gapMin / 60
    val m = gapMin % 60
    return if (m == 0) L("约每 ${h} 小时", "~${h}h gap") else L("约每 ${h} 小时 ${m} 分", "~${h}h ${m}m gap")
}

fun localizedProactiveKindBadge(raw: String?): String? = when (raw?.trim()?.lowercase()) {
    "ceo_radar" -> L("全局雷达", "CEO Radar")
    "memory_echo" -> L("记忆回响", "Memory Echo")
    "serendipity" -> L("灵感火花", "Spark")
    "delight" -> L("小彩蛋", "Delight")
    else -> null
}

data class BotContact(
    val id: String,
    val name: String,
    val roleTag: String,
    val category: String,
    val model: String,
    val avatarColor: Int,
    val avatarGlyph: String,
    val isStarred: Boolean,
    val statusText: String,
    val handle: String = "@bot",
    val hostId: String = "dev_macbook_host",
    val providerName: String = "Claude",
    val fallbackModel: String = "GPT-5.4 Pro",
    val effort: ReasoningEffort = ReasoningEffort.HIGH,
    val permission: ModelPermission = ModelPermission.APPROVAL,
    val roleKind: BotRoleKind = BotRoleKind.SPECIALIST,
    val workspacePath: String = "~/Workspace/new-app-ai",
    val runState: BotRunState = BotRunState.IDLE,
    val skills: MutableList<String> = mutableListOf(),
    val memories: MutableList<String> = mutableListOf(),
    val cronLabel: String? = null,
    val authorizedPeerIds: MutableList<String> = mutableListOf(),
    val avatarStyle: BotAvatarStyle = BotAvatarStyle.entries.first(),
    val soulPrompt: String = "",
    val fastMode: Boolean = false,
    val memoryMarkdown: String = "",
    val autoUpdateMemory: Boolean = true,
    val memoryUpdatedAt: String = "对话自动同步",
    val replyRhythm: BotReplyRhythm = BotReplyRhythm.EFFICIENT,
    val proactiveMode: BotProactiveMode = if (roleKind == BotRoleKind.DISPATCHER || id == "bot_chief") BotProactiveMode.SMART else BotProactiveMode.OFF,
    val proactiveDailyLimit: Int = 2,
    val proactiveScoutProvider: String = "",
    val proactiveScoutModel: String = "",
    val proactiveScoutEffort: ReasoningEffort = ReasoningEffort.LOW,
    val proactiveScoutPermission: ModelPermission = ModelPermission.READ_ONLY,
    val proactiveScoutFastMode: Boolean = false,
    val proactiveQuietHours: String = "22:30-08:30",
    val proactiveFocus: String = "",
    val proactiveTodaySent: Int = 0,
    val proactiveLastSentAtMs: Long = 0L,
    val proactiveLastStatus: String = "",
)

const val MILO_REF_CONTEXT_OPEN = "<milo_ref_context>"
const val MILO_REF_CONTEXT_CLOSE = "</milo_ref_context>"

/**
 * Strips any hidden `<milo_ref_context>...</milo_ref_context>` header attached when talking to
 * an older un-upgraded `milod` host, so user bubbles and conversation previews render pure text.
 */
fun stripMiloRefContext(raw: String): String {
    val trimmed = raw.trim()
    val steerPrefix = "[引导当前任务] "
    val hasSteer = trimmed.startsWith(steerPrefix)
    val rest = if (hasSteer) trimmed.removePrefix(steerPrefix).trim() else trimmed
    if (!rest.startsWith(MILO_REF_CONTEXT_OPEN)) return raw
    val endIdx = rest.indexOf(MILO_REF_CONTEXT_CLOSE)
    if (endIdx < 0) return raw
    val after = rest.substring(endIdx + MILO_REF_CONTEXT_CLOSE.length).trim()
    return if (hasSteer && after.isNotEmpty() && !after.startsWith(steerPrefix)) {
        "$steerPrefix$after"
    } else {
        after
    }
}

/**
 * Zero-Regex O(maxChars) single-line preview extractor.
 * Peels any leading `<milo_ref_context>...</milo_ref_context>` envelope without copying huge tails,
 * strips inline `**` / `` ` `` markers, collapses whitespace runs, and caps output to [maxChars]
 * so 400KB messages never trigger full-string regexes or 400KB single-line TextView HarfBuzz shaping.
 */
fun compactSingleLinePreview(raw: String, maxChars: Int = 240): String {
    if (raw.isEmpty() || maxChars <= 0) return ""
    val n = raw.length
    var i = 0
    while (i < n && raw[i].isWhitespace()) i++
    val steerPrefix = "[引导当前任务] "
    var prependSteer = false
    if (raw.regionMatches(i, steerPrefix, 0, steerPrefix.length)) {
        val afterSteer = i + steerPrefix.length
        var j = afterSteer
        while (j < n && raw[j].isWhitespace()) j++
        if (raw.regionMatches(j, MILO_REF_CONTEXT_OPEN, 0, MILO_REF_CONTEXT_OPEN.length)) {
            val closeIdx = raw.indexOf(MILO_REF_CONTEXT_CLOSE, j + MILO_REF_CONTEXT_OPEN.length)
            if (closeIdx >= 0) {
                i = closeIdx + MILO_REF_CONTEXT_CLOSE.length
                while (i < n && raw[i].isWhitespace()) i++
                if (i < n && !raw.regionMatches(i, steerPrefix, 0, steerPrefix.length)) {
                    prependSteer = true
                }
            }
        }
    } else if (raw.regionMatches(i, MILO_REF_CONTEXT_OPEN, 0, MILO_REF_CONTEXT_OPEN.length)) {
        val closeIdx = raw.indexOf(MILO_REF_CONTEXT_CLOSE, i + MILO_REF_CONTEXT_OPEN.length)
        if (closeIdx >= 0) {
            i = closeIdx + MILO_REF_CONTEXT_CLOSE.length
            while (i < n && raw[i].isWhitespace()) i++
        }
    }
    if (i >= n) return ""
    val windowLen = maxOf(maxChars * 3, 4_096)
    val windowEnd = minOf(n, i + windowLen).let { rawEnd ->
        if (rawEnd < n && rawEnd > i && Character.isLowSurrogate(raw[rawEnd])) rawEnd - 1 else rawEnd
    }
    val slice = if (windowEnd - i > 2_048 && raw.indexOf("://", i) in i until windowEnd) {
        com.nexusai.app.ui.chat.ChatMarkdownRenderer.sanitizeRunawayInlineUrlsInProse(raw.substring(i, windowEnd))
    } else {
        raw.substring(i, windowEnd)
    }
    val sn = slice.length
    var si = 0
    val out = StringBuilder(minOf(maxChars + 16, sn + 16))
    if (prependSteer) {
        out.append(steerPrefix)
    }
    var pendingSpace = false
    while (si < sn && out.length < maxChars) {
        val ch = slice[si]
        if (ch == '`') {
            si++
            continue
        }
        if (ch == '*' && si + 1 < sn && slice[si + 1] == '*') {
            si += 2
            continue
        }
        if (ch.isWhitespace()) {
            if (out.isNotEmpty()) pendingSpace = true
            si++
            continue
        }
        if (pendingSpace) {
            out.append(' ')
            pendingSpace = false
            if (out.length >= maxChars) break
        }
        if (Character.isHighSurrogate(ch) && si + 1 < sn && Character.isLowSurrogate(slice[si + 1])) {
            if (out.length + 2 > maxChars) break
            out.append(ch).append(slice[si + 1])
            si += 2
            continue
        }
        out.append(ch)
        si++
    }
    return out.toString().trim()
}

fun isMiloVersionAtLeast(raw: String?, minMajor: Int, minMinor: Int, minPatch: Int): Boolean {
    val clean = raw?.trim()?.removePrefix("v")?.removePrefix("V").orEmpty()
    if (clean.isEmpty()) return false
    val parts = clean.split('.', '-').take(3).mapNotNull { it.toIntOrNull() }
    if (parts.size < 3) return false
    val (maj, min, pat) = Triple(parts[0], parts[1], parts[2])
    if (maj != minMajor) return maj > minMajor
    if (min != minMinor) return min > minMinor
    return pat >= minPatch
}

data class BotReplyQuote(
    val bubbleId: String,
    val senderName: String,
    val excerpt: String,
)

/** WeChat-style merged "聊天记录" payload produced by 合并转发. Each line reads "发送者：内容". */
data class BotForwardRecord(
    val title: String,
    val lines: List<String>,
)

data class BotChatBubble(
    val id: String,
    val isFromUser: Boolean,
    val text: String,
    val timestamp: String,
    val miniProgramTag: String? = null,
    val speakerBotId: String? = null,
    val engineBadge: String? = null,
    val deliveryStatus: BotDeliveryStatus = BotDeliveryStatus.REPLIED,
    val thinkingText: String? = null,
    val activityLabel: String? = null,
    val reactions: List<BotBubbleReaction> = emptyList(),
    val processSteps: List<BotProcessStep> = emptyList(),
    var isProcessExpanded: Boolean = false,
    val approvalCard: BotApprovalCard? = null,
    val questionCard: BotQuestionCard? = null,
    val runDiffCard: BotRunDiffCard? = null,
    val takeoverCard: BotTakeoverCard? = null,
    val isContextResetMarker: Boolean = false,
    val attachments: List<ComposerAttachment> = emptyList(),
    val replyQuote: BotReplyQuote? = null,
    val forwardRecord: BotForwardRecord? = null,
    val proactiveKind: String? = null,
    val createdAtMs: Long = com.nexusai.app.core.SessionTimeFormatter.extractEpochMsFromId(id)
        .takeIf { it > 0L } ?: BotTimeFormat.parseLabelToMillis(timestamp),
)

/**
 * Chat time helpers: seeds carry fuzzy labels ("14:02" / "昨天" / "周二" / "3天前" / "刚刚"),
 * new messages are stamped with the real clock. Separators follow WeChat rules.
 */
object BotTimeFormat {
    const val SEPARATOR_GAP_MS: Long = 5L * 60L * 1000L
    private const val DAY_MS: Long = 24L * 60L * 60L * 1000L
    private val WEEKDAYS = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")
    private val WEEKDAYS_EN = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
    private val MONTHS_EN = arrayOf("", "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    private val TIME_HM_REGEX = Regex("""^(\d{1,2}):(\d{2})$""")
    private val DAYS_AGO_REGEX = Regex("""^(\d+)\s*天前$""")
    private val MINUTES_AGO_REGEX = Regex("""^(\d+)\s*分钟前$""")
    private val HOURS_AGO_REGEX = Regex("""^(\d+)\s*小时前$""")

    /** Returns local epoch day (days since 1970-01-01 in [tz]) without allocating a Calendar. */
    private fun localEpochDay(ms: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Long {
        val localMs = ms + tz.getOffset(ms).toLong()
        return Math.floorDiv(localMs, DAY_MS)
    }

    /**
     * Converts days since 1970-01-01 to packed proleptic Gregorian `(year << 16) | (month << 8) | day`
     * using Howard Hinnant's zero-allocation civil_from_days algorithm.
     */
    private fun civilFromEpochDayPacked(epochDay: Long): Long {
        val z = epochDay + 719468L
        val era = (if (z >= 0L) z else z - 146096L) / 146097L
        val doe = (z - era * 146097L).toInt()
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe.toLong() + era * 400L
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val day = doy - (153 * mp + 2) / 5 + 1
        val month = mp + (if (mp < 10) 3 else -9)
        val year = (y + if (month <= 2) 1L else 0L).toInt()
        return (year.toLong() shl 16) or ((month and 0xFF).toLong() shl 8) or (day and 0xFF).toLong()
    }

    private fun formatHm(hour: Int, minute: Int): String {
        val chars = CharArray(5)
        chars[0] = ('0'.code + hour / 10).toChar()
        chars[1] = ('0'.code + hour % 10).toChar()
        chars[2] = ':'
        chars[3] = ('0'.code + minute / 10).toChar()
        chars[4] = ('0'.code + minute % 10).toChar()
        return String(chars)
    }

    private fun startOfDay(ms: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Long {
        val offsetAtMs = tz.getOffset(ms).toLong()
        val epochDay = Math.floorDiv(ms + offsetAtMs, DAY_MS)
        val utcMidnight = epochDay * DAY_MS
        val guess = utcMidnight - offsetAtMs
        val offsetAtMidnight = tz.getOffset(guess).toLong()
        val cand = utcMidnight - offsetAtMidnight
        if (tz.getOffset(cand).toLong() == offsetAtMidnight) {
            return cand
        }
        // Rare midnight-DST transition fallback (e.g., America/Havana spring-forward at 00:00).
        val c = java.util.Calendar.getInstance(tz)
        c.timeInMillis = ms
        c.set(java.util.Calendar.HOUR_OF_DAY, 0)
        c.set(java.util.Calendar.MINUTE, 0)
        c.set(java.util.Calendar.SECOND, 0)
        c.set(java.util.Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    fun parseLabelToMillis(label: String, nowMs: Long = System.currentTimeMillis()): Long {
        val t = label.trim()
        val tz = java.util.TimeZone.getDefault()
        val today = startOfDay(nowMs, tz)
        TIME_HM_REGEX.matchEntire(t)?.let { m ->
            val h = m.groupValues[1].toInt().coerceIn(0, 23)
            val min = m.groupValues[2].toInt().coerceIn(0, 59)
            val at = today + h * 3_600_000L + min * 60_000L
            // A clock label later than now belongs to yesterday.
            return if (at > nowMs) at - DAY_MS else at
        }
        DAYS_AGO_REGEX.matchEntire(t)?.let { m ->
            return today - m.groupValues[1].toLong() * DAY_MS + 15L * 3_600_000L
        }
        MINUTES_AGO_REGEX.matchEntire(t)?.let { m ->
            return nowMs - m.groupValues[1].toLong() * 60_000L
        }
        HOURS_AGO_REGEX.matchEntire(t)?.let { m ->
            return nowMs - m.groupValues[1].toLong() * 3_600_000L
        }
        when (t) {
            "昨天" -> return today - DAY_MS + 20L * 3_600_000L
            "前天" -> return today - 2 * DAY_MS + 20L * 3_600_000L
        }
        val wd = WEEKDAYS.indexOf(t)
        if (wd >= 0) {
            val todayEpochDay = localEpochDay(nowMs, tz)
            val nowWd = Math.floorMod(todayEpochDay + 4L, 7L).toInt()
            var back = (nowWd - wd + 7) % 7
            if (back < 2) back += 7
            return today - back * DAY_MS + 10L * 3_600_000L
        }
        return nowMs
    }

    /** Label shown in the centered separator pill. */
    fun separatorLabel(ms: Long, nowMs: Long = System.currentTimeMillis()): String {
        val tz = java.util.TimeZone.getDefault()
        val localMs = ms + tz.getOffset(ms).toLong()
        val curEpochDay = Math.floorDiv(localMs, DAY_MS)
        val timeOfDayMs = Math.floorMod(localMs, DAY_MS)
        val hour = (timeOfDayMs / 3_600_000L).toInt()
        val minute = ((timeOfDayMs % 3_600_000L) / 60_000L).toInt()
        val hm = formatHm(hour, minute)

        val nowEpochDay = localEpochDay(nowMs, tz)
        val dayDiff = (nowEpochDay - curEpochDay).toInt()
        if (dayDiff <= 0) return hm
        if (dayDiff == 1) {
            return if (MiloL10n.isEnglish) "Yesterday $hm" else "昨天 $hm"
        }
        if (dayDiff < 7) {
            val wdIdx = Math.floorMod(curEpochDay + 4L, 7L).toInt()
            return if (MiloL10n.isEnglish) "${WEEKDAYS_EN[wdIdx]} $hm" else "${WEEKDAYS[wdIdx]} $hm"
        }

        val curPacked = civilFromEpochDayPacked(curEpochDay)
        val curYear = (curPacked shr 16).toInt()
        val month = ((curPacked shr 8) and 0xFFL).toInt()
        val day = (curPacked and 0xFFL).toInt()
        val nowYear = (civilFromEpochDayPacked(nowEpochDay) shr 16).toInt()

        if (MiloL10n.isEnglish) {
            val moEn = MONTHS_EN.getOrElse(month) { month.toString() }
            return if (curYear == nowYear) {
                "$moEn $day, $hm"
            } else {
                "$moEn $day, $curYear $hm"
            }
        }
        return if (curYear == nowYear) {
            "${month}月${day}日 $hm"
        } else {
            "${curYear}年${month}月${day}日 $hm"
        }
    }

    /** Whether a separator is needed between two consecutive message times. */
    fun needsSeparator(prevMs: Long?, curMs: Long): Boolean {
        if (prevMs == null) return true
        if (curMs - prevMs >= SEPARATOR_GAP_MS) return true
        val tz = java.util.TimeZone.getDefault()
        return localEpochDay(prevMs, tz) != localEpochDay(curMs, tz)
    }
}

enum class BotHistoryFilter(private val labelZh: String, private val labelEn: String) {
    ALL("全部", "All"),
    MEDIA("图片与视频", "Media"),
    FILES("文件", "Files"),
    CODE("代码与变更", "Code & Diffs");

    val label: String get() = L(labelZh, labelEn)
}

data class BotChatHistoryItem(
    val conversationId: String,
    val conversationTitle: String,
    val isGroupConversation: Boolean,
    val topicId: String?,
    val topicTitle: String?,
    val bubble: BotChatBubble,
    val senderName: String,
    val speakerBot: BotContact?,
    val previewText: String,
)

data class BotConversation(
    val botId: String,
    var unreadCount: Int,
    var lastTime: String,
    val messages: MutableList<BotChatBubble>,
    val id: String = "bconv_$botId",
    var title: String = "",
    val kind: BotConvKind = BotConvKind.DIRECT,
    var memberBotIds: List<String> = listOf(botId),
    val hostId: String = "dev_macbook_host",
    val projectId: String? = null,
    var isPinned: Boolean = false,
    var isMuted: Boolean = false,
    var runState: BotRunState = BotRunState.IDLE,
    var liveStatusText: String? = null,
    var liveEmoji: String? = null,
    var liveAction: String? = null,
    var liveEye: String? = null,
    var discussionMode: GroupDiscussionMode = GroupDiscussionMode.MENTION_ONLY,
    val topics: MutableList<BotGroupTopic> = mutableListOf(),
    var activeTopicId: String? = null,
    val tickets: MutableList<BotTicketItem> = mutableListOf(),
    val queuedPrompts: MutableList<BotQueuedPrompt> = mutableListOf(),
    var draftText: String = "",
    var sessionModelOverride: String? = null,
    var sessionEffortOverride: ReasoningEffort? = null,
    var orderSeq: Int = 100,
    var soulPrompt: String = "",
    var hasCustomTitle: Boolean = false,
    val sideChats: MutableList<BotSideChat> = mutableListOf(),
    var activeSideChatId: String? = null,
    var sessionProviderOverride: String? = null,
    var sessionPermissionOverride: ModelPermission? = null,
    var sessionFastModeOverride: Boolean? = null,
    var readSeq: Long = 0L,
    var lastReadBubbleId: String = "",
    var messageSeq: Long = 0L,
    var updatedAtMs: Long = 0L,
) {
    val isInSideChat: Boolean
        get() = kind != BotConvKind.GROUP && activeSideChatId != null && sideChats.any { it.id == activeSideChatId }

    fun activeSideChat(): BotSideChat? =
        if (kind != BotConvKind.GROUP && activeSideChatId != null) {
            sideChats.firstOrNull { it.id == activeSideChatId }
        } else {
            null
        }

    fun activeMessages(): MutableList<BotChatBubble> {
        if (kind == BotConvKind.GROUP && activeTopicId != null) {
            return topics.firstOrNull { it.id == activeTopicId }?.messages ?: messages
        }
        activeSideChat()?.let { return it.messages }
        return messages
    }

    fun currentDraft(): String {
        if (kind == BotConvKind.GROUP && activeTopicId != null) {
            return topics.firstOrNull { it.id == activeTopicId }?.draftText ?: draftText
        }
        activeSideChat()?.let { return it.draftText }
        return draftText
    }

    fun updateCurrentDraft(next: String) {
        if (kind == BotConvKind.GROUP && activeTopicId != null) {
            topics.firstOrNull { it.id == activeTopicId }?.let {
                it.draftText = next
                return
            }
        }
        activeSideChat()?.let {
            it.draftText = next
            return
        }
        draftText = next
    }

    private fun previewTargetMessage(): BotChatBubble? = when {
        kind == BotConvKind.GROUP && topics.isNotEmpty() -> {
            activeMessages().lastOrNull { !it.isContextResetMarker }
                ?: topics.asSequence()
                    .mapNotNull { t -> t.messages.lastOrNull { !it.isContextResetMarker } }
                    .maxByOrNull { it.createdAtMs }
        }
        kind != BotConvKind.GROUP -> {
            messages.lastOrNull { !it.isContextResetMarker }
                ?: sideChats.asSequence()
                    .mapNotNull { s -> s.messages.lastOrNull { !it.isContextResetMarker } }
                    .maxByOrNull { it.createdAtMs }
        }
        else -> messages.lastOrNull { !it.isContextResetMarker }
    }

    fun cleanPreviewBody(): String {
        val last = previewTargetMessage()
        return when {
            last == null -> L("轻触开始对话", "Tap to start chatting")
            last.deliveryStatus == BotDeliveryStatus.REPLYING && last.text.isBlank() -> {
                val raw = last.activityLabel?.takeIf { it.isNotBlank() }
                    ?: liveStatusText?.takeIf { it.isNotBlank() }
                    ?: L("正在输入…", "Typing…")
                MiloL10n.localize(raw)
            }
            last.forwardRecord != null -> L("[聊天记录] ${last.forwardRecord.title}", "[Chat History] ${last.forwardRecord.title}")
            last.approvalCard != null && last.approvalCard.decision == ApprovalDecision.PENDING ->
                MiloL10n.localize(last.approvalCard.title)
            last.takeoverCard != null && !last.takeoverCard.isResolved ->
                MiloL10n.localize(last.takeoverCard.title)
            last.questionCard != null && last.questionCard.selectedOption == null ->
                last.questionCard.question
            else -> NotificationTextSanitizer.stripMarkdownForNotification(compactSingleLinePreview(last.text, maxChars = 480))
                .ifEmpty {
                    last.attachments.firstOrNull()?.let { "[${it.kind.label}] ${it.name}" }
                        ?: L("轻触开始对话", "Tap to start chatting")
                }
        }
    }

    val lastPreview: String
        get() {
            val mainDraft = draftText.trim()
            if (mainDraft.isNotEmpty()) return L("草稿 · $mainDraft", "Draft · $mainDraft")
            val side = activeSideChat()
            val sideDraft = side?.draftText?.trim().orEmpty()
            if (side != null && sideDraft.isNotEmpty()) return L("草稿 [#${side.title}] · $sideDraft", "Draft [#${side.title}] · $sideDraft")
            if (kind == BotConvKind.GROUP) {
                val topicDraft = currentDraft().trim()
                if (topicDraft.isNotEmpty()) return L("草稿 · $topicDraft", "Draft · $topicDraft")
            }
            val last = previewTargetMessage()
            return when {
                last == null -> L("轻触开始对话", "Tap to start chatting")
                last.approvalCard != null && last.approvalCard.decision == ApprovalDecision.PENDING ->
                    L("待批准 · ${last.approvalCard.title}", "Approval · ${MiloL10n.localize(last.approvalCard.title)}")
                last.takeoverCard != null && !last.takeoverCard.isResolved ->
                    L("需接管 · ${last.takeoverCard.title}", "Takeover · ${MiloL10n.localize(last.takeoverCard.title)}")
                last.questionCard != null && last.questionCard.selectedOption == null ->
                    L("待确认 · ${last.questionCard.question}", "Question · ${last.questionCard.question}")
                else -> cleanPreviewBody()
            }
        }
}

data class QuotaSnapshot(
    val planName: String,
    val remainingPercent: Int,
    val fastRequestsRemaining: Int,
    val fastRequestsTotal: Int,
    val tokenBalanceLabel: String,
    val drawingCredits: Int,
    val resetCountdown: String,
    val tokensUsed: Long = 0L,
)

enum class HostOsKind(val label: String) {
    MACOS("macOS"),
    LINUX("Linux"),
    WINDOWS("Windows"),
}

data class ConnectedDevice(
    val id: String,
    val name: String,
    val platform: String,
    val statusLabel: String,
    val isCurrent: Boolean = false,
    val osKind: HostOsKind = HostOsKind.MACOS,
)

enum class PinnableKind {
    FEATURE,
    PROJECT,
}

data class PinnableTile(
    val id: String,
    val title: String,
    val subtitle: String,
    val badge: String,
    val icon: AppIcon,
    val accentColor: Int,
    val kind: PinnableKind,
    val targetId: String,
)

data class MiniProgramItem(
    val id: String,
    val name: String,
    val category: String,
    val summary: String,
    val icon: AppIcon,
    val accentColor: Int,
)

data class PluginExtension(
    val id: String,
    val name: String,
    val description: String,
    val category: String,
    var isEnabled: Boolean,
    val accentColor: Int,
)
