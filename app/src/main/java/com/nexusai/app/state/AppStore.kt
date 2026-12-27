package com.nexusai.app.state

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppTheme
import com.nexusai.app.core.AttachmentMediaPreview
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.NotificationTextSanitizer
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.PinyinIndexer
import com.nexusai.app.core.ResolvedLanguage
import com.nexusai.app.core.SessionTimeFormatter
import com.nexusai.app.core.ThemePalette
import com.nexusai.app.model.AppLanguage
import com.nexusai.app.runtime.DirectStreamRun
import com.nexusai.app.runtime.MobileDirectApiClient
import com.nexusai.app.runtime.MiloHostDiscovery
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.runtime.MiloStreamService
import com.nexusai.app.runtime.MiloSyncListener
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.runtime.WireDeltaPayload
import com.nexusai.app.runtime.WireExecutionSettings
import com.nexusai.app.runtime.WireNotifyEvent
import com.nexusai.app.runtime.WireSnapshotPayload
import com.nexusai.app.runtime.WireTurnPhaseEvent
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import com.nexusai.app.model.ActivityIndicatorState
import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.AttachmentUploadStatus
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotBubbleReaction
import com.nexusai.app.model.BotProactiveMode
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotChatHistoryItem
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotDiffFile
import com.nexusai.app.model.BotForwardRecord
import com.nexusai.app.model.BotGroupTopic
import com.nexusai.app.model.BotHistoryFilter
import com.nexusai.app.model.BotListFilter
import com.nexusai.app.model.BotOverlayForm
import com.nexusai.app.model.BotReplyRhythm
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotQuestionCard
import com.nexusai.app.model.BotQueuedPrompt
import com.nexusai.app.model.BotReplyQuote
import com.nexusai.app.model.BotRoleKind
import com.nexusai.app.model.BotRunDiffCard
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.BotSideChat
import com.nexusai.app.model.BotSubTab
import com.nexusai.app.model.BotTakeoverCard
import com.nexusai.app.model.BotTicketItem
import com.nexusai.app.model.BotTicketStatus
import com.nexusai.app.model.ChatFontScale
import com.nexusai.app.model.GitStatusSummary
import com.nexusai.app.model.ProviderUserConfig
import com.nexusai.app.model.PullRequestSummary
import com.nexusai.app.model.WorkspaceScript
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ChatSubPage
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.ComposerTrackSegment
import com.nexusai.app.model.ConnectedDevice
import com.nexusai.app.model.ContextWindowBreakdown
import com.nexusai.app.model.DockBarItem
import com.nexusai.app.model.DockItemKind
import com.nexusai.app.model.GroupDiscussionMode
import com.nexusai.app.model.HapticConnectStyle
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.model.MidTurnSendMode
import com.nexusai.app.model.MiniProgramItem
import com.nexusai.app.model.MiniProgramScheme
import com.nexusai.app.model.ModelOption
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.PinnableKind
import com.nexusai.app.model.PinnableTile
import com.nexusai.app.model.PluginExtension
import com.nexusai.app.model.ProjectItem
import com.nexusai.app.model.ProviderSubscriptionState
import com.nexusai.app.model.QuotaSnapshot
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.RecentMediaCardItem
import com.nexusai.app.model.ScheduledTaskItem
import com.nexusai.app.model.SearchBotMessageHit
import com.nexusai.app.model.SearchBotScopeFilter
import com.nexusai.app.model.SearchCategory
import com.nexusai.app.model.SearchDocumentHit
import com.nexusai.app.model.SearchFilterOptions
import com.nexusai.app.model.SearchImageHit
import com.nexusai.app.model.SearchImageScopeFilter
import com.nexusai.app.model.SearchImageSource
import com.nexusai.app.model.SearchToolHit
import com.nexusai.app.model.SearchToolKind
import com.nexusai.app.model.SearchToolScopeFilter
import com.nexusai.app.model.SessionModelConfig
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.model.SlashCommandId
import com.nexusai.app.model.SlashCommandOutcome
import com.nexusai.app.model.StudioArtwork
import com.nexusai.app.model.SubAgentStatus
import com.nexusai.app.model.TaskRepeatCadence
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.UserBubblePreset
import com.nexusai.app.model.WorkspaceIsolationMode
import com.nexusai.app.model.WorkspaceSearchResult
import com.nexusai.app.model.WorktreeLocationMode
import com.nexusai.app.model.computeContrastingBubbleTextColor
import com.nexusai.app.model.resolveThemeAccentColor
import com.nexusai.app.model.resolveUserBubbleColors
import com.nexusai.app.model.withAlphaArgb
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.runtime.TransportKind
import java.util.Locale

enum class HostSwitchPhase {
    IDLE,
    CONNECTING,
    SYNCING,
    DONE,
    FAILED,
}

data class HostSwitchProgress(
    val active: Boolean = false,
    val targetHostId: String = "",
    val targetHostName: String = "",
    val targetOsKind: HostOsKind = HostOsKind.MACOS,
    val phase: HostSwitchPhase = HostSwitchPhase.IDLE,
    val progress: Int = 0,
    val detail: String = "",
    val isInstantHotSwap: Boolean = false,
    val seq: Long = 0L,
)

object AppStore {

    const val MAX_DOCK_ITEMS = 6
    const val CORE_CHAT_ID = "dock_chat"
    const val CORE_BOT_ID = "dock_bot"
    const val CORE_PANEL_ID = "dock_panel"
    const val DOCK_CHIEF_ID = "dock_feat_chief"

    private var uidSeq = 0L
    var pendingInChatSearchQuery: String? = null
    var pendingInChatSearchSessionId: String? = null
    internal var explicitlyViewingArchivedSessionId: String? = null

    fun setPendingInChatSearch(sessionId: String, query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) {
            pendingInChatSearchQuery = null
            pendingInChatSearchSessionId = null
            return
        }
        pendingInChatSearchQuery = clean
        pendingInChatSearchSessionId = sessionId
    }

    fun hasPendingInChatSearchFor(sessionId: String): Boolean {
        val q = pendingInChatSearchQuery?.trim()
        if (q.isNullOrEmpty()) return false
        val target = pendingInChatSearchSessionId
        return target == null || target == sessionId
    }

    fun consumePendingInChatSearchFor(sessionId: String): String? {
        val q = pendingInChatSearchQuery?.trim()
        if (q.isNullOrEmpty()) {
            pendingInChatSearchQuery = null
            pendingInChatSearchSessionId = null
            return null
        }
        val target = pendingInChatSearchSessionId
        if (target != null && target != sessionId) {
            if (sessions.none { it.id == target }) {
                pendingInChatSearchQuery = null
                pendingInChatSearchSessionId = null
            }
            return null
        }
        pendingInChatSearchQuery = null
        pendingInChatSearchSessionId = null
        return q
    }

    private fun isActiveSessionValidInList(): Boolean {
        val active = sessions.firstOrNull { it.id == activeSessionId } ?: return false
        return !active.isArchived || active.id == explicitlyViewingArchivedSessionId
    }

    private fun reconcileExplicitlyViewingArchivedSession() {
        val aid = explicitlyViewingArchivedSessionId ?: return
        val viewed = sessions.firstOrNull { it.id == aid && it.id == activeSessionId }
        if (viewed?.isArchived == true) return
        // The root composer switches back to the ordinary standalone selection on restore.
        if (viewed != null && viewed.projectId == null && viewed.parentSessionId == null) {
            lastStandaloneSessionId = viewed.id
        }
        explicitlyViewingArchivedSessionId = null
    }

    private fun nextUid(prefix: String): String {
        uidSeq += 1
        return "${prefix}_${uidSeq}_${System.currentTimeMillis()}"
    }

    val providers: List<String> = listOf(
        "Claude",
        "ChatGPT",
        "Antigravity",
        "DeepSeek",
    )

    fun availableProviders(): List<String> = buildList {
        addAll(providers)
        for (sub in providerSubscriptions) {
            if (sub.provider !in this) add(sub.provider)
        }
        for (opt in modelCatalog) {
            if (opt.provider !in this) add(opt.provider)
        }
    }

    fun isProviderConfigured(provider: String): Boolean {
        val cfg = providerConfigs[provider]
        if (cfg != null && (cfg.hasApiKey || cfg.baseUrl.isNotBlank() || cfg.customModels.isNotEmpty())) {
            return true
        }
        return providerSubscriptions.any { it.provider == provider && it.authenticated }
    }

    fun configuredProvidersForSelector(): List<String> {
        val all = availableProviders()
        val configured = all.filter { isProviderConfigured(it) }
        if (configured.isEmpty()) {
            return providers.filter { isProviderEnabled(it) }.ifEmpty { providers }
        }
        return configured.filter { isProviderEnabled(it) }.ifEmpty { configured }
    }

    val configurableProviders: List<String> = listOf(
        "Claude",
        "ChatGPT",
        "Antigravity",
        "DeepSeek",
        "Ollama",
        "Custom",
    )

    fun estimateTokens(text: String): Int = NativePhysicsEngine.estimateTokens(text)

    val defaultModelCatalog: List<ModelOption> = listOf(
        ModelOption(
            provider = "Claude",
            name = "Claude 4.6 Opus",
            tag = "旗舰深度",
            contextWindowTokens = 200_000,
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.MAX),
            defaultEffort = ReasoningEffort.HIGH,
            supportsFastMode = true,
            fastModeHint = "Claude 极速输出通道，约 2.5x 生成速度",
        ),
        ModelOption(
            provider = "Claude",
            name = "Claude 4.6 Sonnet",
            tag = "主力高速",
            contextWindowTokens = 200_000,
            supportedEfforts = listOf(ReasoningEffort.NONE, ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            defaultEffort = ReasoningEffort.MEDIUM,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "Claude",
            name = "Claude 4.5 Haiku",
            tag = "极致轻量",
            contextWindowTokens = 200_000,
            supportedEfforts = listOf(ReasoningEffort.NONE, ReasoningEffort.LOW, ReasoningEffort.MEDIUM),
            defaultEffort = ReasoningEffort.LOW,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "ChatGPT",
            name = "GPT-5.4 Pro",
            tag = "复杂推理",
            contextWindowTokens = 256_000,
            supportedEfforts = listOf(ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.MAX),
            defaultEffort = ReasoningEffort.HIGH,
            supportsFastMode = true,
            fastModeHint = "ChatGPT Priority 优先算力通道，约 2x 响应速度",
        ),
        ModelOption(
            provider = "ChatGPT",
            name = "GPT-5.4",
            tag = "全能均衡",
            contextWindowTokens = 256_000,
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.MAX),
            defaultEffort = ReasoningEffort.MEDIUM,
            supportsFastMode = true,
            fastModeHint = "ChatGPT Priority 优先算力通道，约 2x 响应速度",
        ),
        ModelOption(
            provider = "ChatGPT",
            name = "o3-pro",
            tag = "深度思考",
            contextWindowTokens = 200_000,
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            defaultEffort = ReasoningEffort.HIGH,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "Antigravity",
            slug = "gemini-4-neon",
            name = "Gemini 4 Neon",
            tag = "旗舰推理",
            contextWindowTokens = 1_000_000,
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            defaultEffort = ReasoningEffort.HIGH,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "Antigravity",
            slug = "gemini-4-carbon",
            name = "Gemini 4 Carbon",
            tag = "均衡主力",
            contextWindowTokens = 1_000_000,
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            defaultEffort = ReasoningEffort.HIGH,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "Antigravity",
            slug = "gemini-4-hydrogen",
            name = "Gemini 4 Hydrogen",
            tag = "多档推理",
            contextWindowTokens = 1_000_000,
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            defaultEffort = ReasoningEffort.MEDIUM,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "Antigravity",
            slug = "gemini-pro-orchestrator",
            name = "Orchestrator (Carbon)",
            tag = "多智能体编排",
            contextWindowTokens = 1_000_000,
            supportedEfforts = emptyList(),
            defaultEffort = ReasoningEffort.NONE,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "Antigravity",
            slug = "gemini-3.8-flash",
            name = "Gemini 3.8 Flash",
            tag = "高速极轻",
            contextWindowTokens = 1_000_000,
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            defaultEffort = ReasoningEffort.MEDIUM,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "Antigravity",
            name = "Gemini 3.1 Pro",
            tag = "超长上下文",
            contextWindowTokens = 1_000_000,
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            defaultEffort = ReasoningEffort.HIGH,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "Antigravity",
            name = "Gemini 3.1 Flash",
            tag = "毫秒响应",
            contextWindowTokens = 1_000_000,
            supportedEfforts = listOf(ReasoningEffort.NONE, ReasoningEffort.MINIMAL, ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            defaultEffort = ReasoningEffort.LOW,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "DeepSeek",
            name = "DeepSeek R2",
            tag = "开源推理",
            contextWindowTokens = 128_000,
            supportedEfforts = listOf(ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.MAX),
            defaultEffort = ReasoningEffort.HIGH,
            supportsFastMode = false,
        ),
        ModelOption(
            provider = "DeepSeek",
            name = "DeepSeek V3.2",
            tag = "代码通用",
            contextWindowTokens = 128_000,
            supportedEfforts = listOf(ReasoningEffort.NONE, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            defaultEffort = ReasoningEffort.MEDIUM,
            supportsFastMode = false,
        ),
    )

    @Volatile private var modelOptionLookupCache: Pair<Map<String, ModelOption>, Map<String, ModelOption>>? = null

    var modelCatalog: List<ModelOption> = defaultModelCatalog
        private set(value) {
            field = value
            modelOptionLookupCache = null
        }

    private val defaultAvailableModels: List<String> = listOf(
        "Claude 4.6 Opus",
        "GPT-5.4 Pro",
        "Gemini 3.1 Pro",
        "DeepSeek R2",
    )

    var availableModels: List<String> = defaultAvailableModels
        private set

    internal fun resetModelCatalogForTests() {
        modelCatalog = defaultModelCatalog
        availableModels = defaultAvailableModels
    }

    var themeMode: ThemeMode = ThemeMode.SYSTEM
        private set

    var systemDarkActive: Boolean = false
        private set

    var hasSyncedSystemDark: Boolean = false
        private set

    /**
     * OS dark-mode state recorded when the user picked a temporary manual LIGHT/DARK override.
     * Whenever the OS transitions away from this baseline (live, backgrounded, or while closed),
     * system appearance takes highest priority and automatically restores ThemeMode.SYSTEM.
     */
    var themeOverrideSystemIsDark: Boolean? = null
        private set

    @Volatile
    private var themeReclaimedDuringRestore: Boolean = false

    var appLanguage: AppLanguage = AppLanguage.ZH_CN
        private set

    var systemLanguage: ResolvedLanguage = ResolvedLanguage.ZH_CN
        private set

    val effectiveLanguage: ResolvedLanguage
        get() = appLanguage.resolve(systemLanguage)

    var emptyGreetingRefreshSeq: Int = 0
        private set

    var sessionEntryScrollSeq: Int = 0
        private set

    var botEntryScrollSeq: Int = 0
        private set

    fun bumpEmptyGreetingRefresh(notify: Boolean = false) {
        emptyGreetingRefreshSeq += 1
        if (notify) {
            notifyChanged(persistChat = false, persistBot = false)
        }
    }

    fun isNightModeConfig(uiMode: Int): Boolean =
        (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    val isDarkMode: Boolean
        get() = when (themeMode) {
            ThemeMode.SYSTEM -> systemDarkActive
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }

    @Volatile
    private var cachedPaletteKey: Long = Long.MIN_VALUE

    @Volatile
    private var cachedPaletteValue: ThemePalette? = null

    val palette: ThemePalette
        get() {
            val dark = isDarkMode
            val preset = userBubblePreset
            val customColor = customUserBubbleColor
            val key = (if (dark) 1L else 0L) or
                ((preset.ordinal.toLong() and 0xFFL) shl 1) or
                (customColor.toLong() shl 10)
            val cached = cachedPaletteValue
            if (cached != null && cachedPaletteKey == key) {
                return cached
            }
            val base = if (dark) AppTheme.Dark else AppTheme.Light
            val (bubbleFill, bubbleText) = resolveUserBubbleColors(
                preset = preset,
                customColor = customColor,
                isDarkTheme = base.isDark,
            )
            val accentColor = resolveThemeAccentColor(
                preset = preset,
                customColor = customColor,
                isDarkTheme = base.isDark,
            )
            val accentSoftColor = withAlphaArgb(accentColor, if (base.isDark) 0x29 else 0x1C)
            val onAccentColor = computeContrastingBubbleTextColor(accentColor)
            val computed = base.copy(
                accent = accentColor,
                accentSoft = accentSoftColor,
                onAccent = onAccentColor,
                botAccent = accentColor,
                userChatBubble = bubbleFill,
                userChatBubbleText = bubbleText,
                wechatBubbleOut = bubbleFill,
                wechatBubbleOutText = bubbleText,
            )
            cachedPaletteValue = computed
            cachedPaletteKey = key
            return computed
        }

    var chatFontScale: ChatFontScale = ChatFontScale.STANDARD
        private set

    var userBubblePreset: UserBubblePreset = UserBubblePreset.OBSIDIAN
        private set

    var customUserBubbleColor: Int = 0xFF2563EB.toInt()
        private set

    var codeWordWrap: Boolean = true
        private set

    var defaultWorkspaceIsolation: WorkspaceIsolationMode = WorkspaceIsolationMode.WORKTREE
        private set

    var defaultProjectsRootPath: String = "~/Workspace"
        private set

    var worktreeLocationMode: WorktreeLocationMode = WorktreeLocationMode.CENTRAL_CACHE
        private set

    var defaultBranchPrefix: String = "feat/"
        private set

    var autoInitGitOnCreate: Boolean = true
        private set

    var autoPullBeforeWorktree: Boolean = true
        private set

    var midTurnSendMode: MidTurnSendMode = MidTurnSendMode.QUEUE
        private set

    var editingSettingsProjectId: String? = null
        private set

    var hapticsEnabled: Boolean = true
        private set

    var hapticConnectStyle: HapticConnectStyle = HapticConnectStyle.MAGNETIC
        private set

    var notifyOnApprovalRequired: Boolean = true
        private set

    var notifyOnTaskComplete: Boolean = true
        private set

    var keepBackgroundStreamAlive: Boolean = true
        private set

    var localCacheBytes: Long = 17_616_076L
        private set

    data class PendingNotificationBanner(
        val title: String,
        val body: String,
        val avatarStyle: BotAvatarStyle? = null,
        val avatarColor: Int? = null,
        val fallbackGlyph: String = "M",
        val target: MiloStreamService.NotificationTarget,
    )

    private var appContext: Context? = null
    private val projectOverviewDrafts = mutableMapOf<String, String>()
    private val projectOverviewAttachments = mutableMapOf<String, List<ComposerAttachment>>()
    private val hostEndpoints = mutableMapOf<String, String>()
    private var lastToastMessage: String? = null
    private var pendingNotificationBanner: PendingNotificationBanner? = null
    private var pendingNotificationTarget: MiloStreamService.NotificationTarget? = null
    private var pendingNotificationTargetAtMs: Long = 0L
    private var hasNotifiedConnectionFailure: Boolean = false
    private var suppressDisconnectToastUntilConnected: Boolean = false
    private var disconnectNoticeRunnable: Runnable? = null
    internal var disconnectToastGraceMs: Long = 3_500L
    private val mainHandler: Handler? = runCatching {
        Looper.getMainLooper()?.let { Handler(it) }
    }.getOrNull()

    private fun postToMain(block: () -> Unit) {
        val h = mainHandler
        if (h != null) h.post(block) else block()
    }

    private fun postToMainDelayed(delayMs: Long, block: () -> Unit) {
        mainHandler?.postDelayed(block, delayMs)
    }

    @Volatile
    var providerConfigs: Map<String, ProviderUserConfig> = emptyMap()
        internal set

    @Volatile
    var activeRelayUrl: String = ""
        private set

    var isRemoteConnected: Boolean = false
        internal set

    @Volatile
    var activeSafetyCode: String = ""
        private set

    @Volatile
    var activeE2EEProtocol: String = ""
        private set

    @Volatile
    var activeTransportLabel: String = ""
        private set

    @Volatile
    var activeHostTunnelUrl: String = ""
        private set

    @Volatile
    var activeHostTailscaleEndpoints: List<String> = emptyList()
        private set

    private var systemConfigCallbacksRegistered: Boolean = false

    fun attachAppContext(context: Context) {
        val ctx = context.applicationContext
        val isFirstAttach = (appContext == null)
        appContext = ctx
        runCatching {
            val sysDark = isNightModeConfig(ctx.resources.configuration.uiMode)
            if (isFirstAttach) {
                systemDarkActive = sysDark
                hasSyncedSystemDark = true
            } else {
                syncSystemDarkMode(sysDark)
            }
            if (!systemConfigCallbacksRegistered) {
                systemConfigCallbacksRegistered = true
                ctx.registerComponentCallbacks(
                    object : ComponentCallbacks {
                        override fun onConfigurationChanged(newConfig: Configuration) {
                            val nextDark = isNightModeConfig(newConfig.uiMode)
                            postToMain { syncSystemDarkMode(nextDark) }
                        }

                        override fun onLowMemory() = Unit
                    },
                )
            }
        }
        if (!isFirstAttach) {
            return
        }
        val prefs = ctx.getSharedPreferences("milo_app_prefs", Context.MODE_PRIVATE)
        loadRecentSearchesFromPrefs(prefs)
        if (!prefs.getBoolean("migrated_clean_v235", false)) {
            // Never unconditionally delete persisted user chat/bot histories during migration.
            prefs.edit().putBoolean("migrated_clean_v235", true).apply()
        }
        activeRelayUrl = prefs.getString("relay_url", "")?.trim().orEmpty()
        loadBotReadWatermarks(ctx)
        initializeCleanProductionStateForDevice(ctx)
        BotPersistence.init(ctx.filesDir)
        ChatPersistence.init(ctx.filesDir)
        if (themeReclaimedDuringRestore) {
            themeReclaimedDuringRestore = false
            ChatPersistence.scheduleSave()
        }
        syncUntouchedBlankSessionsToDefaults(pushRpc = false)
        refreshLocalCacheBytes()
        installRemoteSyncListener()
        MiloRemoteClient.attachAndConnect(ctx, hostEndpoints.values.toList())
        MiloStreamService.setRunning(ctx, keepBackgroundStreamAlive && MiloRemoteClient.isConnected)
    }

    fun resetToCleanProductionStateForTests() {
        defaultProviderName = "Claude"
        defaultModelName = "Claude 4.6 Opus"
        defaultReasoningEffort = ReasoningEffort.HIGH
        defaultModelPermission = ModelPermission.AUTO_EDIT
        defaultFastMode = false
        defaultPlanMode = false
        defaultMultiAgentMode = false
        hasUserExplicitDefaultModel = false
        hasUserExplicitDefaultPermission = false
        botReadWatermarks.clear()
        pendingBotMarkReads.clear()
        initializeCleanProductionStateForDevice(appContext)
    }

    private fun initializeCleanProductionStateForDevice(ctx: Context?) {
        projects.clear()
        sessions.clear()
        sessions.add(
            ChatSession(
                id = "sess_home",
                title = "新对话",
                projectId = null,
                groupLabel = "今天",
                modelName = defaultModelName,
                updatedAt = "刚刚",
                messages = mutableListOf(),
                providerName = defaultProviderName,
                reasoningEffort = defaultReasoningEffort,
                permission = defaultModelPermission,
                fastMode = defaultFastMode,
                planMode = defaultPlanMode,
                multiAgentMode = defaultMultiAgentMode,
            ),
        )
        activeSessionId = "sess_home"
        lastStandaloneSessionId = "sess_home"
        scheduledTasks.clear()
        clearPanelFeaturePreview()
        pinnableTiles.removeAll { it.kind == PinnableKind.PROJECT }
        dockItems.removeAll { it.kind != DockItemKind.CORE_CHAT && it.kind != DockItemKind.CORE_BOT && it.kind != DockItemKind.CORE_PANEL }

        quota = QuotaSnapshot(
            planName = "LOCAL HOST",
            remainingPercent = 100,
            fastRequestsRemaining = 0,
            fastRequestsTotal = 0,
            tokenBalanceLabel = "0",
            drawingCredits = 0,
            resetCountdown = "未连接宿主机",
        )

        hostEndpoints.clear()
        connectedDevices.clear()
        val savedHosts = if (ctx != null) MiloRemoteClient.getSavedPairedHosts() else emptyList()
        savedHosts.forEachIndexed { idx, rec ->
            connectedDevices.add(
                ConnectedDevice(
                    id = rec.id,
                    name = rec.name,
                    platform = "",
                    statusLabel = "已配对",
                    isCurrent = idx == 0,
                    osKind = rec.osKind,
                ),
            )
            if (rec.wsUrl.isNotBlank()) {
                hostEndpoints[rec.id] = rec.wsUrl
            }
        }

        val mobileConfigs = mutableMapOf<String, ProviderUserConfig>()
        if (ctx != null) {
            configurableProviders.forEach { p ->
                MobileDirectApiClient.loadConfig(ctx, p)?.let { cfg -> mobileConfigs[p] = cfg }
            }
        }
        providerConfigs = mobileConfigs
        providerSubscriptions.clear()
        providerSubscriptions.addAll(
            listOf(
                buildCleanSubscription("Claude", "Claude Code CLI", "CLI", mobileConfigs["Claude"]),
                buildCleanSubscription("ChatGPT", "Codex CLI", "CLI", mobileConfigs["ChatGPT"]),
                buildCleanSubscription("Antigravity", "Antigravity CLI", "CLI", mobileConfigs["Antigravity"]),
                buildCleanSubscription("DeepSeek", "API", "API", mobileConfigs["DeepSeek"]),
                buildCleanSubscription("Ollama", "Ollama Local", "Local", mobileConfigs["Ollama"]),
                buildCleanSubscription("Custom", "OpenAI Compatible", "API", mobileConfigs["Custom"]),
            ),
        )
        reconcileUnconfiguredDefaultAndBlankSessions()

        val defaultHostId = currentHostId().ifBlank { "dev_macbook_host" }
        bots.clear()
        bots.addAll(buildCleanCoworkers(defaultHostId))
        botConversations.clear()
        botConversations.addAll(
            listOf(
                BotConversation(
                    botId = "bot_chief",
                    unreadCount = 0,
                    lastTime = "刚刚",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bc_clean_chief",
                            isFromUser = false,
                            text = "幕僚长已就绪。连接你的电脑或直接描述目标，我将拆解并通过宿主机真实工作区执行。",
                            timestamp = "刚刚",
                            speakerBotId = "bot_chief",
                            engineBadge = "Claude 4.6 Opus",
                        ),
                    ),
                    id = "bconv_chief",
                    title = "幕僚长工作台",
                    kind = BotConvKind.DISPATCHER,
                    memberBotIds = listOf("bot_chief"),
                    hostId = defaultHostId,
                    runState = BotRunState.IDLE,
                    orderSeq = 600,
                    soulPrompt = bots[0].soulPrompt,
                ),
                BotConversation(
                    botId = "bot_arch",
                    unreadCount = 0,
                    lastTime = "刚刚",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bc_clean_arch",
                            isFromUser = false,
                            text = "代码架构师已就绪，可执行重构分析、静态检查与多代理协调。",
                            timestamp = "刚刚",
                            speakerBotId = "bot_arch",
                            engineBadge = "Claude 4.6 Opus",
                        ),
                    ),
                    id = "bconv_arch",
                    title = "架构设计",
                    kind = BotConvKind.DIRECT,
                    memberBotIds = listOf("bot_arch"),
                    hostId = defaultHostId,
                    runState = BotRunState.IDLE,
                    orderSeq = 590,
                    soulPrompt = bots[1].soulPrompt,
                ),
                BotConversation(
                    botId = "bot_git",
                    unreadCount = 0,
                    lastTime = "刚刚",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bc_clean_git",
                            isFromUser = false,
                            text = "PR 审查助手已就绪，随时审查宿主机工作区 Git Diff、分支与提交推送。",
                            timestamp = "刚刚",
                            speakerBotId = "bot_git",
                            engineBadge = "Claude 4.6 Opus",
                        ),
                    ),
                    id = "bconv_git",
                    title = "PR 审查",
                    kind = BotConvKind.DIRECT,
                    memberBotIds = listOf("bot_git"),
                    hostId = defaultHostId,
                    runState = BotRunState.IDLE,
                    orderSeq = 580,
                    soulPrompt = bots[2].soulPrompt,
                ),
                BotConversation(
                    botId = "bot_ui",
                    unreadCount = 0,
                    lastTime = "刚刚",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bc_clean_ui",
                            isFromUser = false,
                            text = "视觉设计导师已就绪，可协助梳理交互细节与界面验收清单。",
                            timestamp = "刚刚",
                            speakerBotId = "bot_ui",
                            engineBadge = "GPT-5.4 Pro",
                        ),
                    ),
                    id = "bconv_ui",
                    title = "视觉细节",
                    kind = BotConvKind.DIRECT,
                    memberBotIds = listOf("bot_ui"),
                    hostId = defaultHostId,
                    runState = BotRunState.IDLE,
                    orderSeq = 570,
                    soulPrompt = bots[3].soulPrompt,
                ),
            ),
        )
        syncBotBadge()
        localCacheBytes = 0L
    }

    private fun buildCleanSubscription(
        provider: String,
        cliLabel: String,
        planLabel: String,
        cfg: ProviderUserConfig?,
    ): ProviderSubscriptionState {
        val hasMobileKey = cfg?.hasApiKey == true || !cfg?.baseUrl.isNullOrBlank()
        return ProviderSubscriptionState(
            provider = provider,
            cliLabel = cliLabel,
            planLabel = if (hasMobileKey) "$planLabel · 移动端直连" else planLabel,
            windowRemainingPercent = if (hasMobileKey) 100 else 0,
            windowResetLabel = if (hasMobileKey) "移动端 API Key 已配置" else "未检测 / 点击配置",
            isEnabled = true,
            authenticated = hasMobileKey,
            versionLabel = "",
            authDetail = if (hasMobileKey) "移动端直连" else "",
        )
    }

    private fun buildCleanCoworkers(defaultHostId: String = "dev_macbook_host"): List<BotContact> = listOf(
        BotContact(
            id = "bot_chief",
            name = "幕僚长",
            roleTag = "目标拆解与调度",
            category = "星标助手",
            model = "Claude 4.6 Opus",
            avatarColor = BotAvatarStyle.WISE_OWL.defaultColor,
            avatarGlyph = "帅",
            isStarred = true,
            statusText = "随时待命",
            handle = "@chief",
            hostId = defaultHostId,
            providerName = "Claude",
            fallbackModel = "GPT-5.4 Pro",
            effort = ReasoningEffort.MAX,
            permission = ModelPermission.AUTO_EDIT,
            roleKind = BotRoleKind.DISPATCHER,
            workspacePath = "~/Workspace",
            runState = BotRunState.IDLE,
            skills = mutableListOf("工单拆解", "多引擎派发", "结果汇总", "Git 审查"),
            memories = mutableListOf(),
            authorizedPeerIds = mutableListOf("bot_arch", "bot_git", "bot_ui"),
            avatarStyle = BotAvatarStyle.WISE_OWL,
            soulPrompt = "负责接收你的高层目标，先厘清架构与模块边界，再拆解为可独立验证的子工单派发给各专业助手，并汇总最终验收结论。",
            memoryMarkdown = buildSeedMemoryMarkdown("目标拆解与调度", "~/Workspace", emptyList()),
        ),
        BotContact(
            id = "bot_arch",
            name = "代码架构师",
            roleTag = "系统与重构",
            category = "星标助手",
            model = "Claude 4.6 Opus",
            avatarColor = BotAvatarStyle.KITSUNE_FOX.defaultColor,
            avatarGlyph = "构",
            isStarred = true,
            statusText = "随时待命",
            handle = "@arch",
            hostId = defaultHostId,
            providerName = "Claude",
            fallbackModel = "GPT-5.4 Pro",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.AUTO_EDIT,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "~/Workspace",
            runState = BotRunState.IDLE,
            skills = mutableListOf("系统架构", "性能调优", "Worktree 管理"),
            memories = mutableListOf(),
            authorizedPeerIds = mutableListOf("bot_chief", "bot_git"),
            avatarStyle = BotAvatarStyle.KITSUNE_FOX,
            soulPrompt = "专注核心系统架构设计、性能调优与渲染管线重构，坚持最小改动原则与实测验证。",
            memoryMarkdown = buildSeedMemoryMarkdown("系统与重构", "~/Workspace", emptyList()),
        ),
        BotContact(
            id = "bot_git",
            name = "PR 审查助手",
            roleTag = "变更检查",
            category = "研发与工程",
            model = "Claude 4.6 Opus",
            avatarColor = BotAvatarStyle.RACCOON_BANDIT.defaultColor,
            avatarGlyph = "审",
            isStarred = true,
            statusText = "随时待命",
            handle = "@review",
            hostId = defaultHostId,
            providerName = "Claude",
            fallbackModel = "DeepSeek R2",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.APPROVAL,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "~/Workspace",
            runState = BotRunState.IDLE,
            skills = mutableListOf("Run Diff 审查", "静态检查", "构建验收"),
            memories = mutableListOf(),
            authorizedPeerIds = mutableListOf("bot_chief", "bot_arch"),
            avatarStyle = BotAvatarStyle.RACCOON_BANDIT,
            soulPrompt = "严格把关每一次代码变更、静态检查与构建验收，涉及远端推送或高风险操作前必须征得你的明确批准。",
            memoryMarkdown = buildSeedMemoryMarkdown("变更检查", "~/Workspace", emptyList()),
        ),
        BotContact(
            id = "bot_ui",
            name = "视觉设计导师",
            roleTag = "排版与交互",
            category = "星标助手",
            model = "GPT-5.4 Pro",
            avatarColor = BotAvatarStyle.AXOLOTL_GILL.defaultColor,
            avatarGlyph = "美",
            isStarred = false,
            statusText = "随时待命",
            handle = "@design",
            hostId = defaultHostId,
            providerName = "ChatGPT",
            fallbackModel = "Claude 4.6 Opus",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.AUTO_EDIT,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "~/Workspace",
            runState = BotRunState.IDLE,
            skills = mutableListOf("Quiet Luxury 规范", "排版细节", "微触感设计"),
            memories = mutableListOf(),
            authorizedPeerIds = mutableListOf("bot_chief", "bot_arch"),
            avatarStyle = BotAvatarStyle.AXOLOTL_GILL,
            soulPrompt = "把控极简审美、字号层级、留白呼吸感与流畅动效，保持界面一致性与高可用性。",
            memoryMarkdown = buildSeedMemoryMarkdown("排版与交互", "~/Workspace", emptyList()),
        ),
    )

    internal fun installRemoteSyncListener() {
        MiloRemoteClient.setListener(
            object : MiloSyncListener {
                override fun onSnapshotReceived(snapshot: WireSnapshotPayload) {
                    applyRemoteSnapshot(snapshot)
                }

                override fun onDeltaReceived(delta: WireDeltaPayload) {
                    applyRemoteDelta(delta)
                }

                override fun onNotifyReceived(event: WireNotifyEvent) {
                    handleIncomingNotify(event)
                }

                override fun onTurnPhaseReceived(event: WireTurnPhaseEvent) {
                    dispatchTurnPhaseEvent(event)
                }

                override fun onConnectionChanged(connected: Boolean, activeUrl: String?, serverId: String?, rttMs: Long?) {
                    handleRemoteConnectionStateChange(connected, activeUrl, serverId, rttMs)
                }

                override fun onStandbySnapshotReceived(snapshot: WireSnapshotPayload) {
                    cacheStandbySnapshot(snapshot)
                }

                override fun onStandbyStateChanged() {
                    refreshStandbyBadgesInConnectedDevices()
                    notifyChanged(persistChat = false, persistBot = false)
                }

                override fun onSyncCatchUpCompleted(serverId: String?) {
                    isRemoteConnected = true
                    cancelDisconnectNoticeTimer()
                    hasNotifiedConnectionFailure = false
                    suppressDisconnectToastUntilConnected = false
                    val prev = hostSwitchProgress
                    completeHostSwitchOnSnapshot(serverId)
                    if (hostSwitchProgress != prev) {
                        notifyChanged(persistChat = false, persistBot = false)
                    }
                }

                override fun onAutoConnectFailed(hostName: String?) {
                    handleAutoConnectFailure(hostName)
                }
            },
        )
    }

    private fun cancelDisconnectNoticeTimer() {
        disconnectNoticeRunnable?.let { mainHandler?.removeCallbacks(it) }
        disconnectNoticeRunnable = null
    }

    private fun hasPairedHostForFailureNotice(): Boolean =
        MiloRemoteClient.getSavedPairedHosts().isNotEmpty()

    private fun formatNotConnectedToast(hostName: String?): String {
        val candidate = hostName?.trim()?.takeIf { it.isNotEmpty() }
            ?: connectedDevices.firstOrNull { it.isCurrent }?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: MiloRemoteClient.getSavedPairedHosts().firstOrNull()?.name?.trim()?.takeIf { it.isNotEmpty() }
        return if (!candidate.isNullOrEmpty()) {
            L("未连接到「$candidate」", "Not connected to \"$candidate\"")
        } else {
            L("未连接到电脑", "Not connected to computer")
        }
    }

    private fun emitConnectionFailureToastOnce(hostName: String?, hasPairedHostsOverride: Boolean? = null) {
        val hasPaired = hasPairedHostsOverride ?: hasPairedHostForFailureNotice()
        if (isRemoteConnected ||
            hostSwitchProgress.active ||
            suppressDisconnectToastUntilConnected ||
            hasNotifiedConnectionFailure ||
            !isAppInForeground ||
            !hasPaired
        ) {
            return
        }
        hasNotifiedConnectionFailure = true
        lastToastMessage = formatNotConnectedToast(hostName)
        notifyChanged(persistChat = false, persistBot = false)
    }

    internal fun handleRemoteConnectionStateChange(
        connected: Boolean,
        activeUrl: String?,
        serverId: String?,
        rttMs: Long?,
        hasPairedHostsOverride: Boolean? = null,
    ) {
        val wasConnected = isRemoteConnected
        val prevHostName = connectedDevices.firstOrNull { it.isCurrent }?.name
        isRemoteConnected = connected
        if (connected) {
            cancelDisconnectNoticeTimer()
            hasNotifiedConnectionFailure = false
            suppressDisconnectToastUntilConnected = false
            activeSafetyCode = MiloRemoteClient.activeSafetyCode
            activeE2EEProtocol = MiloRemoteClient.activeE2EEProtocol
            activeTransportLabel = MiloRemoteClient.activeTransportKind.label
            val curIdx = connectedDevices.indexOfFirst { it.isCurrent }
            if (curIdx >= 0) {
                val rttLabel = if (rttMs != null) "${rttMs}ms · $activeTransportLabel" else activeTransportLabel
                connectedDevices[curIdx] = connectedDevices[curIdx].copy(statusLabel = rttLabel)
            }
            refreshStandbyBadgesInConnectedDevices()
            advanceHostSwitchOnConnected(serverId, rttMs)
            flushPendingBotMarkReads()
            val hostLabel = connectedDevices.firstOrNull { it.isCurrent }?.name.orEmpty()
            appContext?.let { MiloStreamService.setRunning(it, keepBackgroundStreamAlive, hostLabel) }
        } else {
            activeTransportLabel = ""
            appContext?.let { MiloStreamService.setRunning(it, false) }
            val hasPaired = hasPairedHostsOverride ?: hasPairedHostForFailureNotice()
            if (hostSwitchProgress.active || suppressDisconnectToastUntilConnected || !hasPaired) {
                cancelDisconnectNoticeTimer()
            } else if (wasConnected && isAppInForeground) {
                cancelDisconnectNoticeTimer()
                val delay = disconnectToastGraceMs
                if (delay <= 0L) {
                    emitConnectionFailureToastOnce(prevHostName, hasPairedHostsOverride)
                } else {
                    val h = mainHandler
                    if (h != null) {
                        val r = Runnable {
                            disconnectNoticeRunnable = null
                            emitConnectionFailureToastOnce(prevHostName, hasPairedHostsOverride)
                        }
                        disconnectNoticeRunnable = r
                        h.postDelayed(r, delay)
                    }
                }
            }
        }
        notifyChanged()
    }

    internal fun handleAutoConnectFailure(hostName: String?, hasPairedHostsOverride: Boolean? = null) {
        cancelDisconnectNoticeTimer()
        emitConnectionFailureToastOnce(hostName, hasPairedHostsOverride)
    }

    internal fun resetConnectionFailureNoticeStateForTests() {
        cancelDisconnectNoticeTimer()
        clearHostSwitchProgressForTests()
        hasNotifiedConnectionFailure = false
        suppressDisconnectToastUntilConnected = false
        disconnectToastGraceMs = 3_500L
        lastToastMessage = null
    }

    internal fun currentLastStandaloneSessionId(): String = lastStandaloneSessionId

    val localCacheSizeLabel: String
        get() = when {
            localCacheBytes <= 0L -> "0 MB"
            localCacheBytes < 1_048_576L -> "${(localCacheBytes / 1024L).coerceAtLeast(1L)} KB"
            else -> String.format(Locale.US, "%.1f MB", localCacheBytes / 1_048_576.0)
        }

    var activeDockId: String = CORE_CHAT_ID
        private set

    sealed class BotNavEntry {
        data class Chat(val conversationId: String) : BotNavEntry()
        data class BotProfile(val botId: String) : BotNavEntry()
        data class GroupProfile(val conversationId: String) : BotNavEntry()
        data class Form(val form: BotOverlayForm) : BotNavEntry()
    }

    private val botNavStack = ArrayDeque<BotNavEntry>()

    fun topBotNavEntry(): BotNavEntry? = botNavStack.lastOrNull()

    fun underBotNavEntry(): BotNavEntry? = botNavStack.getOrNull(botNavStack.size - 2)

    fun botNavStackDepth(): Int = botNavStack.size

    var activeBotSubTab: BotSubTab = BotSubTab.MESSAGES
        private set

    val isDockedChiefTabActive: Boolean
        get() = activeDockId == DOCK_CHIEF_ID && botNavStack.isEmpty()

    val activeBotConversationId: String?
        get() = (botNavStack.lastOrNull() as? BotNavEntry.Chat)?.conversationId
            ?: if (isDockedChiefTabActive) currentChiefConversationId() else null

    private var pendingBotJumpConvId: String? = null
    private var pendingBotJumpBubbleId: String? = null

    val viewingBotProfileId: String?
        get() = when (val top = botNavStack.lastOrNull()) {
            is BotNavEntry.BotProfile -> top.botId
            is BotNavEntry.Chat -> (botNavStack.getOrNull(botNavStack.size - 2) as? BotNavEntry.BotProfile)?.botId
            else -> null
        }

    val viewingGroupProfileConvId: String?
        get() = when (val top = botNavStack.lastOrNull()) {
            is BotNavEntry.GroupProfile -> top.conversationId
            is BotNavEntry.Chat -> (botNavStack.getOrNull(botNavStack.size - 2) as? BotNavEntry.GroupProfile)?.conversationId
            else -> null
        }

    val activeBotOverlayForm: BotOverlayForm?
        get() = (botNavStack.lastOrNull() as? BotNavEntry.Form)?.form

    val botReturnToProfileOnBack: Boolean
        get() = botNavStack.lastOrNull() is BotNavEntry.Chat &&
            botNavStack.getOrNull(botNavStack.size - 2).let {
                it is BotNavEntry.BotProfile || it is BotNavEntry.GroupProfile
            }

    val botReturnToChatIdOnProfileBack: String?
        get() {
            val profIdx = botNavStack.indexOfLast { it is BotNavEntry.BotProfile || it is BotNavEntry.GroupProfile }
            if (profIdx <= 0) return null
            for (i in profIdx - 1 downTo 0) {
                val e = botNavStack[i]
                if (e is BotNavEntry.Chat) return e.conversationId
            }
            return null
        }

    val botReturnToGroupProfileConvIdOnBack: String?
        get() {
            val idx = botNavStack.indexOfLast { it is BotNavEntry.BotProfile }
            if (idx <= 0) return null
            return (botNavStack[idx - 1] as? BotNavEntry.GroupProfile)?.conversationId
        }

    var lastBotExitWasBack: Boolean = false
        private set

    var botListFilter: BotListFilter = BotListFilter.ALL
        private set

    var botSearchQuery: String = ""
        private set

    var showOtherDevices: Boolean = false
        private set

    val isBotChatForeground: Boolean
        get() = botNavStack.lastOrNull() is BotNavEntry.Chat || isDockedChiefTabActive

    val isBotProfileForeground: Boolean
        get() = botNavStack.lastOrNull().let {
            it is BotNavEntry.BotProfile || it is BotNavEntry.GroupProfile || it is BotNavEntry.Form
        }

    val isBotPushedActive: Boolean
        get() = botNavStack.isNotEmpty()

    fun willBotPopExitPushedStack(): Boolean = botNavStack.size <= 1

    fun canPopInnerBotStack(): Boolean = botNavStack.size > 1

    var chatSubPage: ChatSubPage = ChatSubPage.CHAT
        private set

    var settingsRoute: SettingsRoute = SettingsRoute.ROOT
        private set

    private var currentViewingProjectId: String? = null

    var returnToProjectsHubOnBack: Boolean = false
        private set

    var lastExitWasBack: Boolean = false
        private set

    val viewingProjectId: String?
        get() = if (chatSubPage == ChatSubPage.PROJECT_OVERVIEW) currentViewingProjectId else null

    val isPushedSubPageActive: Boolean
        get() {
            if (chatSubPage != ChatSubPage.CHAT) return true
            val cur = activeSession()
            return cur.projectId != null || cur.parentSessionId != null
        }

    fun willPopExitPushedStack(): Boolean = when (chatSubPage) {
        ChatSubPage.PROJECTS_HUB, ChatSubPage.SCHEDULED_TASKS -> true
        ChatSubPage.SETTINGS -> settingsRoute.parent == null
        ChatSubPage.PROJECT_OVERVIEW -> !returnToProjectsHubOnBack
        ChatSubPage.CHAT -> {
            val cur = activeSession()
            val parent = parentSessionFor(cur)
            if (parent != null) {
                parent.projectId == null && parent.parentSessionId == null
            } else {
                cur.projectId == null || activePinnedProjectId() == cur.projectId
            }
        }
    }

    var defaultProviderName: String = "Claude"
        private set

    var defaultModelName: String = "Claude 4.6 Opus"
        private set

    var defaultReasoningEffort: ReasoningEffort = ReasoningEffort.HIGH
        private set

    var defaultModelPermission: ModelPermission = ModelPermission.AUTO_EDIT
        private set

    var defaultFastMode: Boolean = false
        private set

    var defaultPlanMode: Boolean = false
        private set

    var defaultMultiAgentMode: Boolean = false
        private set

    var hasUserExplicitDefaultModel: Boolean = false
        internal set

    var hasUserExplicitDefaultPermission: Boolean = false
        internal set

    var miniProgramScheme: MiniProgramScheme = MiniProgramScheme.DUAL_ACTIVE
        private set

    var activeMiniProgram: MiniProgramItem? = null
        private set

    var previewFeatureTile: PinnableTile? = null
        private set

    var lastPanelPreviewExitWasBack: Boolean = false
        private set

    private fun clearPanelFeaturePreview(wasBack: Boolean = false) {
        previewFeatureTile = null
        lastPanelPreviewExitWasBack = wasBack
    }

    fun activePinnedProjectId(): String? =
        dockItems.firstOrNull { it.id == activeDockId && it.kind == DockItemKind.PINNED_PROJECT }?.targetId

    fun isPushedWorkspaceDockActive(): Boolean {
        if (!isPushedSubPageActive) return false
        if (activeDockId == CORE_CHAT_ID) return true
        if (activeDockId == "dock_feat_projects") return true
        if (activePinnedProjectId() != null) return true
        if (activeDockId == CORE_PANEL_ID && previewFeatureTile?.targetId == "feat_projects") return true
        return false
    }

    val dockItems: MutableList<DockBarItem> = mutableListOf(
        DockBarItem(
            id = CORE_CHAT_ID,
            title = "会话",
            icon = AppIcon.CHAT,
            kind = DockItemKind.CORE_CHAT,
            accentColor = 0xFF0D0D0D.toInt(),
        ),
        DockBarItem(
            id = CORE_BOT_ID,
            title = "Bot",
            icon = AppIcon.BOT,
            kind = DockItemKind.CORE_BOT,
            accentColor = 0xFF07C160.toInt(),
            badgeCount = 5,
        ),
        DockBarItem(
            id = CORE_PANEL_ID,
            title = "面板",
            icon = AppIcon.PANEL,
            kind = DockItemKind.CORE_PANEL,
            accentColor = 0xFF4F46E5.toInt(),
        ),
    )

    val projects: MutableList<ProjectItem> = mutableListOf(
        ProjectItem(
            id = "proj_nexus",
            name = "new-app-ai",
            branch = "main",
            subtitle = "移动端核心交互工程",
            accentColor = 0xFF1F6F58.toInt(),
            isPinned = true,
            workspacePath = "~/Workspace/new-app-ai",
        ),
        ProjectItem(
            id = "proj_t3",
            name = "milo-mobile-demo",
            branch = "feat/dock",
            subtitle = "多项目工作区同步",
            accentColor = 0xFF4338CA.toInt(),
            isPinned = false,
            workspacePath = "~/Workspace/milo-mobile-demo",
        ),
        ProjectItem(
            id = "proj_bot",
            name = "bot-runtime",
            branch = "release",
            subtitle = "Bot 消息推送与编排",
            accentColor = 0xFF2B6CB0.toInt(),
            isPinned = false,
            workspacePath = "~/Workspace/bot-runtime",
        ),
    )

    val sessions: MutableList<ChatSession> = mutableListOf(
        ChatSession(
            id = "sess_home",
            title = "新对话",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = "刚刚",
            messages = mutableListOf(),
            providerName = "Claude",
            reasoningEffort = ReasoningEffort.HIGH,
        ),
        ChatSession(
            id = "sess_1",
            title = "极简三底栏交互规范与动效节奏",
            projectId = "proj_nexus",
            groupLabel = "new-app-ai",
            modelName = "Claude 4.6 Opus",
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage(
                    id = "m1",
                    isUser = true,
                    text = "帮我把项目会话、Bot 双底栏和可拖拽工具面板整合成一套克制、耐看的移动前端。",
                    timestamp = "14:02",
                ),
                ChatMessage(
                    id = "m2",
                    isUser = false,
                    text = """
                        核心视觉与交互规范已收束为三层结构：

                        - **液态玻璃浮顶**：项目名与操作按钮悬浮于内容流上方，滚动时柔和虚化。
                        - **框内直切模型**：点按输入框胶囊即可切换 `Claude`、`ChatGPT`、`Antigravity` 订阅与推理强度。
                        - **磁吸自定义底栏**：从「面板」长按工具方块即可吸附固定到主底栏。

                        > 全链路由 `WindowInsetsAnimationCompat` 驱动单时钟零重排动效，保持 120Hz 跟手度。
                    """.trimIndent(),
                    timestamp = "14:02",
                    codeSnippet = "struct DockSlot {\n    int index;\n    float targetOffsetPx;\n    bool isMagneticActive;\n};",
                    codeLanguage = "C++20",
                    modelTag = "Claude · Claude 4.6 Opus · 推理:高",
                    providerName = "Claude",
                    modelName = "Claude 4.6 Opus",
                    effortLabel = "高",
                ),
            ),
            providerName = "Claude",
            reasoningEffort = ReasoningEffort.HIGH,
        ),
        ChatSession(
            id = "sess_2",
            title = "列表滑动与圆角阴影层级规范",
            projectId = "proj_nexus",
            groupLabel = "new-app-ai",
            modelName = "GPT-5.4 Pro",
            updatedAt = "进行中",
            messages = mutableListOf(
                ChatMessage(
                    id = "m3",
                    isUser = true,
                    text = "怎样让卡片在浅灰底色上显得高级而不杂乱？",
                    timestamp = "13:10",
                ),
                ChatMessage(
                    id = "m4",
                    isUser = false,
                    text = """
                        ## 极简浅灰与纯净白分层

                        - 收掉高饱和彩色描边，主内容统一使用纯白卡片配 **`0.5dp` 浅灰发丝线**与柔和漫射阴影。
                        - 顶部导航栏采用带折射高光的液态玻璃胶囊，突出内容呼吸感。
                    """.trimIndent(),
                    timestamp = "13:10",
                    modelTag = "ChatGPT · GPT-5.4 Pro · 推理:高",
                    providerName = "ChatGPT",
                    modelName = "GPT-5.4 Pro",
                    effortLabel = "高",
                ),
            ),
            providerName = "ChatGPT",
            reasoningEffort = ReasoningEffort.HIGH,
            isRunning = true,
        ),
        ChatSession(
            id = "sess_5",
            title = "WindowInsets 动画与零重排优化",
            projectId = "proj_nexus",
            groupLabel = "new-app-ai",
            modelName = "Claude 4.6 Sonnet",
            updatedAt = "昨天",
            messages = mutableListOf(
                ChatMessage(
                    id = "m13",
                    isUser = true,
                    text = "为什么收起键盘时底部文本框动画不能用 AutoTransition？",
                    timestamp = "昨天",
                ),
                ChatMessage(
                    id = "m14",
                    isUser = false,
                    text = "`TransitionManager` 会在每一帧触发 Measure/Layout 重排，导致界面滞后于系统输入法；改用单时钟 `WindowInsetsAnimationCompat` 直接驱动 GPU `translationY` 与 `Outline` 即可做到严格 1:1 贴合。",
                    timestamp = "昨天",
                    modelTag = "Claude · Claude 4.6 Sonnet · 推理:中",
                    providerName = "Claude",
                    modelName = "Claude 4.6 Sonnet",
                    effortLabel = "中",
                ),
            ),
            providerName = "Claude",
            reasoningEffort = ReasoningEffort.MEDIUM,
            isPinned = true,
            hasUnreadCompletion = true,
        ),
        ChatSession(
            id = "sess_6",
            title = "会话节点分叉与跨项目迁移流程",
            projectId = "proj_nexus",
            groupLabel = "new-app-ai",
            modelName = "Gemini 3.1 Pro",
            updatedAt = "前天",
            messages = mutableListOf(
                ChatMessage(
                    id = "m15",
                    isUser = true,
                    text = "分叉对话时如何让用户选择延续当前项目还是切去新建项目？",
                    timestamp = "前天",
                ),
                ChatMessage(
                    id = "m16",
                    isUser = false,
                    text = "每条回复底部提供 **「分叉」** 入口，触发底部面板后即可选择 `分叉到当前项目新会话` 或 `分叉并迁移至新项目`，一键切片生成独立分支上下文。",
                    timestamp = "前天",
                    modelTag = "Antigravity · Gemini 3.1 Pro · 推理:高",
                    providerName = "Antigravity",
                    modelName = "Gemini 3.1 Pro",
                    effortLabel = "高",
                ),
            ),
            providerName = "Antigravity",
            reasoningEffort = ReasoningEffort.HIGH,
        ),
        ChatSession(
            id = "sess_3",
            title = "底部悬浮栏磁吸插槽过渡",
            projectId = "proj_t3",
            groupLabel = "milo-mobile-demo",
            modelName = "Claude 4.6 Opus",
            updatedAt = "昨天",
            messages = mutableListOf(
                ChatMessage(
                    id = "m5",
                    isUser = true,
                    text = "拖拽卡片靠近底栏时怎么给用户清晰落点？",
                    timestamp = "昨天",
                ),
                ChatMessage(
                    id = "m6",
                    isUser = false,
                    text = "当手指进入底栏上方磁吸区时，实时计算最近插槽并让周围图标顺滑让位，伴随一次干脆的线性马达 tick 反馈即可完成固定。",
                    timestamp = "昨天",
                    modelTag = "Claude · Claude 4.6 Opus · 推理:中",
                    providerName = "Claude",
                    modelName = "Claude 4.6 Opus",
                    effortLabel = "中",
                ),
            ),
            providerName = "Claude",
            reasoningEffort = ReasoningEffort.MEDIUM,
            hasUnreadCompletion = true,
        ),
        ChatSession(
            id = "sess_4",
            title = "Bot 增量会话状态同步",
            projectId = "proj_bot",
            groupLabel = "bot-runtime",
            modelName = "Gemini 3.1 Pro",
            updatedAt = "3天前",
            messages = mutableListOf(
                ChatMessage(
                    id = "m7",
                    isUser = true,
                    text = "Bot 消息列表如何兼顾未读数提示与简洁视觉？",
                    timestamp = "3天前",
                ),
                ChatMessage(
                    id = "m8",
                    isUser = false,
                    text = "头像使用 `12dp` 圆角矩形搭配右上角计数胶囊，正文单行截断配合 `74dp` 左侧缩进分隔线，信息密度适中且克制耐看。",
                    timestamp = "3天前",
                    modelTag = "Antigravity · Gemini 3.1 Pro · 推理:高",
                    providerName = "Antigravity",
                    modelName = "Gemini 3.1 Pro",
                    effortLabel = "高",
                ),
            ),
            providerName = "Antigravity",
            reasoningEffort = ReasoningEffort.HIGH,
        ),
        ChatSession(
            id = "sess_free_multi",
            title = "多 Agent 协同：渲染管线与并发审查",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage(
                    id = "m_multi_u1",
                    isUser = true,
                    text = "请启动多 Agent 协同，并行排查会话列表滚动卡顿原因，给出零重排优化补丁并做一轮独立边界审查。",
                    timestamp = "刚刚",
                ),
                ChatMessage(
                    id = "m_multi_a1",
                    isUser = false,
                    text = """
                        已分派 **3 个子代理** 在各自独立上下文并行推进，核心汇总如下：

                        1. **定位根因**：消息列表 `MsgHolder` 绑定复杂 Markdown 时存在重复正则编译与多次 `requestLayout()` 触发。
                        2. **零重排改造**：将高频正则表达式收敛为伴生对象预编译常量，并把气泡高度/边框过渡改为 `RenderNode` 位移与 `Outline` 裁切（`+58 -17`）。
                        3. **独立验证**：正在做深浅色主题切换、长代码块横向滑动与 120Hz 键盘同步边界回归；点按输入框上方悬浮 **Subagent** 胶囊可展开查看或切入任意子代理对话。
                    """.trimIndent(),
                    timestamp = "刚刚",
                    modelTag = "Claude · Claude 4.6 Opus · 推理:高",
                    providerName = "Claude",
                    modelName = "Claude 4.6 Opus",
                    effortLabel = "高",
                ),
            ),
            providerName = "Claude",
            reasoningEffort = ReasoningEffort.HIGH,
            multiAgentMode = true,
            isPinned = true,
        ),
        ChatSession(
            id = "sa_seed_1",
            title = "性能热点调研",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Sonnet",
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage(
                    id = "m_sa1_u1",
                    isUser = true,
                    text = "在只读沙箱扫描 SessionTabView 与 ChatMarkdownRenderer，定位滑动掉帧和重排来源。",
                    timestamp = "刚刚",
                ),
                ChatMessage(
                    id = "m_sa1_a1",
                    isUser = false,
                    text = """
                        ### 性能热点定位（只读调研）

                        - **高亮与分段正则**：静态规则全部保持预编译，避免每条消息 `bind` 时重复分配状态机。
                        - **View 层级简化**：折叠多余嵌套容器，列表内嵌卡片优先采用固定高度分割线与轻量渐变背景。
                    """.trimIndent(),
                    timestamp = "刚刚",
                    modelTag = "Claude · Claude 4.6 Sonnet · 推理:中",
                    providerName = "Claude",
                    modelName = "Claude 4.6 Sonnet",
                    effortLabel = "中",
                ),
            ),
            providerName = "Claude",
            reasoningEffort = ReasoningEffort.MEDIUM,
            parentSessionId = "sess_free_multi",
            subagentStatus = SubAgentStatus.COMPLETED,
            subagentRoleBadge = "只读调研",
            isolationBadge = "只读沙箱",
            durationLabel = "4.8s",
        ),
        ChatSession(
            id = "sa_seed_2",
            title = "零重排补丁实现",
            projectId = null,
            groupLabel = "今天",
            modelName = "GPT-5.4 Pro",
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage(
                    id = "m_sa2_u1",
                    isUser = true,
                    text = "在隔离 Worktree (wt/perf) 内实现 RecyclerView 绑定复用缓存与零 requestLayout 位移过渡。",
                    timestamp = "刚刚",
                ),
                ChatMessage(
                    id = "m_sa2_a1",
                    isUser = false,
                    text = """
                        ### 隔离分支改动明细（`wt/perf`）

                        - 优化 `MsgHolder.bind` 内视图树构建顺序，减少无效 `LayoutParams` 改写。
                        - 悬浮轨道与快捷指令面板共用 `translationY` 单时钟位移，滑动帧率稳定在 **120Hz**（`+58 -17`）。
                    """.trimIndent(),
                    timestamp = "刚刚",
                    codeSnippet = "composerWrapper.translationY = -bottomOffset\nsyncFloatingComposerOverlays()",
                    codeLanguage = "Kotlin",
                    modelTag = "ChatGPT · GPT-5.4 Pro · 推理:高",
                    providerName = "ChatGPT",
                    modelName = "GPT-5.4 Pro",
                    effortLabel = "高",
                ),
            ),
            providerName = "ChatGPT",
            reasoningEffort = ReasoningEffort.HIGH,
            parentSessionId = "sess_free_multi",
            subagentStatus = SubAgentStatus.NEEDS_REVIEW,
            subagentRoleBadge = "代码实施",
            isolationBadge = "wt/perf",
            diffAdded = 58,
            diffRemoved = 17,
            durationLabel = "11.6s",
        ),
        ChatSession(
            id = "sa_seed_3",
            title = "独立回归与边界审查",
            projectId = null,
            groupLabel = "今天",
            modelName = "Gemini 3.1 Pro",
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage(
                    id = "m_sa3_u1",
                    isUser = true,
                    text = "独立复核 wt/perf 补丁的深浅色对比度、搜索高亮与键盘收起边界情况。",
                    timestamp = "刚刚",
                ),
                ChatMessage(
                    id = "m_sa3_a1",
                    isUser = false,
                    text = """
                        ### 独立交叉审查进度

                        - 深浅色卡片描边均派生自 `ThemePalette.borderStrong`，无颜色硬编码。
                        - 正在执行 `WindowInsetsAnimationCompat` 全程键盘升降与悬浮轨道联动核验…
                    """.trimIndent(),
                    timestamp = "刚刚",
                    modelTag = "Antigravity · Gemini 3.1 Pro · 推理:高",
                    providerName = "Antigravity",
                    modelName = "Gemini 3.1 Pro",
                    effortLabel = "高",
                ),
            ),
            providerName = "Antigravity",
            reasoningEffort = ReasoningEffort.HIGH,
            parentSessionId = "sess_free_multi",
            subagentStatus = SubAgentStatus.RUNNING,
            subagentRoleBadge = "交叉审查",
            isolationBadge = "验证沙箱",
            durationLabel = "运行中",
        ),
        ChatSession(
            id = "sess_free_1",
            title = "AI 原生手机端信息密度思考",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = "11:40",
            messages = mutableListOf(
                ChatMessage(
                    id = "m9",
                    isUser = true,
                    text = "独立会话和项目会话平时怎么区分使用？",
                    timestamp = "11:40",
                ),
                ChatMessage(
                    id = "m10",
                    isUser = false,
                    text = "随手查询、灵感碰撞和日常问答放在独立会话里最轻快；涉及持续迭代的代码或文档则归入具体项目，方便按 `Worktree` 工作区回溯。",
                    timestamp = "11:40",
                    modelTag = "Claude · Claude 4.6 Opus · 推理:中",
                    providerName = "Claude",
                    modelName = "Claude 4.6 Opus",
                    effortLabel = "中",
                ),
            ),
            providerName = "Claude",
            reasoningEffort = ReasoningEffort.MEDIUM,
            isPinned = true,
        ),
        ChatSession(
            id = "sess_free_2",
            title = "周末清澄白河手冲咖啡路线",
            projectId = null,
            groupLabel = "最近 7 天",
            modelName = "GPT-5.4",
            updatedAt = "周二",
            messages = mutableListOf(
                ChatMessage(
                    id = "m11",
                    isUser = true,
                    text = "推荐 3 家适合安静坐着看书的咖啡馆。",
                    timestamp = "周二",
                ),
                ChatMessage(
                    id = "m12",
                    isUser = false,
                    text = """
                        1. **Koffee Mameya**（手冲风味单极细致）
                        2. **Allpress Espresso**（木质仓库挑高开阔）
                        3. **Fukadaso Cafe**（老仓库改造，氛围安静）
                    """.trimIndent(),
                    timestamp = "周二",
                    modelTag = "ChatGPT · GPT-5.4 · 推理:低",
                    providerName = "ChatGPT",
                    modelName = "GPT-5.4",
                    effortLabel = "低",
                ),
            ),
            providerName = "ChatGPT",
            reasoningEffort = ReasoningEffort.LOW,
        ),
        ChatSession(
            id = "sess_free_3",
            title = "SwiftUI 与原生 Android 渲染管线对比",
            projectId = null,
            groupLabel = "今天",
            modelName = "DeepSeek R2",
            updatedAt = "昨天",
            messages = mutableListOf(
                ChatMessage(
                    id = "m17",
                    isUser = true,
                    text = "RenderNode 与 CoreAnimation 在弹簧打断时有什么异同？",
                    timestamp = "昨天",
                ),
                ChatMessage(
                    id = "m18",
                    isUser = false,
                    text = "核心都在保持**初速度连续（`v₀` 继承）**与**零 Layout Pass**：Android 上直接驱动 `RenderNode` 的 `translation` / `scale` / `alpha` 并配合 `Choreographer` 120Hz 同步即可实现同款跟手度。",
                    timestamp = "昨天",
                    modelTag = "DeepSeek · DeepSeek R2 · 推理:高",
                    providerName = "DeepSeek",
                    modelName = "DeepSeek R2",
                    effortLabel = "高",
                ),
            ),
            providerName = "DeepSeek",
            reasoningEffort = ReasoningEffort.HIGH,
        ),
    )

    var activeSessionId: String = "sess_home"
        private set

    private var lastStandaloneSessionId: String = "sess_home"

    private fun buildSeedMemoryMarkdown(
        roleTag: String,
        workspacePath: String,
        notes: List<String>,
    ): String = buildString {
        appendLine("# MEMORY.md")
        appendLine()
        appendLine("## 偏好与准则")
        if (notes.isEmpty()) {
            appendLine("- 输出保持高信噪比，避免空泛总结")
        } else {
            notes.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("## 环境与上下文")
        appendLine("- 职责定位：$roleTag")
        append("- 默认工作区：`$workspacePath`")
    }

    val bots: MutableList<BotContact> = mutableListOf(
        BotContact(
            id = "bot_chief",
            name = "幕僚长",
            roleTag = "目标拆解与调度",
            category = "星标助手",
            model = "Claude 4.6 Opus",
            avatarColor = BotAvatarStyle.WISE_OWL.defaultColor,
            avatarGlyph = "帅",
            isStarred = true,
            statusText = "Mac · 调度 3 张工单",
            handle = "@chief",
            hostId = "dev_macbook_host",
            providerName = "Claude",
            fallbackModel = "GPT-5.4 Pro",
            effort = ReasoningEffort.MAX,
            permission = ModelPermission.AUTO_EDIT,
            roleKind = BotRoleKind.DISPATCHER,
            workspacePath = "~/Workspace/new-app-ai",
            runState = BotRunState.RUNNING,
            skills = mutableListOf("工单拆解", "多引擎派发", "结果汇总", "Git 审查"),
            memories = mutableListOf("先确认架构边界再并行派出工单", "所有改代码工单必须附带单测验证摘要"),
            cronLabel = "工作日 09:30 晨间拆解",
            authorizedPeerIds = mutableListOf("bot_arch", "bot_git", "bot_ui"),
            avatarStyle = BotAvatarStyle.WISE_OWL,
            soulPrompt = "负责接收你的高层目标，先厘清架构与模块边界，再拆解为可独立验证的子工单派发给各专业助手，并汇总最终验收结论。",
            memoryMarkdown = buildSeedMemoryMarkdown(
                "目标拆解与调度",
                "~/Workspace/new-app-ai",
                listOf("先确认架构边界再并行派出工单", "所有改代码工单必须附带单测验证摘要"),
            ),
        ),
        BotContact(
            id = "bot_arch",
            name = "代码架构师",
            roleTag = "系统与重构",
            category = "星标助手",
            model = "Claude 4.6 Opus",
            avatarColor = BotAvatarStyle.KITSUNE_FOX.defaultColor,
            avatarGlyph = "构",
            isStarred = true,
            statusText = "Mac · 等待确认方案",
            handle = "@arch",
            hostId = "dev_macbook_host",
            providerName = "Claude",
            fallbackModel = "GPT-5.4 Pro",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.AUTO_EDIT,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "~/Workspace/new-app-ai",
            runState = BotRunState.QUESTION_PENDING,
            skills = mutableListOf("C++20 NDK 调优", "零重排动画审查", "Worktree 管理"),
            memories = mutableListOf("输入法同步必须用 WindowInsetsAnimationCompat 单时钟", "严禁在帧回调内调用 requestLayout"),
            authorizedPeerIds = mutableListOf("bot_chief", "bot_git"),
            avatarStyle = BotAvatarStyle.KITSUNE_FOX,
            soulPrompt = "专注核心系统架构设计、C++20 原生性能调优与 120Hz 渲染管线重构，坚持零帧间堆分配与最小改动原则。",
            memoryMarkdown = buildSeedMemoryMarkdown(
                "系统与重构",
                "~/Workspace/new-app-ai",
                listOf("输入法同步必须用 WindowInsetsAnimationCompat 单时钟", "严禁在帧回调内调用 requestLayout"),
            ),
        ),
        BotContact(
            id = "bot_git",
            name = "PR 审查助手",
            roleTag = "变更检查",
            category = "研发与工程",
            model = "Claude 4.6 Opus",
            avatarColor = BotAvatarStyle.RACCOON_BANDIT.defaultColor,
            avatarGlyph = "审",
            isStarred = true,
            statusText = "Dev-Server · 待你批准",
            handle = "@review",
            hostId = "dev_ubuntu_dev",
            providerName = "Claude",
            fallbackModel = "DeepSeek R2",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.APPROVAL,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "~/Workspace/milo-mobile-demo",
            runState = BotRunState.APPROVAL_PAUSED,
            skills = mutableListOf("Run Diff 审查", "静态检查", "APK 体积基线"),
            memories = mutableListOf("Release APK 体积保持精简并禁用原生 AlertDialog"),
            authorizedPeerIds = mutableListOf("bot_chief", "bot_arch"),
            avatarStyle = BotAvatarStyle.RACCOON_BANDIT,
            soulPrompt = "严格把关每一次代码变更、静态检查与包体积基线，涉及远端推送或高风险操作前必须征得你的明确批准。",
            memoryMarkdown = buildSeedMemoryMarkdown(
                "变更检查",
                "~/Workspace/milo-mobile-demo",
                listOf("Release APK 体积保持精简并禁用原生 AlertDialog"),
            ),
        ),
        BotContact(
            id = "bot_ui",
            name = "视觉设计导师",
            roleTag = "排版与交互",
            category = "星标助手",
            model = "GPT-5.4 Pro",
            avatarColor = BotAvatarStyle.AXOLOTL_GILL.defaultColor,
            avatarGlyph = "美",
            isStarred = true,
            statusText = "Mac · 随时沟通",
            handle = "@design",
            hostId = "dev_macbook_host",
            providerName = "ChatGPT",
            fallbackModel = "Claude 4.6 Opus",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.AUTO_EDIT,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "~/Workspace/new-app-ai",
            runState = BotRunState.IDLE,
            skills = mutableListOf("Quiet Luxury 规范", "液态玻璃着色", "微触感设计"),
            memories = mutableListOf("主内容统一纯白/深灰卡片配 0.5dp 发丝线", "收掉荧光绿高饱和刺眼气泡"),
            authorizedPeerIds = mutableListOf("bot_chief", "bot_arch"),
            avatarStyle = BotAvatarStyle.AXOLOTL_GILL,
            soulPrompt = "把控 Quiet Luxury 极简审美、字号层级、留白呼吸感与流畅动效，消除一切繁杂小字与高饱和视觉噪音。",
            memoryMarkdown = buildSeedMemoryMarkdown(
                "排版与交互",
                "~/Workspace/new-app-ai",
                listOf("主内容统一纯白/深灰卡片配 0.5dp 发丝线", "收掉荧光绿高饱和刺眼气泡"),
            ),
        ),
        BotContact(
            id = "bot_ops",
            name = "运维值班官",
            roleTag = "容器与健康",
            category = "研发与工程",
            model = "Gemini 3.1 Pro",
            avatarColor = BotAvatarStyle.CAPYBARA_ZEN.defaultColor,
            avatarGlyph = "维",
            isStarred = false,
            statusText = "Home-NAS · 请求接管",
            handle = "@ops",
            hostId = "dev_home_nas",
            providerName = "Antigravity",
            fallbackModel = "Claude 4.6 Sonnet",
            effort = ReasoningEffort.MEDIUM,
            permission = ModelPermission.APPROVAL,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "/srv/ops/nexus-relay",
            runState = BotRunState.TAKEOVER_REQUIRED,
            skills = mutableListOf("容器健康巡检", "VPS 中转检测", "日志聚合"),
            memories = mutableListOf("生产节点 SSH 续签须由人工在终端二次确认"),
            cronLabel = "每 4 小时巡检",
            authorizedPeerIds = mutableListOf("bot_chief"),
            avatarStyle = BotAvatarStyle.CAPYBARA_ZEN,
            soulPrompt = "巡检容器状态、内网穿透与服务器健康指标，发现异常或认证过期时第一时间暂停并提醒你接管。",
            memoryMarkdown = buildSeedMemoryMarkdown(
                "容器与健康",
                "/srv/ops/nexus-relay",
                listOf("生产节点 SSH 续签须由人工在终端二次确认"),
            ),
        ),
        BotContact(
            id = "bot_sql",
            name = "数据优化师",
            roleTag = "索引与查询",
            category = "研发与工程",
            model = "DeepSeek R2",
            avatarColor = BotAvatarStyle.ORCA_WHALE.defaultColor,
            avatarGlyph = "数",
            isStarred = false,
            statusText = "Dev-Server · 空闲待命",
            handle = "@sql",
            hostId = "dev_ubuntu_dev",
            providerName = "DeepSeek",
            fallbackModel = "Gemini 3.1 Pro",
            effort = ReasoningEffort.HIGH,
            permission = ModelPermission.READ_ONLY,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "~/Workspace/bot-runtime",
            runState = BotRunState.IDLE,
            skills = mutableListOf("SQLite WAL 调优", "索引诊断"),
            memories = mutableListOf("超过 15ms 的慢查询立即输出执行计划"),
            avatarStyle = BotAvatarStyle.ORCA_WHALE,
            soulPrompt = "诊断慢查询、索引命中率与本地存储结构，提供可量化的查询优化方案与迁移脚本建议。",
            memoryMarkdown = buildSeedMemoryMarkdown(
                "索引与查询",
                "~/Workspace/bot-runtime",
                listOf("超过 15ms 的慢查询立即输出执行计划"),
            ),
        ),
        BotContact(
            id = "bot_daily",
            name = "日报总结官",
            roleTag = "纪要整理",
            category = "效率与创作",
            model = "Gemini 3.1 Pro",
            avatarColor = BotAvatarStyle.SHIBA_INU.defaultColor,
            avatarGlyph = "报",
            isStarred = false,
            statusText = "Mac · 每日 18:00 推送",
            handle = "@daily",
            hostId = "dev_macbook_host",
            providerName = "Antigravity",
            fallbackModel = "GPT-5.4",
            effort = ReasoningEffort.LOW,
            permission = ModelPermission.READ_ONLY,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "~/Workspace/new-app-ai",
            runState = BotRunState.SCHEDULED_WATCH,
            skills = mutableListOf("Git 提交归档", "版本日志生成"),
            memories = mutableListOf("按「已完成 / 待验收 / 下一步」三段输出"),
            cronLabel = "每天 18:00 推送",
            avatarStyle = BotAvatarStyle.SHIBA_INU,
            soulPrompt = "按时汇总工程提交记录与任务进展，按「已完成 / 待确认 / 下一步」输出精炼简报，不写空话套话。",
            memoryMarkdown = buildSeedMemoryMarkdown(
                "纪要整理",
                "~/Workspace/new-app-ai",
                listOf("按「已完成 / 待验收 / 下一步」三段输出"),
            ),
        ),
        BotContact(
            id = "bot_pm",
            name = "产品搭档",
            roleTag = "需求梳理",
            category = "效率与创作",
            model = "GPT-5.4 Pro",
            avatarColor = BotAvatarStyle.MOCHI_BUNNY.defaultColor,
            avatarGlyph = "品",
            isStarred = false,
            statusText = "Mac · 等待输入",
            handle = "@pm",
            hostId = "dev_macbook_host",
            providerName = "ChatGPT",
            fallbackModel = "Claude 4.6 Sonnet",
            effort = ReasoningEffort.MEDIUM,
            permission = ModelPermission.AUTO_EDIT,
            roleKind = BotRoleKind.SPECIALIST,
            workspacePath = "~/Workspace/new-app-ai",
            runState = BotRunState.IDLE,
            skills = mutableListOf("需求拆解", "边界用例核查"),
            memories = mutableListOf("手机端优先保证单手拇指可达性"),
            avatarStyle = BotAvatarStyle.MOCHI_BUNNY,
            soulPrompt = "帮你把模糊想法梳理成清晰的用户流程、交互细节与边界验收清单，优先保障移动端单手操作体验。",
            memoryMarkdown = buildSeedMemoryMarkdown(
                "需求梳理",
                "~/Workspace/new-app-ai",
                listOf("手机端优先保证单手拇指可达性"),
            ),
        ),
    )

    val botConversations: MutableList<BotConversation> = mutableListOf(
        BotConversation(
            botId = "bot_arch",
            unreadCount = 2,
            lastTime = "14:08",
            messages = mutableListOf(),
            id = "bconv_group_arch",
            title = "new-app-ai 架构评议群",
            kind = BotConvKind.GROUP,
            memberBotIds = listOf("bot_arch", "bot_ui", "bot_git"),
            hostId = "dev_macbook_host",
            projectId = "proj_nexus",
            isPinned = true,
            runState = BotRunState.IDLE,
            discussionMode = GroupDiscussionMode.PARALLEL,
            topics = mutableListOf(
                BotGroupTopic(
                    id = "topic_all",
                    title = "全部讨论",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bg_u1",
                            isFromUser = true,
                            text = "请三位一起评估下 Bot 板块 V1 的顶栏液态玻璃分段和 120Hz 视差栈方案。",
                            timestamp = "14:04",
                            deliveryStatus = BotDeliveryStatus.REPLIED,
                        ),
                        BotChatBubble(
                            id = "bg_a1",
                            isFromUser = false,
                            text = """
                                **架构侧结论**：建议将分段滑块拉伸、视差进度和 8 柱语音谐波全量下沉到 `ui_physics_engine.cpp`：
                                - 单帧 0 次堆分配，打包 `jlong` 传回 Kotlin `RenderNode` / `Canvas`。
                                - 对外只暴露 `ChoreographerSpringAnimator` 单时钟。
                            """.trimIndent(),
                            timestamp = "14:06",
                            speakerBotId = "bot_arch",
                            engineBadge = "Claude 4.6 Opus",
                            processSteps = listOf(
                                BotProcessStep(
                                    title = "扫描 JNI 物理桥接边界",
                                    command = "rg -n 'NativePhysicsEngine' app/src/main",
                                    durationLabel = "0.4s",
                                    outputLog = "Found 4 JNI kernels in ui_physics_engine.cpp (-std=c++20 -O3 -ffast-math)",
                                ),
                                BotProcessStep(
                                    title = "核对帧间零分配约束",
                                    command = "inspect Choreographer.FrameCallback allocations",
                                    durationLabel = "0.6s",
                                    outputLog = "All packed bitfields return jlong/jint without jfloatArray.",
                                ),
                            ),
                        ),
                        BotChatBubble(
                            id = "bg_u2",
                            isFromUser = false,
                            text = """
                                **视觉侧结论**：同意去掉底部双层叠放胶囊！顶栏分段胶囊配合 `0.5dp` 折射描边，消息气泡淘汰高饱和荧光绿，改用 **曜石深灰** 与 **纯白卡片** 分层。
                            """.trimIndent(),
                            timestamp = "14:07",
                            speakerBotId = "bot_ui",
                            engineBadge = "GPT-5.4 Pro",
                        ),
                        BotChatBubble(
                            id = "bg_g1",
                            isFromUser = false,
                            text = """
                                **审查侧补充**：`MainActivity` 返回栈要确保 `PredictiveBack` 分别覆盖 `BotTab -> Profile -> Chat` 与 `Chat -> Profile`，别和 Tab 1 的外层栈互相踩状态。
                            """.trimIndent(),
                            timestamp = "14:08",
                            speakerBotId = "bot_git",
                            engineBadge = "Claude 4.6 Opus",
                        ),
                    ),
                ),
                BotGroupTopic(
                    id = "topic_fps",
                    title = "120Hz 帧率专项",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bgt_1",
                            isFromUser = false,
                            text = "已开启群内专项话题：本话题保留群成员与讨论模式，独立保存上下文与草稿。",
                            timestamp = "13:30",
                            speakerBotId = "bot_arch",
                            engineBadge = "Claude 4.6 Opus",
                        ),
                    ),
                ),
            ),
            activeTopicId = "topic_all",
            orderSeq = 960,
            soulPrompt = "多角色并行协同架构设计与工程评审，输出高信噪比共识与可执行结论。",
        ),
        BotConversation(
            botId = "bot_git",
            unreadCount = 1,
            lastTime = "14:05",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bgit_1",
                    isFromUser = false,
                    text = "已完成 `feat/bot-v1` 本轮代码静检与差异梳理，等待你确认是否执行远端推送。",
                    timestamp = "14:03",
                    speakerBotId = "bot_git",
                    engineBadge = "Claude 4.6 Opus",
                    processSteps = listOf(
                        BotProcessStep(
                            title = "静态检查与包体积分析",
                            command = "./gradlew lintDebug --offline",
                            durationLabel = "3.2s",
                            outputLog = "0 errors, 2 non-blocking deprecation warnings in legacy drawer.",
                        ),
                    ),
                    runDiffCard = BotRunDiffCard(
                        summary = "本轮改动 · 3 个文件 +184 -42",
                        files = listOf(
                            BotDiffFile(
                                path = "app/src/main/cpp/ui_physics_engine.cpp",
                                additions = 118,
                                deletions = 3,
                                diffSnippet = "+ JNIEXPORT jlong JNICALL\n+ Java_com_nexusai_app_core_NativePhysicsEngine_nativeComputeSegmentedPill(...)",
                            ),
                            BotDiffFile(
                                path = "app/src/main/java/com/nexusai/app/ui/bot/BotTabView.kt",
                                additions = 52,
                                deletions = 31,
                                diffSnippet = "- segmentedCapsule // 移除底部双底栏\n+ LiquidSegmentedTabsView // 120Hz 液态拉伸分段",
                            ),
                            BotDiffFile(
                                path = "app/src/main/java/com/nexusai/app/core/AppTheme.kt",
                                additions = 14,
                                deletions = 8,
                                diffSnippet = "- wechatBubbleOut = 0xFF95EC69\n+ wechatBubbleOut = 0xFF16171D",
                            ),
                        ),
                    ),
                    approvalCard = BotApprovalCard(
                        id = "appr_git_push",
                        title = "执行单元测试并推送远端分支",
                        hostName = "Dev-Server",
                        commandPreview = "./gradlew testDebugUnitTest && git push origin feat/bot-v1",
                        riskLabel = "高权限命令 · 需确认",
                    ),
                ),
            ),
            id = "bconv_git_pr",
            title = "v2.21 PR 审查与上线检查",
            kind = BotConvKind.DIRECT,
            memberBotIds = listOf("bot_git"),
            hostId = "dev_ubuntu_dev",
            projectId = "proj_t3",
            runState = BotRunState.APPROVAL_PAUSED,
            orderSeq = 920,
            soulPrompt = "严格把关每一次代码变更、静态检查与包体积基线，涉及远端推送或高风险操作前必须征得你的明确批准。",
        ),
        BotConversation(
            botId = "bot_chief",
            unreadCount = 1,
            lastTime = "14:02",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bc_chief_u1",
                    isFromUser = true,
                    text = "把 Bot 板块第一版拆成可执行工单，统筹宿主机 CLI 联调交付。",
                    timestamp = "13:58",
                    deliveryStatus = BotDeliveryStatus.REPLIED,
                ),
                BotChatBubble(
                    id = "bc_chief_a1",
                    isFromUser = false,
                    text = """
                        已将「Bot 板块 V1 交付」拆解为 **3 张独立工单**并派发至本机引擎：

                        1. **C++20 物理与 120Hz 视差内核**（进行中 · `Claude Code`）
                        2. **去微信荧光绿与 Quiet Luxury 气泡规范**（待你验收 · `Codex`）
                        3. **Release 混淆验证与包体积压测**（排队中 · `Antigravity`）
                    """.trimIndent(),
                    timestamp = "14:02",
                    speakerBotId = "bot_chief",
                    engineBadge = "Claude 4.6 Opus",
                    processSteps = listOf(
                        BotProcessStep(
                            title = "识别当前宿主机可用 CLI 引擎",
                            command = "nexus-host engines --check",
                            durationLabel = "0.3s",
                            outputLog = "Online: claude (2.1), codex (0.162), agy (1.3.5), dsh (0.2.0)",
                        ),
                        BotProcessStep(
                            title = "派生 3 个独立 worker 会话",
                            command = "dispatch_tickets --max-concurrent 3",
                            durationLabel = "0.8s",
                            outputLog = "Ticket #1 running, Ticket #2 waiting acceptance, Ticket #3 queued",
                        ),
                    ),
                ),
            ),
            id = "bconv_chief_main",
            title = "Bot 板块 V1 交付统筹",
            kind = BotConvKind.DISPATCHER,
            memberBotIds = listOf("bot_chief"),
            hostId = "dev_macbook_host",
            projectId = "proj_nexus",
            runState = BotRunState.RUNNING,
            tickets = mutableListOf(
                BotTicketItem("tk_1", "C++20 分段胶囊与语音波形内核", "Claude Code", BotTicketStatus.RUNNING, "正在核对 arm64-v8a / x86_64 JNI 导出符号"),
                BotTicketItem("tk_2", "Quiet Luxury 气泡与 Markdown 渲染", "Codex", BotTicketStatus.WAITING_ACCEPTANCE, "已完成深浅色阶对比度与发丝描边验证"),
                BotTicketItem("tk_3", "R8 压缩与 120Hz 帧耗时回归", "Antigravity", BotTicketStatus.QUEUED, "等待前序工单合并后触发"),
            ),
            orderSeq = 900,
            soulPrompt = "负责接收你的高层目标，先厘清架构与模块边界，再拆解为可独立验证的子工单派发给各专业助手，并汇总最终验收结论。",
        ),
        BotConversation(
            botId = "bot_arch",
            unreadCount = 1,
            lastTime = "13:55",
            messages = mutableListOf(
                BotChatBubble("bc1", false, "最新一版已把键盘开关切到单时钟 `WindowInsetsAnimationCompat` 零重排管线。", "13:50", speakerBotId = "bot_arch", engineBadge = "Claude 4.6 Opus"),
                BotChatBubble("bc2", true, "顶栏分段滑块和按住说话声波也一起放到 C++20 里算，确保 120Hz 零卡顿。", "13:52", deliveryStatus = BotDeliveryStatus.REPLIED),
                BotChatBubble(
                    id = "bc3",
                    isFromUser = false,
                    text = "C++20 核已完成并通过边界测试，另外有两条后续优化已放入待执行队列，请确认分段胶囊的阻尼风格：",
                    timestamp = "13:55",
                    speakerBotId = "bot_arch",
                    engineBadge = "Claude 4.6 Opus",
                    processSteps = listOf(
                        BotProcessStep(
                            title = "编译 arm64-v8a NDK 动态库",
                            command = "cmake --build . --target uiphysics",
                            durationLabel = "1.1s",
                            outputLog = "libuiphysics.so built cleanly with -std=c++20 -O3 -ffast-math (0 warnings)",
                        ),
                    ),
                    questionCard = BotQuestionCard(
                        id = "q_spring_curve",
                        question = "分段滑块和页面推入弹簧你更偏好哪种手感？",
                        options = listOf("干脆微回弹 (damping 0.86)", "零过冲贴合 (damping 0.98)", "柔和长阻尼 (damping 0.92)"),
                    ),
                ),
                BotChatBubble(
                    id = "bc4",
                    isFromUser = true,
                    text = "顺便把键盘弹起时的列表补偿也跑一遍 120Hz 回归。",
                    timestamp = "13:58",
                    deliveryStatus = BotDeliveryStatus.FAILED,
                ),
            ),
            id = "bconv_arch_perf",
            title = "C++20 物理与 120Hz 管线",
            kind = BotConvKind.DIRECT,
            memberBotIds = listOf("bot_arch"),
            hostId = "dev_macbook_host",
            projectId = "proj_nexus",
            runState = BotRunState.QUESTION_PENDING,
            queuedPrompts = mutableListOf(
                BotQueuedPrompt("qp_1", "检查预测式返回被手指拉回取消时的速度继承", "13:54", isLockedDispatched = true, bubbleId = "bqp_seed_1"),
                BotQueuedPrompt("qp_2", "补充 RecyclerView DiffUtil 局部刷新载荷对比", "13:55", isLockedDispatched = false, bubbleId = "bqp_seed_2"),
            ),
            orderSeq = 860,
            soulPrompt = "专注核心系统架构设计、C++20 原生性能调优与 120Hz 渲染管线重构，坚持零帧间堆分配与最小改动原则。",
        ),
        BotConversation(
            botId = "bot_ops",
            unreadCount = 1,
            lastTime = "13:40",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bops_1",
                    isFromUser = false,
                    text = "巡检 `Home-NAS` 中转隧道时触发了 SSH 硬件密钥二次验证，已自动暂停等待你接管确认。",
                    timestamp = "13:40",
                    speakerBotId = "bot_ops",
                    engineBadge = "Gemini 3.1 Pro",
                    takeoverCard = BotTakeoverCard(
                        id = "tkover_nas_ssh",
                        title = "Home-NAS 中转隧道需要人工验证",
                        hostName = "Home-NAS",
                        detail = "检测到 ssh-agent 二次确认或网页 OAuth 过期，点击接管完成认证后交还 Bot 继续巡检。",
                    ),
                ),
            ),
            id = "bconv_ops_nas",
            title = "Home-NAS 容器与中转线路",
            kind = BotConvKind.DIRECT,
            memberBotIds = listOf("bot_ops"),
            hostId = "dev_home_nas",
            runState = BotRunState.TAKEOVER_REQUIRED,
            orderSeq = 820,
            soulPrompt = "巡检容器状态、内网穿透与服务器健康指标，发现异常或认证过期时第一时间暂停并提醒你接管。",
        ),
        BotConversation(
            botId = "bot_pm",
            unreadCount = 0,
            lastTime = "12:15",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bpm_1",
                    isFromUser = false,
                    text = "已把移动端核心交互用例整理成三段验收清单，随时发新需求给我继续细化。",
                    timestamp = "12:15",
                    speakerBotId = "bot_pm",
                    engineBadge = "GPT-5.4 Pro",
                ),
            ),
            id = "bconv_pm_spec",
            title = "需求拆解与验收清单",
            kind = BotConvKind.DIRECT,
            memberBotIds = listOf("bot_pm"),
            hostId = "dev_macbook_host",
            projectId = "proj_nexus",
            runState = BotRunState.IDLE,
            orderSeq = 700,
            soulPrompt = "帮你把模糊想法梳理成清晰的用户流程、交互细节与边界验收清单，优先保障移动端单手操作体验。",
        ),
        BotConversation(
            botId = "bot_daily",
            unreadCount = 0,
            lastTime = "12:30",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bc6",
                    isFromUser = false,
                    text = "今日提交摘要已生成：完成 C++20 物理核扩展、液态玻璃顶栏分段与跨主机工作区模型。",
                    timestamp = "12:30",
                    speakerBotId = "bot_daily",
                    engineBadge = "Gemini 3.1 Pro",
                ),
            ),
            id = "bconv_daily_watch",
            title = "每日开发提交简报",
            kind = BotConvKind.DIRECT,
            memberBotIds = listOf("bot_daily"),
            hostId = "dev_macbook_host",
            runState = BotRunState.SCHEDULED_WATCH,
            orderSeq = 640,
            soulPrompt = "按时汇总工程提交记录与任务进展，按「已完成 / 待确认 / 下一步」输出精炼简报，不写空话套话。",
        ),
        BotConversation(
            botId = "bot_ui",
            unreadCount = 0,
            lastTime = "11:20",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bui_1",
                    isFromUser = false,
                    text = "面板里的「绘画」方块支持长按浮起，拖到底部悬浮栏即可常驻快捷入口。",
                    timestamp = "11:18",
                    speakerBotId = "bot_ui",
                    engineBadge = "GPT-5.4 Pro",
                ),
                BotChatBubble(
                    id = "bui_2",
                    isFromUser = false,
                    text = "附上今天的提示词工坊小程序卡片，点开结果会直接回传到当前对话。",
                    timestamp = "11:20",
                    miniProgramTag = "提示词工坊",
                    speakerBotId = "bot_ui",
                    engineBadge = "GPT-5.4 Pro",
                ),
            ),
            id = "bconv_ui_design",
            title = "Quiet Luxury 视觉细节规范",
            kind = BotConvKind.DIRECT,
            memberBotIds = listOf("bot_ui"),
            hostId = "dev_macbook_host",
            runState = BotRunState.IDLE,
            orderSeq = 580,
            soulPrompt = "把控 Quiet Luxury 极简审美、字号层级、留白呼吸感与流畅动效，消除一切繁杂小字与高饱和视觉噪音。",
        ),
    )

    var quota: QuotaSnapshot = QuotaSnapshot(
        planName = "PRO ULTRA",
        remainingPercent = 84,
        fastRequestsRemaining = 420,
        fastRequestsTotal = 500,
        tokenBalanceLabel = "1.84M",
        drawingCredits = 92,
        resetCountdown = "12 天后重置",
    )
        private set

    val connectedDevices: MutableList<ConnectedDevice> = mutableListOf(
        ConnectedDevice(
            id = "dev_macbook_host",
            name = "My-Mac",
            platform = "",
            statusLabel = "6ms",
            isCurrent = true,
            osKind = HostOsKind.MACOS,
        ),
        ConnectedDevice(
            id = "dev_ubuntu_dev",
            name = "Dev-Server",
            platform = "",
            statusLabel = "18ms",
            isCurrent = false,
            osKind = HostOsKind.LINUX,
        ),
        ConnectedDevice(
            id = "dev_home_nas",
            name = "Home-NAS",
            platform = "",
            statusLabel = "34ms",
            isCurrent = false,
            osKind = HostOsKind.LINUX,
        ),
    )

    val providerSubscriptions: MutableList<ProviderSubscriptionState> = mutableListOf(
        ProviderSubscriptionState(
            provider = "Claude",
            cliLabel = "Claude Code CLI",
            planLabel = "Max",
            windowRemainingPercent = 86,
            windowResetLabel = "3 小时 15 分后重置",
            isEnabled = true,
        ),
        ProviderSubscriptionState(
            provider = "ChatGPT",
            cliLabel = "Codex CLI",
            planLabel = "Pro",
            windowRemainingPercent = 92,
            windowResetLabel = "2 小时 40 分后重置",
            isEnabled = true,
        ),
        ProviderSubscriptionState(
            provider = "Antigravity",
            cliLabel = "Antigravity CLI",
            planLabel = "Ultra",
            windowRemainingPercent = 78,
            windowResetLabel = "明天 09:00 重置",
            isEnabled = true,
        ),
        ProviderSubscriptionState(
            provider = "DeepSeek",
            cliLabel = "宿主环境变量",
            planLabel = "API",
            windowRemainingPercent = 95,
            windowResetLabel = "按需计量 · 实时同步",
            isEnabled = true,
        ),
    )

    private data class CachedHostWorkspace(
        val serverId: String,
        val projects: List<ProjectItem>,
        val sessions: List<ChatSession>,
        val activeSessionId: String,
        val lastStandaloneSessionId: String = "",
        val explicitlyViewingArchivedSessionId: String? = null,
        val projectOverviewDrafts: Map<String, String> = emptyMap(),
        val projectOverviewAttachments: Map<String, List<ComposerAttachment>> = emptyMap(),
        val workspaceRev: Long = 0L,
        val bots: List<BotContact>,
        val botConversations: List<BotConversation>,
        val scheduledTasks: List<ScheduledTaskItem>,
        val providerSubscriptions: List<ProviderSubscriptionState>,
        val modelCatalog: List<ModelOption>,
        val quota: QuotaSnapshot?,
        val plugins: List<PluginExtension>?,
        val studioArtworks: List<StudioArtwork> = emptyList(),
        val providerConfigs: Map<String, ProviderUserConfig>,
        val executionSettings: WireExecutionSettings? = null,
        val tunnelUrl: String,
        val tailscaleEndpoints: List<String>,
        val relayUrl: String,
        val cachedAtMs: Long,
    )

    private fun deepCopySession(s: ChatSession): ChatSession {
        val msgsCopy = ArrayList<ChatMessage>(s.messages.size)
        for (m in s.messages) {
            // ChatMessage fields (attachments, processSteps, runDiffCard) are deeply immutable vals;
            // only BotApprovalCard carries a mutable `decision` var.
            msgsCopy.add(if (m.approvalCard == null) m else m.copy(approvalCard = m.approvalCard.copy()))
        }
        return s.copy(
            messages = msgsCopy,
            stagedAttachments = if (s.stagedAttachments.isEmpty()) emptyList() else ArrayList(s.stagedAttachments),
            queuedPrompts = if (s.queuedPrompts.isEmpty()) {
                emptyList()
            } else {
                s.queuedPrompts.map { q -> q.copy(replyQuote = q.replyQuote?.copy()) }
            },
        )
    }

    private fun deepCopyBotBubble(b: BotChatBubble): BotChatBubble {
        if (b.approvalCard == null && b.questionCard == null && b.takeoverCard == null) {
            return b
        }
        return b.copy(
            approvalCard = b.approvalCard?.copy(),
            questionCard = b.questionCard?.copy(options = b.questionCard.options.toList()),
            takeoverCard = b.takeoverCard?.copy(),
        )
    }

    private fun deepCopyBotConversation(c: BotConversation): BotConversation = c.copy(
        messages = c.messages.map { deepCopyBotBubble(it) }.toMutableList(),
        memberBotIds = c.memberBotIds.toList(),
        topics = c.topics.map { t -> t.copy(messages = t.messages.map { deepCopyBotBubble(it) }.toMutableList()) }.toMutableList(),
        tickets = c.tickets.map { it.copy() }.toMutableList(),
        queuedPrompts = c.queuedPrompts.map { q -> q.copy(attachments = q.attachments.toList(), replyQuote = q.replyQuote?.copy()) }.toMutableList(),
        sideChats = c.sideChats.map { sc -> sc.copy(messages = sc.messages.map { deepCopyBotBubble(it) }.toMutableList()) }.toMutableList(),
    )

    private fun captureHostExecutionSettings(): WireExecutionSettings = WireExecutionSettings(
        defaultWorkspaceIsolation = defaultWorkspaceIsolation,
        defaultProjectsRootPath = defaultProjectsRootPath,
        worktreeLocationMode = worktreeLocationMode,
        defaultBranchPrefix = defaultBranchPrefix,
        autoInitGitOnCreate = autoInitGitOnCreate,
        autoPullBeforeWorktree = autoPullBeforeWorktree,
        midTurnSendMode = midTurnSendMode,
        defaultProviderName = if (hasUserExplicitDefaultModel) defaultProviderName else null,
        defaultModelName = if (hasUserExplicitDefaultModel) defaultModelName else null,
        defaultReasoningEffort = if (hasUserExplicitDefaultModel) defaultReasoningEffort else null,
        defaultModelPermission = if (hasUserExplicitDefaultPermission) defaultModelPermission else null,
        defaultFastMode = if (hasUserExplicitDefaultModel) defaultFastMode else null,
    )

    private val hostWorkspaceCache = ConcurrentHashMap<String, CachedHostWorkspace>()
    private val standbyCacheExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "milo-standby-cache").apply { isDaemon = true }
    }
    private var loadedWorkspaceServerId: String? = null
    private var loadedWorkspaceRev: Long = 0L

    internal fun resetLoadedWorkspaceServerIdForTests() {
        loadedWorkspaceServerId = null
        loadedWorkspaceRev = 0L
        explicitlyViewingArchivedSessionId = null
        pendingInChatSearchQuery = null
        pendingInChatSearchSessionId = null
    }

    internal fun clearHostWorkspaceCacheForTests() {
        hostWorkspaceCache.clear()
        resetLoadedWorkspaceServerIdForTests()
    }

    @Volatile
    var hostSwitchProgress: HostSwitchProgress = HostSwitchProgress()
        internal set

    @Volatile
    private var hostSwitchSeqCounter: Long = 0L

    private fun hostIdMatchesSwitchTarget(targetId: String, candidateId: String?): Boolean {
        val t = targetId.trim()
        val c = candidateId?.trim().orEmpty()
        if (t.isEmpty() || c.isEmpty()) return false
        if (t == c) return true
        val saved = MiloRemoteClient.getSavedPairedHosts()
        val targetEp = hostEndpoints[t]?.trim().orEmpty()
        return saved.any { rec ->
            val matchesTarget = rec.id == t ||
                rec.serverId == t ||
                (targetEp.isNotEmpty() && (
                    rec.wsUrl == targetEp ||
                        rec.tunnelUrl == targetEp ||
                        rec.relayUrl == targetEp ||
                        rec.endpoints.contains(targetEp) ||
                        rec.tailscaleEndpoints.contains(targetEp)
                    ))
            val matchesCandidate = rec.id == c || rec.serverId == c
            matchesTarget && matchesCandidate
        }
    }

    internal fun dismissStaleHostSwitchIfNeeded(seq: Long) {
        val cur = hostSwitchProgress
        if (cur.seq == seq && cur.active) {
            hostSwitchProgress = HostSwitchProgress(seq = seq)
            notifyChanged()
        }
    }

    private fun scheduleHostSwitchAutoDismiss(seq: Long, delayMs: Long) {
        postToMainDelayed(delayMs) {
            if (hostSwitchProgress.seq == seq) {
                hostSwitchProgress = HostSwitchProgress(seq = seq)
                notifyChanged()
            }
        }
    }

    internal fun advanceHostSwitchOnConnected(serverId: String?, rttMs: Long?) {
        val cur = hostSwitchProgress
        if (!cur.active) return
        if (cur.phase != HostSwitchPhase.CONNECTING) return
        if (serverId.isNullOrBlank() || hostIdMatchesSwitchTarget(cur.targetHostId, serverId)) {
            val rttSuffix = if (rttMs != null && rttMs in 1..9999) " · ${rttMs}ms" else ""
            hostSwitchProgress = cur.copy(
                phase = HostSwitchPhase.SYNCING,
                progress = maxOf(cur.progress, 76),
                detail = "正在同步 ${cur.targetHostName} 工作区$rttSuffix…",
            )
        }
    }

    internal fun completeHostSwitchOnSnapshot(serverId: String?) {
        val cur = hostSwitchProgress
        if (!cur.active) return
        if (cur.phase != HostSwitchPhase.CONNECTING && cur.phase != HostSwitchPhase.SYNCING) return
        if (serverId.isNullOrBlank() || hostIdMatchesSwitchTarget(cur.targetHostId, serverId)) {
            val label = if (cur.isInstantHotSwap) "已秒切至 ${cur.targetHostName}" else "已切换至 ${cur.targetHostName}"
            hostSwitchProgress = cur.copy(
                phase = HostSwitchPhase.DONE,
                progress = 100,
                detail = label,
            )
            scheduleHostSwitchAutoDismiss(cur.seq, 850L)
        }
    }

    internal fun clearHostSwitchProgressForTests() {
        hostSwitchProgress = HostSwitchProgress()
    }

    internal fun handleHostSwitchTimeout(seq: Long, targetName: String) {
        val cur = hostSwitchProgress
        if (cur.seq == seq && cur.active &&
            (cur.phase == HostSwitchPhase.CONNECTING || cur.phase == HostSwitchPhase.SYNCING)
        ) {
            hasNotifiedConnectionFailure = true
            val detail = if (cur.phase == HostSwitchPhase.SYNCING) {
                "同步 $targetName 超时"
            } else {
                "连接 $targetName 超时"
            }
            hostSwitchProgress = cur.copy(
                phase = HostSwitchPhase.FAILED,
                progress = 100,
                detail = detail,
            )
            notifyChanged(persistChat = false, persistBot = false)
            scheduleHostSwitchAutoDismiss(seq, 1800L)
        }
    }

    private fun standbyStatusLabelForHost(hostId: String): String {
        if (MiloRemoteClient.isHostHotStandby(hostId)) {
            val rtt = MiloRemoteClient.hotStandbyRttMs(hostId)
            return if (rtt != null) "秒切就绪 · ${rtt}ms" else "秒切就绪"
        }
        if (hostWorkspaceCache.containsKey(hostId)) {
            return "已缓存 · 已配对"
        }
        return "已配对"
    }

    private fun refreshStandbyBadgesInConnectedDevices() {
        for (i in connectedDevices.indices) {
            val dev = connectedDevices[i]
            if (!dev.isCurrent) {
                val nextLabel = standbyStatusLabelForHost(dev.id)
                if (dev.statusLabel != nextLabel) {
                    connectedDevices[i] = dev.copy(statusLabel = nextLabel)
                }
            }
        }
    }

    private fun cacheCurrentHostWorkspace(serverId: String) {
        val sid = serverId.trim()
        if (sid.isEmpty()) return
        hostWorkspaceCache[sid] = CachedHostWorkspace(
            serverId = sid,
            projects = projects.map { it.copy() },
            sessions = sessions.map { deepCopySession(it) },
            activeSessionId = activeSessionId,
            lastStandaloneSessionId = lastStandaloneSessionId,
            explicitlyViewingArchivedSessionId = explicitlyViewingArchivedSessionId,
            projectOverviewDrafts = projectOverviewDrafts.toMap(),
            projectOverviewAttachments = projectOverviewAttachments.mapValues { it.value.toList() },
            workspaceRev = loadedWorkspaceRev,
            bots = bots.map { it.copy(skills = it.skills.toMutableList(), memories = it.memories.toMutableList(), authorizedPeerIds = it.authorizedPeerIds.toMutableList()) },
            botConversations = botConversations.map { deepCopyBotConversation(it) },
            scheduledTasks = scheduledTasks.map { it.copy() },
            providerSubscriptions = providerSubscriptions.map { it.copy(quotaWindows = it.quotaWindows.toList()) },
            modelCatalog = modelCatalog.toList(),
            quota = quota,
            plugins = plugins.map { it.copy() },
            studioArtworks = studioArtworks.map { it.copy() },
            providerConfigs = providerConfigs.toMap(),
            executionSettings = captureHostExecutionSettings(),
            tunnelUrl = activeHostTunnelUrl,
            tailscaleEndpoints = activeHostTailscaleEndpoints.toList(),
            relayUrl = activeRelayUrl,
            cachedAtMs = System.currentTimeMillis(),
        )
    }

    internal fun cacheStandbySnapshot(snap: WireSnapshotPayload) {
        val sid = snap.serverId.trim()
        if (sid.isEmpty()) return
        // Never overwrite the actively loaded workspace cache with a background standby snapshot.
        if (loadedWorkspaceServerId != null && hostIdMatchesSwitchTarget(sid, loadedWorkspaceServerId)) {
            return
        }
        val buildAndStore = {
            val existing = hostWorkspaceCache[sid]
            val existingSessionsById = existing?.sessions?.associateBy { it.id }.orEmpty()
            val mergedSessions = snap.sessions.map { incoming ->
                val copy = deepCopySession(incoming)
                val prev = existingSessionsById[copy.id]
                if (prev != null) {
                    copy.copy(
                        draftText = prev.draftText,
                        stagedAttachments = if (copy.stagedAttachments.isEmpty() && prev.stagedAttachments.isNotEmpty()) {
                            prev.stagedAttachments.toList()
                        } else {
                            copy.stagedAttachments
                        },
                    )
                } else {
                    copy
                }
            }
            val existingActiveSessId = existing?.activeSessionId
            val preservedArchivedId = existing?.explicitlyViewingArchivedSessionId?.takeIf { aid ->
                aid == existingActiveSessId && mergedSessions.any { it.id == aid && it.isArchived }
            }
            val resolvedActiveSess = preservedArchivedId
                ?: existingActiveSessId?.takeIf { eid ->
                    mergedSessions.any { it.id == eid && !it.isArchived }
                }
                ?: mergedSessions.firstOrNull { !it.isArchived && it.parentSessionId == null }?.id
                ?: mergedSessions.firstOrNull { !it.isArchived }?.id
                ?: mergedSessions.firstOrNull()?.id
                ?: ""
            val resolvedLastStandalone = resolveStandaloneId(mergedSessions, resolvedActiveSess, existing?.lastStandaloneSessionId)

            hostWorkspaceCache[sid] = CachedHostWorkspace(
                serverId = sid,
                projects = snap.projects.map { it.copy() },
                sessions = mergedSessions,
                activeSessionId = resolvedActiveSess,
                lastStandaloneSessionId = resolvedLastStandalone,
                explicitlyViewingArchivedSessionId = preservedArchivedId,
                projectOverviewDrafts = existing?.projectOverviewDrafts.orEmpty(),
                projectOverviewAttachments = existing?.projectOverviewAttachments.orEmpty(),
                workspaceRev = snap.rev,
                bots = snap.bots.map { it.copy(skills = it.skills.toMutableList(), memories = it.memories.toMutableList(), authorizedPeerIds = it.authorizedPeerIds.toMutableList()) },
                botConversations = snap.botConversations.map { deepCopyBotConversation(it) },
                scheduledTasks = snap.scheduledTasks.map { it.copy() },
                providerSubscriptions = snap.providerSubscriptions.map { it.copy(quotaWindows = it.quotaWindows.toList()) },
                modelCatalog = snap.modelCatalog.toList(),
                quota = snap.quota,
                plugins = snap.plugins?.map { it.copy() },
                studioArtworks = snap.studioArtworks?.map { it.copy() } ?: emptyList(),
                providerConfigs = snap.providerConfigs.toMap(),
                executionSettings = snap.settings,
                tunnelUrl = snap.tunnelUrl,
                tailscaleEndpoints = snap.tailscaleEndpoints.toList(),
                relayUrl = snap.relayUrl,
                cachedAtMs = System.currentTimeMillis(),
            )
        }
        if (mainHandler != null) {
            // Deep-copy standby workspace off the main thread so background host sync never drops UI frames.
            standbyCacheExecutor.execute {
                buildAndStore()
                postToMain {
                    refreshStandbyBadgesInConnectedDevices()
                    notifyChanged(persistChat = false, persistBot = false)
                }
            }
        } else {
            buildAndStore()
            refreshStandbyBadgesInConnectedDevices()
            notifyChanged(persistChat = false, persistBot = false)
        }
    }

    private fun clearWorkspaceForIsolatedHostSwitch() {
        loadedWorkspaceServerId = null
        loadedWorkspaceRev = 0L
        pendingInChatSearchQuery = null
        pendingInChatSearchSessionId = null
        explicitlyViewingArchivedSessionId = null
        currentViewingProjectId = null
        chatSubPage = ChatSubPage.CHAT
        projects.clear()
        pinnableTiles.removeAll { it.kind == PinnableKind.PROJECT }
        dockItems.removeAll { it.kind == DockItemKind.PINNED_PROJECT }
        if (dockItems.none { it.id == activeDockId }) activeDockId = CORE_CHAT_ID
        sessions.clear()
        activeSessionId = ""
        lastStandaloneSessionId = ""
        projectOverviewDrafts.clear()
        projectOverviewAttachments.clear()
        bots.clear()
        botConversations.clear()
        pruneInvalidBotNavStack()
        scheduledTasks.clear()
        studioArtworks.clear()
        syncBotBadge()
    }

    private fun resolveStandaloneId(chats: List<ChatSession>, activeId: String, previousId: String?): String {
        fun ChatSession.isStandalone() = projectId == null && parentSessionId == null && !isArchived
        return chats.firstOrNull { it.id == activeId && it.isStandalone() }?.id
            ?: chats.firstOrNull { it.id == previousId && it.isStandalone() }?.id
            ?: chats.firstOrNull { it.isStandalone() }?.id.orEmpty()
    }

    private fun restoreCachedHostWorkspace(serverId: String): Boolean {
        val cached = hostWorkspaceCache[serverId.trim()] ?: return false
        if (cached.serverId.isNotBlank()) loadedWorkspaceServerId = cached.serverId
        loadedWorkspaceRev = cached.workspaceRev
        activeHostTunnelUrl = cached.tunnelUrl
        activeHostTailscaleEndpoints = cached.tailscaleEndpoints
        if (cached.relayUrl.isNotBlank()) activeRelayUrl = cached.relayUrl

        projects.clear()
        projects.addAll(cached.projects.map { it.copy() })
        pinnableTiles.removeAll { it.kind == PinnableKind.PROJECT }
        val validProjectIds = projects.map { it.id }.toSet()
        dockItems.removeAll { it.kind == DockItemKind.PINNED_PROJECT && it.targetId !in validProjectIds }
        if (dockItems.none { it.id == activeDockId }) activeDockId = CORE_CHAT_ID
        projects.forEach { proj -> syncProjectTileAndDock(proj) }

        projectOverviewDrafts.clear()
        projectOverviewDrafts.putAll(cached.projectOverviewDrafts)
        projectOverviewAttachments.clear()
        cached.projectOverviewAttachments.forEach { (pid, atts) ->
            projectOverviewAttachments[pid] = atts.toList()
        }

        sessions.clear()
        sessions.addAll(cached.sessions.map { deepCopySession(it) })
        explicitlyViewingArchivedSessionId = cached.explicitlyViewingArchivedSessionId?.takeIf { aid ->
            aid == cached.activeSessionId && sessions.any { it.id == aid && it.isArchived }
        }
        activeSessionId = explicitlyViewingArchivedSessionId
            ?: cached.activeSessionId.takeIf { id -> sessions.any { it.id == id && !it.isArchived } }
            ?: sessions.firstOrNull { !it.isArchived && it.parentSessionId == null }?.id
            ?: sessions.firstOrNull { !it.isArchived }?.id
            ?: sessions.firstOrNull()?.id
            ?: ""
        lastStandaloneSessionId = resolveStandaloneId(sessions, activeSessionId, cached.lastStandaloneSessionId)

        bots.clear()
        bots.addAll(cached.bots.map { it.copy(skills = it.skills.toMutableList(), memories = it.memories.toMutableList(), authorizedPeerIds = it.authorizedPeerIds.toMutableList()) })
        botConversations.clear()
        cached.botConversations.forEach { wc ->
            botConversations.add(
                reconcileIncomingBotConversation(
                    incoming = deepCopyBotConversation(wc),
                    old = null,
                    syncReadBackToRemote = false,
                    fromRemote = false,
                ),
            )
        }
        pruneInvalidBotNavStack()

        scheduledTasks.clear()
        scheduledTasks.addAll(cached.scheduledTasks.map { it.copy() })

        cached.plugins?.let { list ->
            if (list.isNotEmpty()) {
                plugins.clear()
                plugins.addAll(list.map { it.copy() })
            }
        }
        studioArtworks.clear()
        studioArtworks.addAll(cached.studioArtworks.map { it.copy() })
        if (cached.providerConfigs.isNotEmpty()) {
            providerConfigs = cached.providerConfigs.toMutableMap()
        }
        if (cached.providerSubscriptions.isNotEmpty()) {
            providerSubscriptions.clear()
            providerSubscriptions.addAll(cached.providerSubscriptions.map { it.copy(quotaWindows = it.quotaWindows.toList()) })
        }
        cached.executionSettings?.let { applyRemoteSettings(it) }
        if (cached.modelCatalog.isNotEmpty()) {
            applyLiveModelCatalog(cached.modelCatalog)
        }
        cached.quota?.let { quota = it }
        syncBotBadge()
        return true
    }

    fun selectHostDevice(deviceId: String): Boolean {
        val target = connectedDevices.firstOrNull { it.id == deviceId } ?: return false
        cancelDisconnectNoticeTimer()
        suppressDisconnectToastUntilConnected = false
        val prevCurrent = connectedDevices.firstOrNull { it.isCurrent }
        val currentLoadedSid = loadedWorkspaceServerId?.trim()?.takeIf { sid ->
            sid.isNotEmpty() && (
                (prevCurrent != null && hostIdMatchesSwitchTarget(prevCurrent.id, sid)) ||
                    connectedDevices.any { hostIdMatchesSwitchTarget(it.id, sid) } ||
                    hostIdMatchesSwitchTarget(sid, MiloRemoteClient.currentServerId)
                )
        }
        val isSameLoadedWorkspace = currentLoadedSid != null && hostIdMatchesSwitchTarget(target.id, currentLoadedSid)

        // Always persist the currently loaded host's live state (messages, drafts, selection) before switching.
        if (currentLoadedSid != null) {
            cacheCurrentHostWorkspace(currentLoadedSid)
        } else if (prevCurrent != null && prevCurrent.id != target.id) {
            cacheCurrentHostWorkspace(prevCurrent.id)
        }

        for (i in connectedDevices.indices) {
            val d = connectedDevices[i]
            connectedDevices[i] = d.copy(isCurrent = d.id == target.id)
        }

        // 1. 0ms UI swap / preservation:
        //    - Same loaded host: keep the live in-memory workspace intact (never roll back to an older cache).
        //    - Different host: clear host-scoped transient search state, restore target's cache if present,
        //      or isolate by clearing the previous host's data so workspaces never bleed across hosts.
        val workspaceReadyLocally: Boolean
        if (isSameLoadedWorkspace) {
            workspaceReadyLocally = true
        } else {
            pendingInChatSearchQuery = null
            pendingInChatSearchSessionId = null
            com.nexusai.app.runtime.LiveBrowserManager.clearAllSessions()
            val restoredFromCache = restoreCachedHostWorkspace(target.id)
            if (!restoredFromCache && currentLoadedSid != null) {
                clearWorkspaceForIsolatedHostSwitch()
            }
            workspaceReadyLocally = restoredFromCache
        }

        val expectedRev = if (isSameLoadedWorkspace) {
            loadedWorkspaceRev
        } else {
            hostWorkspaceCache[target.id.trim()]?.workspaceRev ?: 0L
        }
        val clientLastRev = if (isSameLoadedWorkspace) {
            MiloRemoteClient.lastAppliedRev()
        } else {
            MiloRemoteClient.standbyHostLastRev(deviceId)
        }
        val revDisagrees = expectedRev > 0L && clientLastRev > 0L && clientLastRev != expectedRev
        val requireFullSnapshot = !workspaceReadyLocally || revDisagrees

        // 2. < 1ms E2EE socket hot-swap: if target is pre-warmed in standby pool, promote synchronously!
        val instantSwitched = MiloRemoteClient.tryInstantSelectPairedHost(
            deviceId,
            requireFullSnapshot = requireFullSnapshot,
            expectedRev = expectedRev.takeIf { it > 0L },
        )
        val seq = ++hostSwitchSeqCounter
        if (instantSwitched) {
            isRemoteConnected = true
            activeSafetyCode = MiloRemoteClient.activeSafetyCode
            activeE2EEProtocol = MiloRemoteClient.activeE2EEProtocol
            activeTransportLabel = MiloRemoteClient.activeTransportKind.label
            val needsSnapshotSync = requireFullSnapshot || MiloRemoteClient.lastHotSwapNeedsSync
            hostSwitchProgress = HostSwitchProgress(
                active = true,
                targetHostId = target.id,
                targetHostName = target.name,
                targetOsKind = target.osKind,
                phase = HostSwitchPhase.SYNCING,
                progress = if (needsSnapshotSync) 64 else 48,
                detail = if (needsSnapshotSync) "正在同步 ${target.name} 工作区…" else "正在切换至 ${target.name}…",
                isInstantHotSwap = true,
                seq = seq,
            )
            refreshStandbyBadgesInConnectedDevices()
            notifyChanged()
            if (!needsSnapshotSync) {
                postToMainDelayed(180L) {
                    val cur = hostSwitchProgress
                    if (cur.seq == seq && cur.active && cur.phase != HostSwitchPhase.DONE) {
                        hostSwitchProgress = cur.copy(
                            phase = HostSwitchPhase.DONE,
                            progress = 100,
                            detail = "已秒切至 ${target.name}",
                        )
                        notifyChanged()
                        scheduleHostSwitchAutoDismiss(seq, 800L)
                    }
                }
            } else {
                postToMainDelayed(4500L) {
                    handleHostSwitchTimeout(seq, target.name)
                }
            }
            val cacheAgeMs = System.currentTimeMillis() - (hostWorkspaceCache[target.id]?.cachedAtMs ?: 0L)
            if (cacheAgeMs > 25_000L) {
                refreshHostSubscriptions()
            }
            return true
        }

        // 3. Cold fallback: UI already shows live/cached workspace (if any) while Happy-Eyeballs connects in background.
        hostSwitchProgress = HostSwitchProgress(
            active = true,
            targetHostId = target.id,
            targetHostName = target.name,
            targetOsKind = target.osKind,
            phase = HostSwitchPhase.CONNECTING,
            progress = 20,
            detail = "正在连接 ${target.name}…",
            isInstantHotSwap = false,
            seq = seq,
        )
        refreshStandbyBadgesInConnectedDevices()
        notifyChanged()
        val ep = hostEndpoints[deviceId]
        Thread {
            if (hostSwitchSeqCounter != seq) return@Thread
            val selectedSaved = MiloRemoteClient.selectPairedHost(deviceId, forceFullSnapshot = requireFullSnapshot)
            if (hostSwitchSeqCounter != seq) return@Thread
            if (selectedSaved) {
                // If standby warming finished just before selectPairedHost ran, tryInstantSelectPairedHost
                // promoted the socket synchronously; ensure progress never stalls waiting for a snapshot.
                if (MiloRemoteClient.isConnected &&
                    hostIdMatchesSwitchTarget(target.id, MiloRemoteClient.currentServerId) &&
                    !MiloRemoteClient.lastHotSwapNeedsSync
                ) {
                    if (requireFullSnapshot) {
                        MiloRemoteClient.fireRPC(
                            "hello",
                            org.json.JSONObject().apply {
                                put("lastRev", 0L)
                                put("compactSnapshot", true)
                            },
                        )
                    } else {
                        postToMain {
                            val cur = hostSwitchProgress
                            if (cur.seq == seq && cur.active &&
                                (cur.phase == HostSwitchPhase.CONNECTING || cur.phase == HostSwitchPhase.SYNCING)
                            ) {
                                completeHostSwitchOnSnapshot(MiloRemoteClient.currentServerId)
                                notifyChanged()
                            }
                        }
                    }
                }
                return@Thread
            }
            val directStarted = if (ep != null) MiloRemoteClient.connectDirect(ep) else false
            if (!directStarted && hostSwitchSeqCounter == seq) {
                postToMain {
                    val cur = hostSwitchProgress
                    if (cur.seq == seq && cur.active) {
                        hasNotifiedConnectionFailure = true
                        hostSwitchProgress = cur.copy(
                            phase = HostSwitchPhase.FAILED,
                            progress = 100,
                            detail = "无法连接 ${target.name}",
                        )
                        notifyChanged()
                        scheduleHostSwitchAutoDismiss(seq, 1800L)
                    }
                }
            }
        }.start()
        postToMainDelayed(9000L) {
            handleHostSwitchTimeout(seq, target.name)
        }
        return true
    }

    fun connectDirectHost(
        hostOrUrl: String,
        onResult: (MiloRemoteClient.DirectConnectResult) -> Unit = {},
    ) {
        Thread {
            val res = MiloRemoteClient.connectDirectWithResult(hostOrUrl)
            postToMain {
                if (res.ok) {
                    applyDirectConnectUiResult(res)
                }
                onResult(res)
            }
        }.start()
    }

    private fun applyDirectConnectUiResult(res: MiloRemoteClient.DirectConnectResult) {
        val cleanName = res.hostName.ifBlank { res.wsUrl }
        val hostId = res.hostId.ifBlank { res.serverId.ifBlank { nextUid("host") } }
        connectedDevices.removeAll {
            it.id == hostId ||
                (res.serverId.isNotBlank() && it.id == res.serverId) ||
                (res.wsUrl.isNotBlank() && hostEndpoints[it.id] == res.wsUrl)
        }
        for (i in connectedDevices.indices) {
            connectedDevices[i] = connectedDevices[i].copy(isCurrent = false)
        }
        activeTransportLabel = res.transport.label
        val rttText = if (res.rttMs != null) "${res.rttMs}ms · ${res.transport.label}" else res.transport.label
        connectedDevices.add(
            0,
            ConnectedDevice(
                id = hostId,
                name = cleanName,
                platform = res.transport.label,
                statusLabel = rttText,
                isCurrent = true,
                osKind = res.osKind,
            ),
        )
        if (res.wsUrl.isNotBlank()) {
            hostEndpoints[hostId] = res.wsUrl
        }
        notifyChanged()
    }

    fun connectHostOrOffer(
        hostOrUrl: String,
        deviceName: String = (Build.MODEL ?: "Android Phone"),
        onPendingApproval: (hostName: String) -> Unit = {},
        onResult: (ok: Boolean, message: String) -> Unit = { _, _ -> },
    ) {
        val clean = hostOrUrl.trim()
        if (clean.isEmpty()) {
            onResult(false, "请填写电脑地址或粘贴连接链接")
            return
        }
        if (MiloOfferCodec.isOfferInput(clean)) {
            pairAndConnectOfferUri(
                offerUri = clean,
                deviceName = deviceName,
                pollApprovalMs = 60_000L,
                onPendingApproval = onPendingApproval,
            ) { res ->
                val msg = when {
                    res.ok -> "已连接「${res.hostName}」"
                    res.pendingApproval -> res.error.ifBlank { "请在电脑上点「允许」" }
                    else -> res.error.ifBlank { "连接失败，请重试" }
                }
                onResult(res.ok, msg)
            }
            return
        }
        Thread {
            MiloRemoteClient.beginManualConnect()
            try {
                val direct = MiloRemoteClient.connectDirectWithResult(clean)
                if (direct.ok) {
                    postToMain {
                        applyDirectConnectUiResult(direct)
                        onResult(true, "已连接「${direct.hostName}」")
                    }
                    return@Thread
                }
                if (!direct.needsPairing) {
                    postToMain {
                        onResult(false, direct.error.ifBlank { "连接失败，请检查地址和网络" })
                    }
                    return@Thread
                }
                // First-time unpaired computer: AirDrop-style approval request (no pairing code!).
                val approvalRes = MiloRemoteClient.requestDirectPairingApproval(
                    hostOrUrl = clean,
                    deviceName = deviceName,
                    pollApprovalMs = 60_000L,
                    onPendingApproval = onPendingApproval,
                )
                postToMain {
                    applyPairExchangeUiResult(approvalRes, direct.hostName.ifBlank { clean })
                    val msg = when {
                        approvalRes.ok -> "已连接「${approvalRes.hostName}」"
                        approvalRes.pendingApproval -> approvalRes.error.ifBlank { "请在电脑上点「允许」" }
                        else -> approvalRes.error.ifBlank { "连接失败，请重试" }
                    }
                    onResult(approvalRes.ok, msg)
                }
            } finally {
                MiloRemoteClient.endManualConnect()
            }
        }.start()
    }

    fun pairAndConnectOfferUri(
        offerUri: String,
        deviceName: String = (Build.MODEL ?: "Android Phone"),
        pollApprovalMs: Long = 60_000L,
        onPendingApproval: (hostName: String) -> Unit = {},
        onResult: (MiloRemoteClient.PairExchangeResult) -> Unit = {},
    ) {
        Thread {
            val res = MiloRemoteClient.pairWithOfferUriResult(offerUri, deviceName, pollApprovalMs, onPendingApproval)
            postToMain {
                applyPairExchangeUiResult(res, res.wsUrl.ifBlank { "Offer Host" })
                onResult(res)
            }
        }.start()
    }

    fun connectViaSshTunnel(
        config: com.nexusai.app.runtime.SshTunnelConfig,
        deviceName: String = (Build.MODEL ?: "Android Phone"),
        onPendingApproval: (hostName: String) -> Unit = {},
        onResult: (ok: Boolean, message: String, hostKeyMismatch: Boolean) -> Unit = { _, _, _ -> },
    ) {
        Thread {
            MiloRemoteClient.beginManualConnect()
            try {
                val sshRes = com.nexusai.app.runtime.MiloSshTunnelManager.connect(config)
                if (!sshRes.ok) {
                    postToMain { onResult(false, sshRes.error, sshRes.hostKeyMismatch) }
                    return@Thread
                }
                // 1. If this phone already paired with this computer before, connect straight away.
                val directRes = MiloRemoteClient.connectDirectWithResult(sshRes.localWsUrl)
                if (directRes.ok) {
                    postToMain {
                        applyDirectConnectUiResult(directRes)
                        onResult(true, "已通过 SSH 连接「${directRes.hostName.ifBlank { sshRes.targetLabel }}」", false)
                    }
                    return@Thread
                }
                // 2. First-time SSH login: auto-authenticate via the remote user's local_auth_token (zero code, zero click!).
                if (directRes.needsPairing && sshRes.localAuthToken.isNotBlank()) {
                    val sshAuthRes = MiloRemoteClient.pairViaSshAutoAuth(
                        localWsUrl = sshRes.localWsUrl,
                        remoteLocalAuthToken = sshRes.localAuthToken,
                        deviceName = deviceName,
                    )
                    if (!sshAuthRes.ok && !sshAuthRes.pendingApproval) {
                        com.nexusai.app.runtime.MiloSshTunnelManager.disconnect()
                    }
                    postToMain {
                        applyPairExchangeUiResult(sshAuthRes, sshRes.targetLabel)
                        notifyChanged()
                        val msg = if (sshAuthRes.ok) {
                            "已通过 SSH 自动认证连接「${sshAuthRes.hostName.ifBlank { sshRes.targetLabel }}」"
                        } else {
                            sshAuthRes.error.ifBlank { "SSH 隧道已通，但自动认证失败" }
                        }
                        onResult(sshAuthRes.ok, msg, false)
                    }
                    return@Thread
                }
                // 3. Jump-box / bastion SSH without direct local_auth_token: AirDrop-style approval on target host.
                if (directRes.needsPairing) {
                    val appRes = MiloRemoteClient.requestDirectPairingApproval(
                        hostOrUrl = sshRes.localWsUrl,
                        deviceName = deviceName,
                        pollApprovalMs = 60_000L,
                        onPendingApproval = onPendingApproval,
                    )
                    if (!appRes.ok && !appRes.pendingApproval) {
                        com.nexusai.app.runtime.MiloSshTunnelManager.disconnect()
                    }
                    postToMain {
                        applyPairExchangeUiResult(appRes, sshRes.targetLabel)
                        notifyChanged()
                        val msg = when {
                            appRes.ok -> "已通过 SSH 连接「${appRes.hostName.ifBlank { sshRes.targetLabel }}」"
                            else -> appRes.error.ifBlank { "请在电脑上点击「允许」确认 SSH 连接" }
                        }
                        onResult(appRes.ok, msg, false)
                    }
                    return@Thread
                }
                com.nexusai.app.runtime.MiloSshTunnelManager.disconnect()
                postToMain {
                    notifyChanged()
                    onResult(false, directRes.error.ifBlank { "SSH 隧道已通，但无法连接到电脑端 Milo" }, false)
                }
            } finally {
                MiloRemoteClient.endManualConnect()
            }
        }.start()
    }

    fun disconnectSshTunnel() {
        val wasSsh = com.nexusai.app.runtime.MiloSshTunnelManager.isConnected
        if (wasSsh) {
            cancelDisconnectNoticeTimer()
            suppressDisconnectToastUntilConnected = true
        }
        Thread {
            com.nexusai.app.runtime.MiloSshTunnelManager.disconnect()
            if (wasSsh) {
                postToMain { notifyChanged() }
            }
        }.start()
    }

    private fun applyPairExchangeUiResult(res: MiloRemoteClient.PairExchangeResult, fallbackLabel: String) {
        if (!res.ok) return
        val cleanName = res.hostName.ifBlank { fallbackLabel }
        val hostId = res.serverId.ifBlank { res.hostId.ifBlank { nextUid("host") } }
        connectedDevices.removeAll {
            it.id == hostId ||
                (res.hostId.isNotBlank() && it.id == res.hostId) ||
                (res.serverId.isNotBlank() && it.id == res.serverId) ||
                (res.wsUrl.isNotBlank() && hostEndpoints[it.id] == res.wsUrl)
        }
        for (i in connectedDevices.indices) {
            connectedDevices[i] = connectedDevices[i].copy(isCurrent = false)
        }
        if (res.safetyFingerprint.isNotBlank()) activeSafetyCode = res.safetyFingerprint
        activeTransportLabel = res.transport.label
        connectedDevices.add(
            0,
            ConnectedDevice(
                id = hostId,
                name = cleanName,
                platform = res.transport.label,
                statusLabel = "连接中 · ${res.transport.label}",
                isCurrent = true,
                osKind = res.osKind,
            ),
        )
        if (res.wsUrl.isNotBlank()) {
            hostEndpoints[hostId] = res.wsUrl
        }
        notifyChanged()
    }

    fun addHostDevice(
        name: String,
        endpoint: String,
        osKind: HostOsKind? = null,
    ): ConnectedDevice {
        val cleanName = name.trim().ifEmpty { "Host-${connectedDevices.size + 1}" }
        val resolvedOs = osKind ?: when {
            cleanName.contains("mac", ignoreCase = true) || cleanName.contains("apple", ignoreCase = true) -> HostOsKind.MACOS
            cleanName.contains("win", ignoreCase = true) -> HostOsKind.WINDOWS
            else -> HostOsKind.LINUX
        }
        val normalizedWs = MiloHostDiscovery.normalizeWSUrl(endpoint)
        val latencyOnly = Regex("""\d+\s*ms""", RegexOption.IGNORE_CASE)
            .find(endpoint)
            ?.value
            ?.replace(" ", "")
            ?.lowercase()
            ?: "12ms"
        for (i in connectedDevices.indices) {
            connectedDevices[i] = connectedDevices[i].copy(isCurrent = false)
        }
        val device = ConnectedDevice(
            id = nextUid("host"),
            name = cleanName,
            platform = "",
            statusLabel = latencyOnly,
            isCurrent = true,
            osKind = resolvedOs,
        )
        connectedDevices.add(0, device)
        if (normalizedWs != null) {
            hostEndpoints[device.id] = normalizedWs
            MiloRemoteClient.connectDirect(normalizedWs)
        }
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "host.add",
                JSONObject().apply {
                    put("id", device.id)
                    put("name", device.name)
                    put("platform", device.platform)
                    put("statusLabel", device.statusLabel)
                    put("isCurrent", device.isCurrent)
                    put("osKind", device.osKind.name)
                    if (normalizedWs != null) put("endpoint", normalizedWs)
                },
            )
        }
        refreshHostSubscriptions()
        return device
    }

    fun toggleProviderSubscription(provider: String): Boolean {
        val idx = providerSubscriptions.indexOfFirst { it.provider == provider }
        if (idx < 0) return false
        val current = providerSubscriptions[idx].isEnabled
        if (!current && !providerSubscriptions[idx].authenticated) {
            return false
        }
        if (current && providerSubscriptions.count { it.isEnabled } <= 1) {
            return true
        }
        val next = !current
        providerSubscriptions[idx] = providerSubscriptions[idx].copy(isEnabled = next)
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "subscriptions.toggle",
                JSONObject().apply {
                    put("provider", provider)
                    put("enabled", next)
                },
            )
        }
        reconcileUnconfiguredDefaultAndBlankSessions()
        notifyChanged()
        return next
    }

    fun configureProvider(
        provider: String,
        apiKey: String,
        baseUrl: String,
        defaultModel: String,
        customModels: List<String>,
        clearApiKey: Boolean = false,
        enabled: Boolean? = null,
        onDone: (Boolean) -> Unit = {},
    ) {
        val ctx = appContext
        val cleanKey = apiKey.trim()
        val cleanBase = baseUrl.trim()
        val cleanDefault = defaultModel.trim()
        val cleanCustom = customModels.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val effectiveApiKeyArg: String? = when {
            clearApiKey -> ""
            cleanKey.isNotEmpty() -> cleanKey
            else -> null
        }
        if (ctx != null) {
            MobileDirectApiClient.saveConfig(
                context = ctx,
                provider = provider,
                apiKey = effectiveApiKeyArg,
                baseUrl = cleanBase,
                defaultModel = cleanDefault,
                customModels = cleanCustom,
            )
        }
        val prevCustom = providerConfigs[provider]?.customModels.orEmpty().toSet()
        val nextHasKey = when {
            clearApiKey -> false
            cleanKey.isNotEmpty() -> true
            else -> providerConfigs[provider]?.hasApiKey == true
        }
        val updatedCfg = ProviderUserConfig(
            provider = provider,
            baseUrl = cleanBase,
            defaultModel = cleanDefault,
            customModels = cleanCustom,
            hasApiKey = nextHasKey,
        )
        providerConfigs = providerConfigs.toMutableMap().apply { put(provider, updatedCfg) }
        val sIdx = providerSubscriptions.indexOfFirst { it.provider == provider }
        if (sIdx >= 0) {
            val hasKeyOrBase = nextHasKey || cleanBase.isNotBlank()
            val nextAuth = if (clearApiKey && cleanBase.isBlank()) {
                if (provider == "DeepSeek" || provider == "Custom" || !MiloRemoteClient.isConnected) false else providerSubscriptions[sIdx].authenticated
            } else {
                hasKeyOrBase || providerSubscriptions[sIdx].authenticated
            }
            val nextEnabled = enabled ?: if (!nextAuth) false else providerSubscriptions[sIdx].isEnabled
            providerSubscriptions[sIdx] = providerSubscriptions[sIdx].copy(
                authenticated = nextAuth,
                isEnabled = nextEnabled,
                hasApiKey = nextHasKey,
                baseUrl = cleanBase,
                windowRemainingPercent = if (hasKeyOrBase && providerSubscriptions[sIdx].windowRemainingPercent == 0) 100 else providerSubscriptions[sIdx].windowRemainingPercent,
                windowResetLabel = when {
                    clearApiKey && !nextAuth -> "未连接 API"
                    cleanKey.isNotBlank() -> "已配置 API Key"
                    else -> providerSubscriptions[sIdx].windowResetLabel
                },
            )
        }
        // Sync custom model entries in modelCatalog (remove deleted custom models, add new ones).
        val removedCustom = prevCustom - cleanCustom.toSet()
        if (removedCustom.isNotEmpty()) {
            modelCatalog = modelCatalog.filterNot { it.provider == provider && it.tag == "自定义" && it.name in removedCustom }
        }
        cleanCustom.forEach { mName ->
            if (modelCatalog.none { it.provider == provider && it.name == mName }) {
                modelCatalog = modelCatalog + ModelOption(
                    provider = provider,
                    name = mName,
                    tag = "自定义",
                    contextWindowTokens = 128_000,
                )
            }
        }
        reconcileUnconfiguredDefaultAndBlankSessions()
        notifyChanged()
        if (MiloRemoteClient.isConnected) {
            Thread {
                val ok = MiloRemoteClient.configureProviderBlocking(
                    provider = provider,
                    apiKey = effectiveApiKeyArg,
                    baseUrl = cleanBase,
                    defaultModel = cleanDefault,
                    customModels = cleanCustom,
                    clearApiKey = clearApiKey,
                    enabled = enabled,
                )
                postToMain {
                    if (ok) refreshHostSubscriptionsAsync()
                    onDone(ok)
                }
            }.start()
        } else {
            onDone(true)
        }
    }

    fun checkProviderUpdateAsync(
        provider: String,
        onDone: (com.nexusai.app.model.ProviderUpdateCheckResult) -> Unit,
    ) {
        if (!MiloRemoteClient.isConnected) {
            onDone(
                com.nexusai.app.model.ProviderUpdateCheckResult(
                    ok = false,
                    provider = provider,
                    error = L("未连接到宿主机", "Host not connected"),
                ),
            )
            return
        }
        val originHostSid = loadedWorkspaceServerId
        Thread {
            val resp = MiloRemoteClient.checkProviderUpdateBlocking(provider)
            val err = resp?.optString("error", "").orEmpty().ifBlank { null }
            val resultObj = resp?.optJSONObject("result")
            val ok = err == null && resultObj?.optBoolean("ok", true) == true
            val latest = resultObj?.optString("latestVersion", "").orEmpty()
            val cur = resultObj?.optString("currentVersion", "").orEmpty()
            val status = resultObj?.optString("updateStatus", "unchecked").orEmpty().ifBlank { "unchecked" }
            val subsArr = resultObj?.optJSONArray("subscriptions")
            val decodedSubs = subsArr?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { add(MiloWireCodec.decodeSubscription(it)) }
                    }
                }
            }
            postToMain {
                if (originHostSid != loadedWorkspaceServerId) return@postToMain
                if (!decodedSubs.isNullOrEmpty()) {
                    providerSubscriptions.clear()
                    providerSubscriptions.addAll(decodedSubs)
                    notifyChanged()
                } else if (ok) {
                    val idx = providerSubscriptions.indexOfFirst { it.provider == provider }
                    if (idx >= 0) {
                        providerSubscriptions[idx] = providerSubscriptions[idx].copy(
                            latestVersion = latest,
                            updateStatus = status,
                        )
                        notifyChanged()
                    }
                }
                onDone(
                    com.nexusai.app.model.ProviderUpdateCheckResult(
                        ok = ok,
                        provider = provider,
                        currentVersion = cur,
                        latestVersion = latest,
                        updateStatus = status,
                        error = err ?: if (!ok) L("版本检测失败", "Version check failed") else null,
                    ),
                )
            }
        }.start()
    }

    fun updateProviderCliAsync(
        provider: String,
        onDone: (Boolean, String, String?) -> Unit,
    ) {
        if (!MiloRemoteClient.isConnected) {
            onDone(false, "", L("未连接到宿主机", "Host not connected"))
            return
        }
        val originHostSid = loadedWorkspaceServerId
        Thread {
            val resp = MiloRemoteClient.updateProviderCliBlocking(provider)
            val err = resp?.optString("error", "").orEmpty().ifBlank { null }
            val resultObj = resp?.optJSONObject("result")
            val ok = err == null && resultObj?.optBoolean("ok", true) == true
            val curVer = resultObj?.optString("currentVersion", "").orEmpty()
            val subsArr = resultObj?.optJSONArray("subscriptions")
            val decodedSubs = subsArr?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { add(MiloWireCodec.decodeSubscription(it)) }
                    }
                }
            }
            postToMain {
                if (originHostSid != loadedWorkspaceServerId) return@postToMain
                if (!decodedSubs.isNullOrEmpty()) {
                    providerSubscriptions.clear()
                    providerSubscriptions.addAll(decodedSubs)
                    notifyChanged()
                } else if (ok) {
                    refreshHostSubscriptionsAsync()
                }
                onDone(ok, curVer, err ?: if (!ok) L("更新失败", "Update failed") else null)
            }
        }.start()
    }

    fun runProviderAuthActionAsync(
        provider: String,
        action: String,
        onDone: (com.nexusai.app.model.ProviderAuthActionResult) -> Unit,
    ) {
        if (!MiloRemoteClient.isConnected) {
            onDone(
                com.nexusai.app.model.ProviderAuthActionResult(
                    ok = false,
                    provider = provider,
                    action = action,
                    error = L("未连接到宿主机", "Host not connected"),
                ),
            )
            return
        }
        Thread {
            val resp = MiloRemoteClient.runProviderAuthActionBlocking(provider, action)
            val err = resp?.optString("error", "").orEmpty().ifBlank { null }
            val resultObj = resp?.optJSONObject("result")
            val ok = err == null && resultObj?.optBoolean("ok", true) == true
            val res = com.nexusai.app.model.ProviderAuthActionResult(
                ok = ok,
                provider = provider,
                action = action,
                started = resultObj?.optBoolean("started", false) == true,
                authUrl = resultObj?.optString("authUrl", "").orEmpty(),
                command = resultObj?.optString("command", "").orEmpty(),
                message = resultObj?.optString("message", "").orEmpty(),
                error = err ?: if (!ok) L("账户操作失败", "Auth action failed") else null,
            )
            postToMain { onDone(res) }
        }.start()
    }

    fun fetchOpenCodeConfigAsync(onDone: (com.nexusai.app.model.OpenCodeModelConfig?) -> Unit) {
        if (!MiloRemoteClient.isConnected) {
            val localModels = modelCatalog.filter { it.provider == "OpenCode" }.map { it.slug?.ifBlank { null } ?: it.name }
            onDone(com.nexusai.app.model.OpenCodeModelConfig(availableModels = localModels))
            return
        }
        Thread {
            val resp = MiloRemoteClient.fetchOpenCodeConfigBlocking()
            val r = resp?.optJSONObject("result")
            val cfg = if (r != null) {
                val arr = r.optJSONArray("availableModels")
                val models = buildList {
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optString(i, "").takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                }
                com.nexusai.app.model.OpenCodeModelConfig(
                    configPath = r.optString("configPath", ""),
                    model = r.optString("model", ""),
                    smallModel = r.optString("smallModel", ""),
                    availableModels = models,
                )
            } else {
                null
            }
            postToMain { onDone(cfg) }
        }.start()
    }

    fun saveOpenCodeConfigAsync(
        model: String,
        smallModel: String,
        onDone: (Boolean, String?) -> Unit,
    ) {
        if (!MiloRemoteClient.isConnected) {
            onDone(false, L("未连接到宿主机", "Host not connected"))
            return
        }
        Thread {
            val resp = MiloRemoteClient.saveOpenCodeConfigBlocking(model, smallModel)
            val err = resp?.optString("error", "").orEmpty().ifBlank { null }
            val r = resp?.optJSONObject("result")
            val ok = err == null && r?.optBoolean("ok", true) == true
            postToMain {
                if (ok) refreshHostSubscriptionsAsync()
                onDone(ok, err ?: if (!ok) L("保存失败", "Failed to save") else null)
            }
        }.start()
    }

    fun configureRelay(relayUrl: String, onDone: (Boolean) -> Unit = {}) {
        val clean = relayUrl.trim()
        activeRelayUrl = clean
        appContext?.getSharedPreferences("milo_app_prefs", Context.MODE_PRIVATE)
            ?.edit()
            ?.putString("relay_url", clean)
            ?.apply()
        reconcileUnconfiguredDefaultAndBlankSessions()
        notifyChanged()
        if (MiloRemoteClient.isConnected) {
            Thread {
                val ok = MiloRemoteClient.configureRelayBlocking(clean)
                postToMain { onDone(ok) }
            }.start()
        } else {
            onDone(true)
        }
    }

    fun isProviderEnabled(provider: String): Boolean =
        providerSubscriptions.firstOrNull { it.provider == provider }?.isEnabled != false

    private fun reconcileUnconfiguredDefaultAndBlankSessions() {
        val hasAnyConfigured = availableProviders().any { isProviderConfigured(it) }
        if (!hasAnyConfigured) return
        val selectable = configuredProvidersForSelector()
        if (selectable.isEmpty()) return

        val keepExplicitDefault = hasUserExplicitDefaultModel && isProviderEnabled(defaultProviderName)
        if (!keepExplicitDefault && defaultProviderName !in selectable) {
            val fallbackProv = selectable.first()
            val fallbackOpt = modelCatalog.firstOrNull { it.provider == fallbackProv }
                ?: ModelOption(
                    provider = fallbackProv,
                    name = providerConfigs[fallbackProv]?.defaultModel?.ifBlank { fallbackProv } ?: fallbackProv,
                    tag = "",
                    contextWindowTokens = 128_000,
                )
            defaultProviderName = fallbackOpt.provider
            defaultModelName = fallbackOpt.name
            defaultReasoningEffort = coerceEffortForModel(defaultProviderName, defaultModelName, defaultReasoningEffort)
            defaultFastMode = defaultFastMode && fallbackOpt.supportsFastMode
        }

        for (idx in sessions.indices) {
            val s = sessions[idx]
            val preserveUserChoice = keepExplicitDefault && s.providerName == defaultProviderName
            if (isUntouchedBlankSession(s) && s.providerName !in selectable && !preserveUserChoice) {
                sessions[idx] = s.copy(
                    providerName = defaultProviderName,
                    modelName = defaultModelName,
                    reasoningEffort = defaultReasoningEffort,
                    permission = defaultModelPermission,
                    fastMode = defaultFastMode,
                )
            }
        }
    }

    @Volatile
    var isRefreshingHostModels: Boolean = false
        private set

    fun refreshHostSubscriptions(): Int {
        refreshHostSubscriptionsAsync()
        return providerSubscriptions.count { it.isEnabled }
    }

    fun refreshHostSubscriptionsAsync(onDone: ((Boolean, Int) -> Unit)? = null) {
        if (!MiloRemoteClient.isConnected) {
            isRefreshingHostModels = false
            notifyChanged()
            onDone?.invoke(false, providerSubscriptions.count { it.isEnabled })
            return
        }
        if (isRefreshingHostModels) {
            return
        }
        isRefreshingHostModels = true
        notifyChanged()
        val originHostSid = loadedWorkspaceServerId
        Thread {
            var resp = MiloRemoteClient.callRPCBlocking("models.refresh", JSONObject(), 30_000L)
            var ok = resp?.optBoolean("ok", false) == true
            val errMsg = resp?.optString("error", "").orEmpty()
            if (!ok && errMsg.contains("unknown method", ignoreCase = true)) {
                resp = MiloRemoteClient.callRPCBlocking("subscriptions.refresh", JSONObject(), 30_000L)
                ok = resp?.optBoolean("ok", false) == true
            }

            val resObj = resp?.optJSONObject("result")
            val subsArr = resObj?.optJSONArray("subscriptions") ?: resp?.optJSONArray("result")
            val decodedSubs = if (ok && subsArr != null) {
                buildList {
                    for (i in 0 until subsArr.length()) {
                        subsArr.optJSONObject(i)?.let { add(MiloWireCodec.decodeSubscription(it)) }
                    }
                }
            } else {
                emptyList()
            }
            val catalogArr = resObj?.optJSONArray("modelCatalog")
            val decodedCatalog = if (ok && catalogArr != null) {
                buildList {
                    for (i in 0 until catalogArr.length()) {
                        catalogArr.optJSONObject(i)?.let { add(MiloWireCodec.decodeModelOption(it)) }
                    }
                }
            } else {
                emptyList()
            }
            val decodedQuota = resObj?.optJSONObject("quota")?.let { q ->
                QuotaSnapshot(
                    planName = q.optString("planName", "LOCAL HOST"),
                    remainingPercent = q.optInt("remainingPercent", 100),
                    fastRequestsRemaining = q.optInt("fastRequestsRemaining", 0),
                    fastRequestsTotal = q.optInt("fastRequestsTotal", 0),
                    tokenBalanceLabel = q.optString("tokenBalanceLabel", "0"),
                    drawingCredits = q.optInt("drawingCredits", 0),
                    resetCountdown = q.optString("resetCountdown", "实时计量"),
                    tokensUsed = q.optLong("tokensUsed", 0L),
                )
            }

            postToMain {
                isRefreshingHostModels = false
                if (originHostSid != loadedWorkspaceServerId) {
                    notifyChanged(persistChat = false, persistBot = false)
                    return@postToMain
                }
                if (decodedSubs.isNotEmpty()) {
                    providerSubscriptions.clear()
                    providerSubscriptions.addAll(decodedSubs)
                }
                if (decodedCatalog.isNotEmpty()) {
                    applyLiveModelCatalog(decodedCatalog)
                }
                if (decodedQuota != null) {
                    quota = decodedQuota
                }
                notifyChanged()
                onDone?.invoke(ok, providerSubscriptions.count { it.isEnabled })
            }
        }.start()
    }

    fun signOutOtherDevices(): Int {
        val before = connectedDevices.size
        val keepSet = connectedDevices
            .filter { it.isCurrent }
            .flatMap { listOfNotNull(it.id, hostEndpoints[it.id]) }
            .toSet()
        val removedIds = connectedDevices.filterNot { it.isCurrent }.map { it.id }
        connectedDevices.removeAll { !it.isCurrent }
        removedIds.forEach { hostEndpoints.remove(it) }
        val removedPersisted = MiloRemoteClient.removeOtherPairedHosts(keepSet)
        val removed = maxOf(before - connectedDevices.size, removedPersisted)
        if (removed > 0) {
            notifyChanged()
        }
        return removed
    }

    val pinnableTiles: MutableList<PinnableTile> = mutableListOf(
        PinnableTile(
            id = "tile_projects",
            title = "项目",
            subtitle = "管理项目与代码仓库",
            badge = "入口",
            icon = AppIcon.FOLDER,
            accentColor = 0xFF1F6F58.toInt(),
            kind = PinnableKind.FEATURE,
            targetId = "feat_projects",
        ),
        PinnableTile(
            id = "tile_chief",
            title = "幕僚长",
            subtitle = "多引擎总控与任务派发",
            badge = "入口",
            icon = AppIcon.SPARKLE,
            accentColor = 0xFF6D28D9.toInt(),
            kind = PinnableKind.FEATURE,
            targetId = "feat_chief",
        ),
        PinnableTile(
            id = "tile_scheduled_tasks",
            title = "定时任务",
            subtitle = "定时执行与自动提醒",
            badge = "入口",
            icon = AppIcon.CLOCK,
            accentColor = 0xFF0F766E.toInt(),
            kind = PinnableKind.FEATURE,
            targetId = "feat_scheduled_tasks",
        ),
        PinnableTile(
            id = "tile_miniprograms",
            title = "小程序",
            subtitle = "轻工具集合 · 即用即走",
            badge = "入口",
            icon = AppIcon.MINI_PROGRAM,
            accentColor = 0xFF0EA5E9.toInt(),
            kind = PinnableKind.FEATURE,
            targetId = "feat_miniprograms",
        ),
        PinnableTile(
            id = "tile_drawing",
            title = "绘画",
            subtitle = "长按拖入底栏 · 即时创作",
            badge = "可拖入",
            icon = AppIcon.DRAWING,
            accentColor = 0xFFBE185D.toInt(),
            kind = PinnableKind.FEATURE,
            targetId = "feat_drawing",
        ),
        PinnableTile(
            id = "tile_voice",
            title = "实时语音",
            subtitle = "低延迟双工对话",
            badge = "功能",
            icon = AppIcon.VOICE,
            accentColor = 0xFF2B6CB0.toInt(),
            kind = PinnableKind.FEATURE,
            targetId = "feat_voice",
        ),
        PinnableTile(
            id = "tile_sandbox",
            title = "代码沙盒",
            subtitle = "片段运行与预览",
            badge = "功能",
            icon = AppIcon.CODE,
            accentColor = 0xFF4338CA.toInt(),
            kind = PinnableKind.FEATURE,
            targetId = "feat_sandbox",
        ),
        PinnableTile(
            id = "tile_research",
            title = "深度研究",
            subtitle = "多源检索报告",
            badge = "功能",
            icon = AppIcon.GLOBE,
            accentColor = 0xFFB45309.toInt(),
            kind = PinnableKind.FEATURE,
            targetId = "feat_research",
        ),
        PinnableTile(
            id = "tile_proj_nexus",
            title = "new-app-ai",
            subtitle = "项目快捷入口 · main",
            badge = "项目",
            icon = AppIcon.FOLDER,
            accentColor = 0xFF1F6F58.toInt(),
            kind = PinnableKind.PROJECT,
            targetId = "proj_nexus",
        ),
        PinnableTile(
            id = "tile_proj_t3",
            title = "milo-mobile-demo",
            subtitle = "项目快捷入口 · feat/dock",
            badge = "项目",
            icon = AppIcon.FOLDER,
            accentColor = 0xFF4338CA.toInt(),
            kind = PinnableKind.PROJECT,
            targetId = "proj_t3",
        ),
        PinnableTile(
            id = "tile_proj_bot",
            title = "bot-runtime",
            subtitle = "项目快捷入口 · release",
            badge = "项目",
            icon = AppIcon.FOLDER,
            accentColor = 0xFF2B6CB0.toInt(),
            kind = PinnableKind.PROJECT,
            targetId = "proj_bot",
        ),
    )

    /**
     * 小程序：有独立轻界面、用完即走、结果可回传对话的小工具（Bot 消息页下拉 / 面板小程序卡片）。
     */
    val miniPrograms: List<MiniProgramItem> = listOf(
        MiniProgramItem("mp_prompt", "提示词工坊", "创作", "常用指令模板", AppIcon.SPARKLE, 0xFF4338CA.toInt()),
        MiniProgramItem("mp_token", "Token估算", "效率", "实时字符与成本估算", AppIcon.ZAP, 0xFF1F6F58.toInt()),
        MiniProgramItem("mp_translate", "翻译润色", "语言", "多语互译与语气改写", AppIcon.EDIT, 0xFF2B6CB0.toInt()),
        MiniProgramItem("mp_json", "JSON 整理", "工具", "结构化预览与校验", AppIcon.PANEL, 0xFF0F766E.toInt()),
        MiniProgramItem("mp_regex", "正则助手", "研发", "自然语言生成正则", AppIcon.SEARCH, 0xFF334155.toInt()),
        MiniProgramItem("mp_api", "接口速测", "研发", "单次请求与响应预览", AppIcon.PLUGIN, 0xFFBE185D.toInt()),
        MiniProgramItem("mp_sketch", "灵感白板", "灵感", "草图与速记卡片", AppIcon.DRAWING, 0xFF6D28D9.toInt()),
        MiniProgramItem("mp_todo", "待办卡片", "协作", "生成可勾选的待办清单", AppIcon.CHECK, 0xFFB45309.toInt()),
    )

    /**
     * 插件：无独立界面，只决定 AI 能读取什么、能做什么的连接器与能力开关（面板下拉）。
     */
    val plugins: MutableList<PluginExtension> = mutableListOf(
        PluginExtension("pl_mcp_gh", "GitHub 连接器", "读取仓库 Issues、PR 与文件目录", "代码", true, 0xFF1F6F58.toInt()),
        PluginExtension("pl_figma", "Figma 解析", "同步设计稿样式与间距规范", "设计", true, 0xFFBE185D.toInt()),
        PluginExtension("pl_notion", "Notion 同步", "双向关联团队文档与会议纪要", "文档", false, 0xFF4338CA.toInt()),
        PluginExtension("pl_rag", "本地知识库", "快速检索个人笔记与项目文档", "记忆", true, 0xFF0F766E.toInt()),
        PluginExtension("pl_browser", "网页浏览", "实时抓取并归纳公开网页内容", "检索", false, 0xFF2B6CB0.toInt()),
        PluginExtension("pl_code_exec", "代码执行", "允许 AI 在沙盒中运行代码片段", "能力", true, 0xFF334155.toInt()),
        PluginExtension("pl_memory", "长期记忆", "跨会话记住偏好与项目约定", "记忆", false, 0xFF6D28D9.toInt()),
        PluginExtension("pl_mcp", "MCP 服务器", "接入自定义 MCP 工具与数据源", "连接", false, 0xFF0F766E.toInt()),
        PluginExtension("pl_bot_schedule", "允许定时触发", "允许 Bot 按定时任务自动运行并推送", "自动化", true, 0xFFB45309.toInt()),
    )

    val scheduledTasks: MutableList<ScheduledTaskItem> = mutableListOf(
        ScheduledTaskItem(
            id = "task_briefing",
            sessionId = "sess_free_1",
            title = "早间科技与 AI 简报",
            prompt = "汇总过去 24 小时最值得关注的模型发布、移动端交互研究与开源工程更新。",
            cadence = TaskRepeatCadence.DAILY,
            timeLabel = "08:30",
            modelName = "GPT-5.4 Pro",
            isEnabled = true,
            nextRunLabel = "明天 08:30",
            lastRunLabel = "今天 08:30 · 已推送",
        ),
        ScheduledTaskItem(
            id = "task_repo_audit",
            sessionId = "sess_1",
            title = "工作区代码待办巡检",
            prompt = "检查 new-app-ai 仓库近两日提交记录与待清理 TODO，生成优先级清单。",
            cadence = TaskRepeatCadence.WEEKDAYS,
            timeLabel = "09:30",
            modelName = "Claude 4.6 Opus",
            isEnabled = true,
            nextRunLabel = "下个工作日 09:30",
            lastRunLabel = "今天 09:30 · 已完成",
        ),
        ScheduledTaskItem(
            id = "task_weekly_review",
            sessionId = "sess_3",
            title = "每周复盘与下周计划",
            prompt = "梳理本周核心决策、性能指标变化及下周重点交互打磨里程碑。",
            cadence = TaskRepeatCadence.WEEKLY,
            timeLabel = "18:00",
            modelName = "Gemini 3.1 Pro",
            isEnabled = false,
            nextRunLabel = "已暂停",
            lastRunLabel = "上周一 18:00 · 已完成",
        ),
    )

    private val listeners = linkedSetOf<() -> Unit>()
    private var streamingPersistPending = false
    private var streamingChatDirty = false
    private var streamingBotDirty = false
    private var streamingFrameScheduled = false

    @Volatile
    var isDispatchingStreamingTick: Boolean = false
        private set

    @Volatile
    var lastStreamingSessionId: String? = null
        private set

    @Volatile
    var lastStreamingMessageId: String? = null
        private set

    @Volatile
    var lastStreamingBotConvId: String? = null
        private set

    @Volatile
    var lastStreamingBotBubbleId: String? = null
        private set

    private class StreamingTextBuffer(
        val sb: StringBuilder,
        var lastSnapshot: String,
    )

    private val activeStreamTextBuffers = HashMap<String, StreamingTextBuffer>(8)

    internal fun appendStreamingText(key: String, currentText: String, delta: String): String {
        if (delta.isEmpty()) return currentText
        val existing = activeStreamTextBuffers[key]
        if (existing != null && existing.lastSnapshot === currentText) {
            existing.sb.append(delta)
            val snap = existing.sb.toString()
            existing.lastSnapshot = snap
            return snap
        }
        if (activeStreamTextBuffers.size >= 32) {
            activeStreamTextBuffers.clear()
        }
        val sb = StringBuilder(maxOf(256, currentText.length + delta.length * 2))
        sb.append(currentText)
        sb.append(delta)
        val snap = sb.toString()
        activeStreamTextBuffers[key] = StreamingTextBuffer(sb, snap)
        return snap
    }

    internal fun clearStreamingTextBuffer(keyPrefix: String) {
        if (activeStreamTextBuffers.isEmpty()) return
        val iter = activeStreamTextBuffers.keys.iterator()
        while (iter.hasNext()) {
            if (iter.next().startsWith(keyPrefix)) iter.remove()
        }
    }

    private fun directFailureText(partial: String, error: String): String {
        val note = "直连调用失败：$error"
        return if (partial.isEmpty()) note else "$partial\n\n> $note"
    }

    // Main-thread ownership. A delayed UI callback may outlive the network request.
    private val chatStreams = mutableMapOf<String, DirectStreamRun>()
    private val botStreams = mutableMapOf<String, DirectStreamRun>()
    private val botStreamMessages = mutableMapOf<String, MutableList<BotChatBubble>>()

    internal fun beginDirectStream(id: String, messages: MutableList<BotChatBubble>? = null): DirectStreamRun {
        val run = DirectStreamRun()
        if (messages == null) {
            chatStreams.put(id, run)?.cancel()
        } else {
            botStreams.put(id, run)?.cancel()
            botStreamMessages[id] = messages
        }
        return run
    }

    /**
     * Coalesces high-frequency Direct API SSE tokens (thinking + text) onto a single 28ms batching
     * timer instead of posting an uncoalesced main-thread runnable per token.
     */
    private class DirectStreamBatcher(
        private val flushDelayMs: Long = 28L,
        private val onFlush: (thinkingDelta: String, textDelta: String) -> Unit,
    ) {
        private val lock = Any()
        private val thinkingBuf = StringBuilder(128)
        private val textBuf = StringBuilder(256)
        private var flushScheduled = false

        private val flushRunnable = Runnable { flushNow() }

        fun appendThinking(delta: String) {
            if (delta.isEmpty()) return
            synchronized(lock) {
                thinkingBuf.append(delta)
                scheduleLocked()
            }
        }

        fun appendText(delta: String) {
            if (delta.isEmpty()) return
            synchronized(lock) {
                textBuf.append(delta)
                scheduleLocked()
            }
        }

        private fun scheduleLocked() {
            if (flushScheduled) return
            flushScheduled = true
            val h = mainHandler
            if (h != null) {
                h.postDelayed(flushRunnable, flushDelayMs)
            } else {
                flushScheduled = false
                val think = thinkingBuf.toString()
                val txt = textBuf.toString()
                thinkingBuf.setLength(0)
                textBuf.setLength(0)
                if (think.isNotEmpty() || txt.isNotEmpty()) {
                    onFlush(think, txt)
                }
            }
        }

        fun flushNow() {
            val think: String
            val txt: String
            synchronized(lock) {
                flushScheduled = false
                mainHandler?.removeCallbacks(flushRunnable)
                think = if (thinkingBuf.isNotEmpty()) thinkingBuf.toString().also { thinkingBuf.setLength(0) } else ""
                txt = if (textBuf.isNotEmpty()) textBuf.toString().also { textBuf.setLength(0) } else ""
            }
            if (think.isNotEmpty() || txt.isNotEmpty()) {
                val handler = mainHandler
                if (handler == null || android.os.Looper.myLooper() == handler.looper) {
                    onFlush(think, txt)
                } else {
                    handler.post { onFlush(think, txt) }
                }
            }
        }
    }

    private val streamingPersistRunnable = Runnable {
        streamingPersistPending = false
        val saveBot = streamingBotDirty
        val saveChat = streamingChatDirty
        streamingBotDirty = false
        streamingChatDirty = false
        if (saveBot) BotPersistence.scheduleSave()
        if (saveChat) ChatPersistence.scheduleSave()
    }

    /**
     * Immediately drains any pending 900ms streaming persistence flags into [ChatPersistence] /
     * [BotPersistence] before backgrounding (`setAppForeground(false)` / `Activity.onStop`).
     */
    fun flushPendingStreamingPersistence() {
        mainHandler?.removeCallbacks(streamingPersistRunnable)
        streamingPersistPending = false
        val saveBot = streamingBotDirty
        val saveChat = streamingChatDirty
        streamingBotDirty = false
        streamingChatDirty = false
        if (saveBot) BotPersistence.scheduleSave()
        if (saveChat) ChatPersistence.scheduleSave()
    }

    internal fun markStreamingPersistenceDirtyForTests(chatDirty: Boolean, botDirty: Boolean) {
        if (chatDirty) streamingChatDirty = true
        if (botDirty) streamingBotDirty = true
        if (streamingChatDirty || streamingBotDirty) {
            streamingPersistPending = true
        }
    }

    internal fun isStreamingPersistenceDirtyForTests(): Pair<Boolean, Boolean> =
        streamingChatDirty to streamingBotDirty
    private val streamingFrameCallback: Choreographer.FrameCallback by lazy {
        Choreographer.FrameCallback {
            streamingFrameScheduled = false
            dispatchStreamingTickNow()
        }
    }

    fun subscribe(listener: () -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    private fun notifyChanged(persistChat: Boolean = true, persistBot: Boolean = true) {
        if (persistChat || persistBot) {
            mainHandler?.removeCallbacks(streamingPersistRunnable)
            streamingPersistPending = false
            if (persistChat) streamingChatDirty = false
            if (persistBot) streamingBotDirty = false
        }
        if (streamingFrameScheduled) {
            streamingFrameScheduled = false
            runCatching { Choreographer.getInstance().removeFrameCallback(streamingFrameCallback) }
        }
        isDispatchingStreamingTick = false
        lastStreamingSessionId = null
        lastStreamingMessageId = null
        lastStreamingBotConvId = null
        lastStreamingBotBubbleId = null
        syncBotBadge()
        if (persistBot) BotPersistence.scheduleSave()
        if (persistChat) ChatPersistence.scheduleSave()
        listeners.toList().forEach { it() }
    }

    private fun dispatchStreamingTickNow() {
        syncBotBadge()
        isDispatchingStreamingTick = true
        try {
            listeners.toList().forEach { it() }
        } finally {
            isDispatchingStreamingTick = false
            lastStreamingSessionId = null
            lastStreamingMessageId = null
            lastStreamingBotConvId = null
            lastStreamingBotBubbleId = null
        }
    }

    private fun notifyStreamingChanged(chatDirty: Boolean = true, botDirty: Boolean = true) {
        val h = mainHandler
        if (h != null) {
            if (chatDirty) streamingChatDirty = true
            if (botDirty) streamingBotDirty = true
            if ((streamingChatDirty || streamingBotDirty) && !streamingPersistPending) {
                streamingPersistPending = true
                h.postDelayed(streamingPersistRunnable, 900L)
            }
            if (!streamingFrameScheduled) {
                streamingFrameScheduled = true
                val posted = runCatching {
                    Choreographer.getInstance().postFrameCallback(streamingFrameCallback)
                }.isSuccess
                if (!posted) {
                    streamingFrameScheduled = false
                    dispatchStreamingTickNow()
                }
            }
        } else {
            syncBotBadge()
            if (botDirty) BotPersistence.scheduleSave()
            if (chatDirty) ChatPersistence.scheduleSave()
            isDispatchingStreamingTick = true
            try {
                listeners.toList().forEach { it() }
            } finally {
                isDispatchingStreamingTick = false
                lastStreamingSessionId = null
                lastStreamingMessageId = null
                lastStreamingBotConvId = null
                lastStreamingBotBubbleId = null
            }
        }
    }

    private fun syncBotBadge() {
        val curHostId = currentHostId()
        val unreadTotal = botConversations
            .filter { conv ->
                if (conv.isMuted) return@filter false
                matchesCurrentHostFilter(conv.hostId, curHostId) ||
                    (conv.kind == BotConvKind.GROUP && conv.memberBotIds.any { mId ->
                        matchesCurrentHostFilter(botById(mId)?.hostId.orEmpty(), curHostId)
                    })
            }
            .sumOf { it.unreadCount.coerceAtLeast(0) }
        val idx = dockItems.indexOfFirst { it.id == CORE_BOT_ID }
        if (idx >= 0 && dockItems[idx].badgeCount != unreadTotal) {
            dockItems[idx] = dockItems[idx].copy(badgeCount = unreadTotal)
        }
    }

    fun toggleDarkMode() {
        appContext?.let { ctx ->
            runCatching {
                systemDarkActive = isNightModeConfig(ctx.resources.configuration.uiMode)
                hasSyncedSystemDark = true
            }
        }
        val targetDark = !isDarkMode
        if (hasSyncedSystemDark && targetDark == systemDarkActive) {
            setThemeMode(ThemeMode.SYSTEM)
        } else {
            setThemeMode(if (targetDark) ThemeMode.DARK else ThemeMode.LIGHT)
        }
    }

    fun syncSystemDarkMode(isSystemDark: Boolean) {
        val osTransitioned = hasSyncedSystemDark && systemDarkActive != isSystemDark
        val baselineDiverged = themeMode != ThemeMode.SYSTEM &&
            themeOverrideSystemIsDark != null &&
            themeOverrideSystemIsDark != isSystemDark
        val shouldReclaimToSystem = themeMode != ThemeMode.SYSTEM && (osTransitioned || baselineDiverged)

        val systemChanged = systemDarkActive != isSystemDark
        hasSyncedSystemDark = true
        if (systemChanged) {
            systemDarkActive = isSystemDark
        }

        if (shouldReclaimToSystem) {
            themeMode = ThemeMode.SYSTEM
            themeOverrideSystemIsDark = null
            notifyChanged()
        } else if (systemChanged && themeMode == ThemeMode.SYSTEM) {
            notifyChanged()
        }
    }

    private fun reconcileRestoredThemeWithSystem(): Boolean {
        if (themeMode == ThemeMode.SYSTEM) {
            themeOverrideSystemIsDark = null
            return false
        }
        if (!hasSyncedSystemDark) {
            return false
        }
        val baseline = themeOverrideSystemIsDark
        return if (baseline != null) {
            if (baseline != systemDarkActive) {
                themeMode = ThemeMode.SYSTEM
                themeOverrideSystemIsDark = null
                true
            } else {
                false
            }
        } else {
            // Legacy pre-v13 persisted manual theme without baseline: preserve once,
            // anchor to current OS dark state so the next OS switch immediately reclaims to SYSTEM.
            themeOverrideSystemIsDark = systemDarkActive
            false
        }
    }

    internal fun resetSystemDarkSyncForTests(systemDark: Boolean = false, hasSynced: Boolean = false) {
        systemDarkActive = systemDark
        hasSyncedSystemDark = hasSynced
        themeOverrideSystemIsDark = null
    }

    fun syncSystemLanguage(locale: java.util.Locale?) {
        val detected = MiloL10n.detectSystemLanguage(locale)
        if (systemLanguage != detected) {
            systemLanguage = detected
            MiloL10n.setCurrent(effectiveLanguage)
            if (appLanguage == AppLanguage.SYSTEM) {
                notifyChanged()
            }
        } else {
            MiloL10n.setCurrent(effectiveLanguage)
        }
    }

    fun setAppLanguage(language: AppLanguage) {
        if (appLanguage == language) {
            MiloL10n.setCurrent(effectiveLanguage)
            return
        }
        appLanguage = language
        MiloL10n.setCurrent(effectiveLanguage)
        syncSettingsToDaemon()
        notifyChanged()
    }

    private fun syncSettingsToDaemon() {
        if (!MiloRemoteClient.isConnected) return
        MiloRemoteClient.fireRPC(
            "settings.update",
            JSONObject().apply {
                put("defaultWorkspaceIsolation", defaultWorkspaceIsolation.name)
                put("defaultProjectsRootPath", defaultProjectsRootPath)
                put("worktreeLocationMode", worktreeLocationMode.name)
                put("defaultBranchPrefix", defaultBranchPrefix)
                put("autoInitGitOnCreate", autoInitGitOnCreate)
                put("autoPullBeforeWorktree", autoPullBeforeWorktree)
                put("midTurnSendMode", midTurnSendMode.name)
                if (hasUserExplicitDefaultModel) {
                    put("defaultProviderName", defaultProviderName)
                    put("defaultModelName", defaultModelName)
                    put("defaultReasoningEffort", defaultReasoningEffort.name)
                    put("defaultFastMode", defaultFastMode)
                }
                if (hasUserExplicitDefaultPermission) {
                    put("defaultModelPermission", defaultModelPermission.name)
                }
                put("appLanguage", effectiveLanguage.wireCode)
            },
        )
    }

    fun setMidTurnSendMode(mode: MidTurnSendMode) {
        if (midTurnSendMode == mode) return
        midTurnSendMode = mode
        syncSettingsToDaemon()
        notifyChanged()
    }

    fun setThemeMode(mode: ThemeMode) {
        appContext?.let { ctx ->
            runCatching {
                systemDarkActive = isNightModeConfig(ctx.resources.configuration.uiMode)
                hasSyncedSystemDark = true
            }
        }
        val nextBaseline = if (mode == ThemeMode.SYSTEM) {
            null
        } else if (hasSyncedSystemDark) {
            systemDarkActive
        } else {
            null
        }
        if (themeMode == mode && themeOverrideSystemIsDark == nextBaseline) return
        themeMode = mode
        themeOverrideSystemIsDark = nextBaseline
        notifyChanged()
    }

    fun setChatFontScale(scale: ChatFontScale) {
        if (chatFontScale == scale) return
        chatFontScale = scale
        notifyChanged()
    }

    fun setUserBubblePreset(preset: UserBubblePreset) {
        if (userBubblePreset == preset) return
        userBubblePreset = preset
        notifyChanged()
    }

    fun setCustomUserBubbleColor(colorArgb: Int) {
        val opaque = colorArgb or 0xFF000000.toInt()
        if (userBubblePreset == UserBubblePreset.CUSTOM && customUserBubbleColor == opaque) return
        customUserBubbleColor = opaque
        userBubblePreset = UserBubblePreset.CUSTOM
        notifyChanged()
    }

    fun setCodeWordWrap(enabled: Boolean) {
        if (codeWordWrap == enabled) return
        codeWordWrap = enabled
        notifyChanged()
    }

    fun setDefaultWorkspaceIsolation(mode: WorkspaceIsolationMode) {
        if (defaultWorkspaceIsolation == mode) return
        defaultWorkspaceIsolation = mode
        syncSettingsToDaemon()
        notifyChanged()
    }

    fun buildDefaultProjectPath(projectName: String): String {
        val cleanRoot = defaultProjectsRootPath.trim().ifEmpty { "~/Workspace" }.let {
            if (it.length > 1) it.trimEnd('/') else it
        }
        val cleanName = projectName.trim().ifEmpty { "project" }
        return if (cleanRoot == "/") "/$cleanName" else "$cleanRoot/$cleanName"
    }

    fun setDefaultProjectsRootPath(path: String) {
        val normalized = path.trim().ifEmpty { "~/Workspace" }.let {
            if (it.length > 1) it.trimEnd('/') else it
        }
        if (defaultProjectsRootPath == normalized) return
        defaultProjectsRootPath = normalized
        syncSettingsToDaemon()
        notifyChanged()
    }

    fun setWorktreeLocationMode(mode: WorktreeLocationMode) {
        if (worktreeLocationMode == mode) return
        worktreeLocationMode = mode
        syncSettingsToDaemon()
        notifyChanged()
    }

    fun setDefaultBranchPrefix(prefix: String) {
        val normalized = prefix.trim().ifEmpty { "feat/" }
        if (defaultBranchPrefix == normalized) return
        defaultBranchPrefix = normalized
        syncSettingsToDaemon()
        notifyChanged()
    }

    fun setAutoInitGitOnCreate(enabled: Boolean) {
        if (autoInitGitOnCreate == enabled) return
        autoInitGitOnCreate = enabled
        syncSettingsToDaemon()
        notifyChanged()
    }

    fun setAutoPullBeforeWorktree(enabled: Boolean) {
        if (autoPullBeforeWorktree == enabled) return
        autoPullBeforeWorktree = enabled
        syncSettingsToDaemon()
        notifyChanged()
    }

    fun editingSettingsProject(): ProjectItem? =
        editingSettingsProjectId?.let { id -> projects.firstOrNull { it.id == id } }

    fun activeSettingsTitle(): String =
        if (settingsRoute == SettingsRoute.PROJECT_DETAIL) {
            editingSettingsProject()?.name ?: settingsRoute.title
        } else {
            settingsRoute.title
        }

    fun openSettingsProjectDetail(projectId: String) {
        if (projects.none { it.id == projectId }) return
        editingSettingsProjectId = projectId
        openSettingsRoute(SettingsRoute.PROJECT_DETAIL)
    }

    private fun isUntouchedBlankSession(s: ChatSession): Boolean =
        !s.isArchived &&
            s.parentSessionId == null &&
            s.messages.isEmpty() &&
            s.draftText.isEmpty() &&
            s.stagedAttachments.isEmpty() &&
            scheduledTasks.none { it.sessionId == s.id }

    private fun syncUntouchedBlankSessionsToDefaults(pushRpc: Boolean) {
        val finalEffort = coerceEffortForModel(defaultProviderName, defaultModelName, defaultReasoningEffort)
        val finalFast = defaultFastMode && (modelOptionFor(defaultProviderName, defaultModelName)?.supportsFastMode == true)
        for (idx in sessions.indices) {
            val s = sessions[idx]
            if (!isUntouchedBlankSession(s)) continue
            if (s.providerName != defaultProviderName ||
                s.modelName != defaultModelName ||
                s.reasoningEffort != finalEffort ||
                s.permission != defaultModelPermission ||
                s.fastMode != finalFast
            ) {
                val updated = s.copy(
                    providerName = defaultProviderName,
                    modelName = defaultModelName,
                    reasoningEffort = finalEffort,
                    permission = defaultModelPermission,
                    fastMode = finalFast,
                )
                sessions[idx] = updated
                if (pushRpc && MiloRemoteClient.isConnected) {
                    MiloRemoteClient.fireRPC("session.upsert", MiloWireCodec.encodeSession(updated))
                }
            }
        }
    }

    fun setDefaultPermission(permission: ModelPermission) {
        val changed = defaultModelPermission != permission || !hasUserExplicitDefaultPermission
        defaultModelPermission = permission
        hasUserExplicitDefaultPermission = true
        syncUntouchedBlankSessionsToDefaults(pushRpc = true)
        if (changed) {
            syncSettingsToDaemon()
        }
        notifyChanged()
    }

    fun setDefaultModelSelection(
        providerName: String,
        modelName: String,
        effort: ReasoningEffort? = null,
        fastMode: Boolean? = null,
    ) {
        val cleanProv = providerName.trim()
        val cleanModel = modelName.trim()
        if (cleanProv.isEmpty() || cleanModel.isEmpty()) return
        val opt = modelOptionFor(cleanProv, cleanModel) ?: ModelOption(
            provider = cleanProv,
            name = cleanModel,
            tag = "",
            contextWindowTokens = 128_000,
            supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            defaultEffort = effort ?: ReasoningEffort.HIGH,
        )
        val nextEffort = coerceEffortForModel(
            providerName = opt.provider,
            modelName = opt.name,
            requested = effort ?: if (opt.provider == defaultProviderName && opt.name == defaultModelName) {
                defaultReasoningEffort
            } else {
                opt.defaultEffort
            },
        )
        val nextFast = (fastMode ?: defaultFastMode) && opt.supportsFastMode
        defaultProviderName = opt.provider
        defaultModelName = opt.name
        defaultReasoningEffort = nextEffort
        defaultFastMode = nextFast
        hasUserExplicitDefaultModel = true
        syncUntouchedBlankSessionsToDefaults(pushRpc = true)
        syncSettingsToDaemon()
        notifyChanged()
    }

    fun setHapticsEnabled(enabled: Boolean) {
        if (hapticsEnabled == enabled) return
        hapticsEnabled = enabled
        HapticsEngine.isEnabled = enabled
        notifyChanged()
    }

    fun setHapticConnectStyle(style: HapticConnectStyle) {
        if (hapticConnectStyle == style) return
        hapticConnectStyle = style
        HapticsEngine.connectStyle = style
        notifyChanged()
    }

    private val turnPhaseListeners = CopyOnWriteArrayList<(WireTurnPhaseEvent) -> Unit>()
    private val recentConnectedTurnIds = LinkedHashSet<String>()

    fun subscribeTurnPhase(listener: (WireTurnPhaseEvent) -> Unit): () -> Unit {
        turnPhaseListeners.add(listener)
        return { turnPhaseListeners.remove(listener) }
    }

    fun hasRecentModelConnected(turnId: String): Boolean {
        if (turnId.isBlank()) return false
        synchronized(recentConnectedTurnIds) {
            return recentConnectedTurnIds.contains(turnId)
        }
    }

    fun dispatchTurnPhaseEvent(event: WireTurnPhaseEvent) {
        if (event.phase == "connected") {
            val tid = event.messageId.ifBlank { event.bubbleId }
            if (tid.isNotBlank()) {
                synchronized(recentConnectedTurnIds) {
                    recentConnectedTurnIds.add(tid)
                    while (recentConnectedTurnIds.size > 64) {
                        val first = recentConnectedTurnIds.iterator().next()
                        recentConnectedTurnIds.remove(first)
                    }
                }
            }
        }
        turnPhaseListeners.forEach { listener ->
            runCatching { listener(event) }
        }
    }

    fun setNotifyOnApprovalRequired(enabled: Boolean) {
        if (notifyOnApprovalRequired == enabled) return
        notifyOnApprovalRequired = enabled
        notifyChanged()
    }

    fun setNotifyOnTaskComplete(enabled: Boolean) {
        if (notifyOnTaskComplete == enabled) return
        notifyOnTaskComplete = enabled
        notifyChanged()
    }

    fun setKeepBackgroundStreamAlive(enabled: Boolean) {
        if (keepBackgroundStreamAlive == enabled) return
        keepBackgroundStreamAlive = enabled
        val hostLabel = connectedDevices.firstOrNull { it.isCurrent }?.name.orEmpty()
        appContext?.let { MiloStreamService.setRunning(it, enabled && isRemoteConnected, hostLabel) }
        notifyChanged()
    }

    private val cacheIoExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "milo-cache-io").apply { isDaemon = true }
    }

    fun refreshLocalCacheBytes() {
        val ctx = appContext ?: return
        cacheIoExecutor.execute {
            val diskBytes = AttachmentMediaPreview.computeCachedMediaBytes(ctx)
            postToMain {
                if (localCacheBytes != diskBytes) {
                    localCacheBytes = diskBytes
                    notifyChanged()
                }
            }
        }
    }

    fun clearMobileLocalCache(): Boolean {
        val ctx = appContext
        val hadCached = localCacheBytes > 0L
        if (ctx != null) {
            // Clear in-memory cache immediately and delete disk caches sequentially off the main thread.
            localCacheBytes = 0L
            notifyChanged()
            cacheIoExecutor.execute {
                AttachmentMediaPreview.clearDiskAndMemoryCache(ctx)
                val remaining = AttachmentMediaPreview.computeCachedMediaBytes(ctx)
                postToMain {
                    if (localCacheBytes != remaining) {
                        localCacheBytes = remaining
                        notifyChanged()
                    }
                }
            }
            return true
        }
        if (!hadCached) return false
        localCacheBytes = 0L
        notifyChanged()
        return true
    }

    internal var remoteRpcObserverForTest: ((String, JSONObject) -> Unit)? = null

    private fun shouldSyncToRemote(): Boolean =
        MiloRemoteClient.isConnected || !MiloRemoteClient.currentServerId.isNullOrBlank()

    private fun dispatchRemoteRpc(method: String, params: JSONObject) {
        remoteRpcObserverForTest?.invoke(method, params)
        if (shouldSyncToRemote()) {
            MiloRemoteClient.fireRPC(method, params)
        }
    }

    private fun syncSessionToDaemon(session: ChatSession) {
        val observer = remoteRpcObserverForTest
        if (observer != null) {
            val encoded = MiloWireCodec.encodeSession(session)
            observer.invoke("session.upsert", encoded)
            if (shouldSyncToRemote()) {
                MiloRemoteClient.fireRPC("session.upsert", encoded)
            }
            return
        }
        if (shouldSyncToRemote()) {
            val snapshot = deepCopySession(session)
            MiloRemoteClient.fireRPC("session.upsert") {
                MiloWireCodec.encodeSession(snapshot)
            }
        }
    }

    private fun syncProjectToDaemon(project: ProjectItem) {
        if (shouldSyncToRemote() || remoteRpcObserverForTest != null) {
            dispatchRemoteRpc("project.update", MiloWireCodec.encodeProject(project))
        }
    }

    private fun sendSessionMarkReadRpcIfNeeded(sessionId: String) {
        if (!shouldSyncToRemote() && remoteRpcObserverForTest == null) return
        dispatchRemoteRpc(
            "session.markRead",
            JSONObject().apply { put("sessionId", sessionId) },
        )
    }

    private fun markSessionReadInPlace(sessionId: String) {
        val idx = sessions.indexOfFirst { it.id == sessionId && !it.isArchived }
        if (idx < 0) return
        val s = sessions[idx]
        val clearReview = s.parentSessionId != null && s.subagentStatus == SubAgentStatus.NEEDS_REVIEW
        var changed = false
        if (s.hasUnreadCompletion || clearReview) {
            sessions[idx] = s.copy(
                hasUnreadCompletion = false,
                subagentStatus = if (clearReview) SubAgentStatus.COMPLETED else s.subagentStatus,
            )
            changed = true
        }
        if (s.parentSessionId == null) {
            for (ci in sessions.indices) {
                val child = sessions[ci]
                if (child.parentSessionId == sessionId &&
                    !child.isArchived &&
                    child.subagentStatus == SubAgentStatus.FAILED &&
                    child.hasUnreadCompletion
                ) {
                    sessions[ci] = child.copy(hasUnreadCompletion = false)
                    changed = true
                }
            }
        }
        if (changed) {
            sendSessionMarkReadRpcIfNeeded(sessionId)
        }
    }

    fun selectDockItem(dockId: String) {
        val item = dockItems.firstOrNull { it.id == dockId } ?: return
        markActiveForegroundTargetsReadIfNeeded(notify = false)
        val prevDockId = activeDockId
        val hadChatOverlay = chatSubPage != ChatSubPage.CHAT ||
            currentViewingProjectId != null ||
            isBotPushedActive ||
            previewFeatureTile != null ||
            activeMiniProgram != null
        activeMiniProgram = null
        clearPanelFeaturePreview(wasBack = false)
        if (item.kind == DockItemKind.PINNED_FEATURE && item.targetId == "feat_chief") {
            val conv = resolveChiefConversation()
            if (conv != null) {
                markBotConversationReadInPlace(conv)
                appContext?.let { ctx ->
                    MiloStreamService.cancelAlertForTarget(
                        ctx,
                        targetType = "bot",
                        targetId = conv.id,
                        sideChatId = conv.activeSideChatId.orEmpty(),
                    )
                }
            }
            activeDockId = if (conv != null) dockId else CORE_BOT_ID
            clearBotOverlayState()
            notifyChanged()
            return
        }
        activeDockId = dockId
        if (dockId == CORE_CHAT_ID && (prevDockId != CORE_CHAT_ID || hadChatOverlay)) {
            emptyGreetingRefreshSeq += 1
        }
        if (dockId == CORE_CHAT_ID || dockId == "dock_feat_projects" || item.kind == DockItemKind.PINNED_PROJECT) {
            chatSubPage = ChatSubPage.CHAT
            settingsRoute = SettingsRoute.ROOT
            currentViewingProjectId = null
            returnToProjectsHubOnBack = false
            lastExitWasBack = false
            val cur = activeSession()
            if (cur.projectId != null || cur.parentSessionId != null) {
                val root = rootStandaloneSession()
                activeSessionId = root.id
                if (dockId == CORE_CHAT_ID) {
                    markSessionReadInPlace(root.id)
                }
            } else if (dockId == CORE_CHAT_ID) {
                markSessionReadInPlace(cur.id)
            }
        }
        clearBotOverlayState()
        notifyChanged()
    }

    fun openPanelFeaturePreview(tile: PinnableTile) {
        if (tile.targetId == "feat_chief") {
            openChiefConversation(preserveActiveDock = true)
            return
        }
        activeMiniProgram = null
        activeDockId = CORE_PANEL_ID
        previewFeatureTile = tile
        lastPanelPreviewExitWasBack = false
        if (tile.targetId == "feat_projects") {
            chatSubPage = ChatSubPage.CHAT
            settingsRoute = SettingsRoute.ROOT
            currentViewingProjectId = null
            returnToProjectsHubOnBack = false
            val cur = activeSession()
            if (cur.projectId != null || cur.parentSessionId != null) {
                activeSessionId = rootStandaloneSession().id
            }
        }
        clearBotOverlayState()
        notifyChanged()
    }

    fun closePanelFeaturePreview(): Boolean {
        if (previewFeatureTile == null) return false
        clearPanelFeaturePreview(wasBack = true)
        notifyChanged()
        return true
    }

    fun selectBotSubTab(subTab: BotSubTab) {
        activeBotSubTab = subTab
        notifyChanged()
    }

    fun setMiniProgramScheme(scheme: MiniProgramScheme) {
        miniProgramScheme = scheme
        notifyChanged()
    }

    fun openMiniProgram(item: MiniProgramItem) {
        activeMiniProgram = item
        notifyChanged()
    }

    fun closeMiniProgram() {
        activeMiniProgram = null
        markActiveForegroundTargetsReadIfNeeded(notify = false)
        notifyChanged()
    }

    fun togglePlugin(pluginId: String) {
        plugins.firstOrNull { it.id == pluginId }?.let {
            it.isEnabled = !it.isEnabled
            if (MiloRemoteClient.isConnected) {
                MiloRemoteClient.fireRPC(
                    "plugins.toggle",
                    JSONObject().apply {
                        put("id", pluginId)
                        put("enabled", it.isEnabled)
                    },
                )
            }
            notifyChanged()
        }
    }

    fun activeSession(): ChatSession {
        val active = sessions.firstOrNull {
            it.id == activeSessionId && (!it.isArchived || it.id == explicitlyViewingArchivedSessionId)
        }
        if (active != null) return active
        explicitlyViewingArchivedSessionId = null
        val fallback = sessions.firstOrNull { !it.isArchived && it.parentSessionId == null }
            ?: sessions.firstOrNull { !it.isArchived }
        if (fallback != null) {
            activeSessionId = fallback.id
            return fallback
        }
        val created = ChatSession(
            id = nextUid("sess"),
            title = "新对话",
            projectId = null,
            groupLabel = "今天",
            modelName = defaultModelName,
            updatedAt = "刚刚",
            updatedAtMs = System.currentTimeMillis(),
            messages = mutableListOf(),
            providerName = defaultProviderName,
            reasoningEffort = defaultReasoningEffort,
            permission = defaultModelPermission,
            fastMode = defaultFastMode,
            planMode = defaultPlanMode,
            multiAgentMode = defaultMultiAgentMode,
        )
        sessions.add(0, created)
        activeSessionId = created.id
        return created
    }

    fun rootStandaloneSession(): ChatSession {
        val preferred = sessions.firstOrNull {
            it.id == lastStandaloneSessionId && it.projectId == null && it.parentSessionId == null && !it.isArchived
        }
        if (preferred != null) return preferred
        val fallback = sessions.firstOrNull { it.projectId == null && !it.isArchived && it.parentSessionId == null }
        if (fallback != null) {
            lastStandaloneSessionId = fallback.id
            return fallback
        }
        val created = createDedicatedTaskSessionRecord("新对话")
        lastStandaloneSessionId = created.id
        return created
    }

    fun openOrReuseBlankStandaloneSession(): ChatSession {
        emptyGreetingRefreshSeq += 1
        val currentRoot = rootStandaloneSession()
        if (currentRoot.messages.isEmpty() &&
            currentRoot.parentSessionId == null &&
            scheduledTasks.none { it.sessionId == currentRoot.id }
        ) {
            syncUntouchedBlankSessionsToDefaults(pushRpc = true)
            selectSession(currentRoot.id)
            return sessions.firstOrNull { it.id == currentRoot.id } ?: currentRoot
        }
        val existingBlank = sessions.firstOrNull { s ->
            s.projectId == null &&
                !s.isArchived &&
                s.parentSessionId == null &&
                s.messages.isEmpty() &&
                scheduledTasks.none { it.sessionId == s.id }
        }
        if (existingBlank != null) {
            syncUntouchedBlankSessionsToDefaults(pushRpc = true)
            selectSession(existingBlank.id)
            return sessions.firstOrNull { it.id == existingBlank.id } ?: existingBlank
        }
        return createSession(projectId = null, title = "新对话")
    }

    fun openOrReuseBlankProjectSession(projectId: String): ChatSession {
        emptyGreetingRefreshSeq += 1
        val existingBlank = sessions.firstOrNull { s ->
            !s.isArchived &&
                s.parentSessionId == null &&
                s.projectId == projectId &&
                s.messages.isEmpty() &&
                scheduledTasks.none { it.sessionId == s.id }
        }
        if (existingBlank != null) {
            syncUntouchedBlankSessionsToDefaults(pushRpc = true)
            selectSession(existingBlank.id)
            return sessions.firstOrNull { it.id == existingBlank.id } ?: existingBlank
        }
        return createSession(title = "新对话", projectId = projectId)
    }

    fun currentModelConfig(): Triple<String, String, ReasoningEffort> {
        val cfg = currentSessionModelConfig()
        return Triple(cfg.providerName, cfg.modelName, cfg.reasoningEffort)
    }

    fun currentSessionModelConfig(sessionIdOverride: String? = null): SessionModelConfig {
        if (sessionIdOverride == null && viewingProjectId != null) {
            return SessionModelConfig(
                providerName = defaultProviderName,
                modelName = defaultModelName,
                reasoningEffort = defaultReasoningEffort,
                permission = defaultModelPermission,
                fastMode = defaultFastMode,
                planMode = defaultPlanMode,
                multiAgentMode = defaultMultiAgentMode,
            )
        }
        val target = sessionIdOverride?.let { id -> sessions.firstOrNull { it.id == id } } ?: activeSession()
        return SessionModelConfig(
            providerName = target.providerName,
            modelName = target.modelName,
            reasoningEffort = target.reasoningEffort,
            permission = target.permission,
            fastMode = target.fastMode,
            planMode = target.planMode,
            multiAgentMode = target.multiAgentMode,
        )
    }

    fun openProjectsHub() {
        clearPanelFeaturePreview()
        chatSubPage = ChatSubPage.PROJECTS_HUB
        settingsRoute = SettingsRoute.ROOT
        currentViewingProjectId = null
        returnToProjectsHubOnBack = true
        lastExitWasBack = false
        activeDockId = CORE_CHAT_ID
        clearBotOverlayState()
        notifyChanged()
    }

    fun openScheduledTasks() {
        clearPanelFeaturePreview()
        chatSubPage = ChatSubPage.SCHEDULED_TASKS
        settingsRoute = SettingsRoute.ROOT
        currentViewingProjectId = null
        returnToProjectsHubOnBack = false
        lastExitWasBack = false
        activeDockId = CORE_CHAT_ID
        clearBotOverlayState()
        notifyChanged()
    }

    fun openSettings(route: SettingsRoute = SettingsRoute.ROOT) {
        clearPanelFeaturePreview()
        chatSubPage = ChatSubPage.SETTINGS
        settingsRoute = route
        currentViewingProjectId = null
        returnToProjectsHubOnBack = false
        lastExitWasBack = false
        activeDockId = CORE_CHAT_ID
        clearBotOverlayState()
        notifyChanged()
    }

    fun openSettingsRoute(route: SettingsRoute) {
        chatSubPage = ChatSubPage.SETTINGS
        settingsRoute = route
        lastExitWasBack = false
        notifyChanged()
    }

    fun openProjectOverview(
        projectId: String,
        fromProjectsHub: Boolean = (chatSubPage == ChatSubPage.PROJECTS_HUB || returnToProjectsHubOnBack),
        preserveCurrentDock: Boolean = false,
    ) {
        if (projects.none { it.id == projectId }) return
        val keepDock = preserveCurrentDock &&
            (activeDockId == "dock_feat_projects" || (activeDockId == CORE_PANEL_ID && previewFeatureTile?.targetId == "feat_projects"))
        currentViewingProjectId = projectId
        chatSubPage = ChatSubPage.PROJECT_OVERVIEW
        settingsRoute = SettingsRoute.ROOT
        returnToProjectsHubOnBack = if (keepDock) false else fromProjectsHub
        lastExitWasBack = false
        if (!keepDock) {
            clearPanelFeaturePreview()
            activeDockId = CORE_CHAT_ID
        }
        clearBotOverlayState()
        notifyChanged()
    }

    private fun clearBotOverlayState() {
        botNavStack.clear()
        pendingBotJumpConvId = null
        pendingBotJumpBubbleId = null
        lastBotExitWasBack = false
    }

    private fun pruneInvalidBotNavStack() {
        if (activeDockId == DOCK_CHIEF_ID && resolveChiefBotId() == null) {
            activeDockId = CORE_BOT_ID
        }
        val it = botNavStack.iterator()
        while (it.hasNext()) {
            val valid = when (val entry = it.next()) {
                is BotNavEntry.Chat -> botConversations.any { c -> c.id == entry.conversationId }
                is BotNavEntry.GroupProfile -> botConversations.any { c -> c.id == entry.conversationId && c.kind == BotConvKind.GROUP }
                is BotNavEntry.BotProfile -> bots.any { b -> b.id == entry.botId }
                is BotNavEntry.Form -> true
            }
            if (!valid) it.remove()
        }
        // Collapse any adjacent duplicate entries created after pruning middle items
        var i = botNavStack.size - 1
        while (i > 0) {
            if (botNavStack[i] == botNavStack[i - 1]) {
                botNavStack.removeAt(i)
            }
            i--
        }
    }

    fun canPopToProjectOverview(): Boolean {
        val parentProjectId = if (chatSubPage == ChatSubPage.CHAT) activeSession().projectId else null
        return parentProjectId != null && projects.any { it.id == parentProjectId }
    }

    fun canPopWithinChatTab(): Boolean = isPushedSubPageActive

    private var cachedSubagentsStamp: Int = Int.MIN_VALUE
    private var cachedSubagentsSessionCount: Int = -1
    private var cachedSubagentsByParent: Map<String, List<ChatSession>> = emptyMap()

    private fun subagentsIndexByParent(): Map<String, List<ChatSession>> {
        var stamp = sessions.size
        var hasSubagents = false
        for (i in sessions.indices) {
            val s = sessions[i]
            val pid = s.parentSessionId ?: continue
            if (s.isArchived) continue
            hasSubagents = true
            stamp = stamp * 31 + System.identityHashCode(s)
            stamp = stamp * 31 + pid.hashCode()
        }
        if (!hasSubagents) {
            if (cachedSubagentsByParent.isNotEmpty()) {
                cachedSubagentsByParent = emptyMap()
            }
            cachedSubagentsStamp = stamp
            cachedSubagentsSessionCount = sessions.size
            return emptyMap()
        }
        if (stamp == cachedSubagentsStamp && sessions.size == cachedSubagentsSessionCount) {
            return cachedSubagentsByParent
        }
        val built = HashMap<String, MutableList<ChatSession>>()
        for (i in sessions.indices) {
            val s = sessions[i]
            val pid = s.parentSessionId ?: continue
            if (!s.isArchived) {
                built.getOrPut(pid) { ArrayList(4) }.add(s)
            }
        }
        cachedSubagentsByParent = built
        cachedSubagentsStamp = stamp
        cachedSubagentsSessionCount = sessions.size
        return built
    }

    fun subagentsForParent(parentSessionId: String): List<ChatSession> =
        subagentsIndexByParent()[parentSessionId].orEmpty()

    fun parentSessionFor(session: ChatSession): ChatSession? =
        session.parentSessionId?.let { pid -> sessions.firstOrNull { it.id == pid && !it.isArchived } }

    fun countFinishedSubagents(rows: List<ChatSession>): Int =
        rows.count { it.subagentStatus.isFinished }

    fun buildSubagentPillSegments(rows: List<ChatSession>): List<ComposerTrackSegment> {
        if (rows.isEmpty()) return emptyList()
        val orderedStatuses = listOf(
            SubAgentStatus.RUNNING,
            SubAgentStatus.FAILED,
            SubAgentStatus.NEEDS_INPUT,
            SubAgentStatus.NEEDS_REVIEW,
        )
        val prioritized = orderedStatuses.mapNotNull { st ->
            val count = rows.count { it.subagentStatus == st }
            if (count > 0) ComposerTrackSegment(st, "$count 个${st.label}") else null
        }
        if (prioritized.isNotEmpty()) return prioritized
        return listOf(ComposerTrackSegment(SubAgentStatus.COMPLETED, "${rows.size} 个 subagent"))
    }

    fun openConversationLink(rawTarget: String): Boolean {
        val convId = rawTarget.trim()
            .removePrefix("conversation://")
            .trim('/')
            .substringBefore('?')
            .substringBefore('#')
        if (convId.isEmpty()) return false
        val match = sessions.firstOrNull { !it.isArchived && (it.providerSessionId == convId || it.id == convId) }
            ?: sessions.firstOrNull { it.providerSessionId == convId || it.id == convId }
            ?: return false
        if (match.isArchived) {
            toggleSessionArchived(match.id)
        }
        activeDockId = CORE_CHAT_ID
        selectSession(match.id)
        return true
    }

    fun detachSubagent(subagentId: String): Boolean {
        val idx = sessions.indexOfFirst { it.id == subagentId && it.parentSessionId != null }
        if (idx < 0) return false
        val sub = sessions[idx]
        val parentTitle = sessions.firstOrNull { it.id == sub.parentSessionId }?.title ?: "父代理"
        val updated = sub.copy(
            parentSessionId = null,
            forkedFromLabel = "分离自 · $parentTitle",
            updatedAt = "刚刚",
        )
        sessions[idx] = updated
        syncSessionToDaemon(updated)
        notifyChanged()
        return true
    }

    fun archiveSubagent(subagentId: String): Boolean = toggleSessionArchived(subagentId)

    fun archiveFinishedSubagents(parentSessionId: String): Int {
        val archivedSessions = mutableListOf<ChatSession>()
        for (i in sessions.indices) {
            val s = sessions[i]
            if (s.parentSessionId == parentSessionId && !s.isArchived && s.subagentStatus.isFinished) {
                val updated = s.copy(isArchived = true, isPinned = false, hasUnreadCompletion = false)
                sessions[i] = updated
                archivedSessions.add(updated)
            }
        }
        val archivedCount = archivedSessions.size
        if (archivedCount > 0) {
            archivedSessions.forEach { s ->
                syncSessionToDaemon(s)
            }
            if (sessions.firstOrNull { it.id == activeSessionId }?.isArchived == true) {
                activeSessionId = parentSessionId
            }
            if (sessions.firstOrNull { it.id == lastStandaloneSessionId }?.isArchived == true) {
                val parent = sessions.firstOrNull { it.id == parentSessionId && !it.isArchived }
                if (parent != null && parent.projectId == null) {
                    lastStandaloneSessionId = parent.id
                }
            }
            notifyChanged()
        }
        return archivedCount
    }

    private fun prioritizeActivity(states: Iterable<ActivityIndicatorState>): ActivityIndicatorState {
        var best = ActivityIndicatorState.NONE
        for (st in states) {
            if (st.ordinal > best.ordinal) {
                best = st
            }
        }
        return best
    }

    fun sessionActivityState(session: ChatSession): ActivityIndicatorState {
        val activelyViewed = isSessionActivelyViewed(session.id)
        val ownState = when {
            session.isRunning -> ActivityIndicatorState.RUNNING
            session.parentSessionId != null && session.subagentStatus == SubAgentStatus.RUNNING ->
                ActivityIndicatorState.RUNNING
            !activelyViewed && session.parentSessionId != null &&
                session.subagentStatus == SubAgentStatus.FAILED && session.hasUnreadCompletion ->
                ActivityIndicatorState.FAILED
            session.parentSessionId != null && session.subagentStatus == SubAgentStatus.NEEDS_INPUT ->
                ActivityIndicatorState.NEEDS_INPUT
            !activelyViewed && session.hasUnreadCompletion -> ActivityIndicatorState.COMPLETED_DOT
            !activelyViewed && session.parentSessionId != null && session.subagentStatus == SubAgentStatus.NEEDS_REVIEW ->
                ActivityIndicatorState.COMPLETED_DOT
            else -> ActivityIndicatorState.NONE
        }
        if (session.parentSessionId != null) {
            return ownState
        }
        val childStates = subagentsForParent(session.id).map { child ->
            when {
                child.isRunning || child.subagentStatus == SubAgentStatus.RUNNING ->
                    ActivityIndicatorState.RUNNING
                !activelyViewed && child.subagentStatus == SubAgentStatus.FAILED && child.hasUnreadCompletion ->
                    ActivityIndicatorState.FAILED
                child.subagentStatus == SubAgentStatus.NEEDS_INPUT ->
                    ActivityIndicatorState.NEEDS_INPUT
                !activelyViewed && (child.hasUnreadCompletion || child.subagentStatus == SubAgentStatus.NEEDS_REVIEW) ->
                    ActivityIndicatorState.COMPLETED_DOT
                else -> ActivityIndicatorState.NONE
            }
        }
        return prioritizeActivity(childStates + ownState)
    }

    fun projectActivityState(projectId: String): ActivityIndicatorState {
        val projectSessions = sessions.filter {
            it.projectId == projectId && !it.isArchived && it.parentSessionId == null
        }
        return prioritizeActivity(projectSessions.map { sessionActivityState(it) })
    }

    fun allProjectsActivityState(): ActivityIndicatorState =
        prioritizeActivity(projects.map { projectActivityState(it.id) })

    fun backgroundWorkspaceActivityState(excludeSessionId: String? = null): ActivityIndicatorState {
        val standaloneStates = sessions.filter {
            !it.isArchived && it.parentSessionId == null && it.projectId == null && it.id != excludeSessionId
        }.map { sessionActivityState(it) }
        return prioritizeActivity(standaloneStates + allProjectsActivityState())
    }

    @Volatile
    var isAppInForeground: Boolean = true
        private set

    fun setAppForeground(inForeground: Boolean) {
        val wasForeground = isAppInForeground
        isAppInForeground = inForeground
        if (!inForeground) {
            cancelDisconnectNoticeTimer()
            flushPendingStreamingPersistence()
        } else {
            if (!wasForeground) {
                cancelDisconnectNoticeTimer()
                hasNotifiedConnectionFailure = false
                suppressDisconnectToastUntilConnected = false
            }
            markActiveForegroundTargetsReadIfNeeded(notify = true)
        }
    }

    fun markActiveForegroundTargetsReadIfNeeded(notify: Boolean = true): Boolean {
        if (!isAppInForeground || activeMiniProgram != null) return false
        var changed = false
        if (isBotChatForeground) {
            val activeBotId = activeBotConversationId
            val conv = activeBotId?.let { id -> botConversations.firstOrNull { it.id == id } }
            if (conv != null) {
                val activeTopicUnread = conv.kind == BotConvKind.GROUP &&
                    conv.topics.firstOrNull { it.id == conv.activeTopicId }?.hasUnread == true
                val activeSideUnread = conv.kind != BotConvKind.GROUP &&
                    conv.activeSideChat()?.hasUnread == true
                val latestId = latestBotConvBubbleId(conv)
                val watermarkStale = latestId.isNotEmpty() && conv.lastReadBubbleId != latestId
                if (conv.unreadCount > 0 || activeTopicUnread || activeSideUnread || watermarkStale) {
                    val hadVisibleUnread = conv.unreadCount > 0 || activeTopicUnread || activeSideUnread
                    markBotConversationReadInPlace(conv)
                    appContext?.let { ctx ->
                        MiloStreamService.cancelAlertForTarget(
                            ctx,
                            targetType = "bot",
                            targetId = conv.id,
                            topicId = if (conv.kind == BotConvKind.GROUP) conv.activeTopicId.orEmpty() else "",
                            sideChatId = if (conv.kind != BotConvKind.GROUP) conv.activeSideChatId.orEmpty() else "",
                        )
                    }
                    syncBotBadge()
                    if (hadVisibleUnread) {
                        changed = true
                    }
                }
            }
        }
        val activeSessId = activeSessionId
        if (activeSessId.isNotBlank() && isSessionActivelyViewed(activeSessId)) {
            val activeSess = sessions.firstOrNull { it.id == activeSessId }
            val hasUnread = activeSess?.hasUnreadCompletion == true ||
                (activeSess?.parentSessionId != null && activeSess.subagentStatus == SubAgentStatus.NEEDS_REVIEW) ||
                (activeSess?.parentSessionId == null && sessions.any {
                    it.parentSessionId == activeSessId && !it.isArchived && it.subagentStatus == SubAgentStatus.FAILED && it.hasUnreadCompletion
                })
            if (hasUnread) {
                markSessionReadInPlace(activeSessId)
                changed = true
            }
        }
        if (changed && notify) {
            notifyChanged()
        }
        return changed
    }

    fun isSessionActivelyViewed(sessionId: String): Boolean {
        val onChatSurface = activeDockId == CORE_CHAT_ID || isPushedWorkspaceDockActive()
        if (!isAppInForeground ||
            !onChatSurface ||
            chatSubPage != ChatSubPage.CHAT ||
            viewingProjectId != null ||
            activeMiniProgram != null ||
            isBotChatForeground
        ) {
            return false
        }
        if (activeSessionId == sessionId) return true
        val active = sessions.firstOrNull { it.id == activeSessionId && !it.isArchived }
        return active?.parentSessionId == sessionId
    }

    fun displaySessionUpdatedAt(
        session: ChatSession,
        nowMs: Long = System.currentTimeMillis(),
    ): String = SessionTimeFormatter.formatSessionSidebarTime(
        session = session,
        isRunning = isSessionOrChildRunning(session),
        nowMs = nowMs,
    )

    fun displayBotConversationLastTime(
        conv: BotConversation,
        nowMs: Long = System.currentTimeMillis(),
    ): String = SessionTimeFormatter.formatBotConversationTime(
        conv = conv,
        nowMs = nowMs,
    )

    fun completeRunningSession(sessionId: String): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val old = sessions[idx]
        val isViewedNow = isSessionActivelyViewed(sessionId)
        val nowMs = System.currentTimeMillis()
        val nextSubagentStatus = if (old.parentSessionId != null && old.subagentStatus == SubAgentStatus.RUNNING) {
            if (isViewedNow) SubAgentStatus.COMPLETED else SubAgentStatus.NEEDS_REVIEW
        } else {
            old.subagentStatus
        }
        sessions[idx] = old.copy(
            isRunning = false,
            activeMessageId = null,
            hasUnreadCompletion = !isViewedNow,
            updatedAt = "刚刚",
            updatedAtMs = nowMs,
            subagentStatus = nextSubagentStatus,
            durationLabel = if (old.parentSessionId != null) "已完成" else old.durationLabel,
        )
        notifyChanged()
        return true
    }

    fun isSessionOrChildRunning(session: ChatSession): Boolean {
        if (session.isRunning) return true
        if (session.parentSessionId != null && session.subagentStatus == SubAgentStatus.RUNNING) return true
        if (session.parentSessionId == null) {
            return subagentsForParent(session.id).any { it.isRunning || it.subagentStatus == SubAgentStatus.RUNNING }
        }
        return false
    }

    fun stopSessionGeneration(sessionId: String): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        var changed = false
        val nowMs = System.currentTimeMillis()
        val target = sessions[idx]
        val directRun = chatStreams.remove(sessionId)
        directRun?.cancel()
        if (directRun != null) {
            clearStreamingTextBuffer("sm:$sessionId:")
            clearStreamingTextBuffer("st:$sessionId:")
        }
        if (target.isRunning || (target.parentSessionId != null && target.subagentStatus == SubAgentStatus.RUNNING)) {
            sessions[idx] = target.copy(
                isRunning = false,
                activeMessageId = null,
                hasUnreadCompletion = false,
                updatedAt = "刚刚",
                updatedAtMs = nowMs,
                subagentStatus = if (target.parentSessionId != null && target.subagentStatus == SubAgentStatus.RUNNING) {
                    SubAgentStatus.COMPLETED
                } else {
                    target.subagentStatus
                },
                durationLabel = if (target.parentSessionId != null) "已停止" else target.durationLabel,
            )
            changed = true
        }
        if (target.parentSessionId == null) {
            for (ci in sessions.indices) {
                val child = sessions[ci]
                if (child.parentSessionId == sessionId && (child.isRunning || child.subagentStatus == SubAgentStatus.RUNNING)) {
                    sessions[ci] = child.copy(
                        isRunning = false,
                        activeMessageId = null,
                        subagentStatus = SubAgentStatus.COMPLETED,
                        durationLabel = "已停止",
                        updatedAt = "刚刚",
                        updatedAtMs = nowMs,
                    )
                    changed = true
                }
            }
        }
        if (changed) {
            if (directRun == null && MiloRemoteClient.isConnected) {
                MiloRemoteClient.fireRPC("chat.stop", JSONObject().apply { put("sessionId", sessionId) })
            }
            notifyChanged()
        }
        return changed
    }

    fun navigateBackWithinChatTab(): Boolean = when (chatSubPage) {
        ChatSubPage.CHAT -> {
            val cur = activeSession()
            val parent = parentSessionFor(cur)
            if (parent != null) {
                val keepHubBack = returnToProjectsHubOnBack
                markSessionReadInPlace(parent.id)
                activeSessionId = parent.id
                if (parent.projectId == null && parent.parentSessionId == null) {
                    lastStandaloneSessionId = parent.id
                }
                returnToProjectsHubOnBack = if (parent.projectId != null) keepHubBack else false
                currentViewingProjectId = null
                chatSubPage = ChatSubPage.CHAT
                settingsRoute = SettingsRoute.ROOT
                lastExitWasBack = true
                notifyChanged()
                true
            } else if (cur.parentSessionId != null && cur.projectId == null) {
                val root = rootStandaloneSession()
                markSessionReadInPlace(root.id)
                activeSessionId = root.id
                currentViewingProjectId = null
                chatSubPage = ChatSubPage.CHAT
                returnToProjectsHubOnBack = false
                lastExitWasBack = true
                notifyChanged()
                true
            } else {
                val parentProjectId = cur.projectId
                if (parentProjectId != null && activePinnedProjectId() == parentProjectId) {
                    val root = rootStandaloneSession()
                    markSessionReadInPlace(root.id)
                    activeSessionId = root.id
                    currentViewingProjectId = null
                    chatSubPage = ChatSubPage.CHAT
                    settingsRoute = SettingsRoute.ROOT
                    returnToProjectsHubOnBack = false
                    lastExitWasBack = true
                    notifyChanged()
                    true
                } else if (parentProjectId != null && projects.any { it.id == parentProjectId }) {
                    currentViewingProjectId = parentProjectId
                    chatSubPage = ChatSubPage.PROJECT_OVERVIEW
                    settingsRoute = SettingsRoute.ROOT
                    lastExitWasBack = true
                    notifyChanged()
                    true
                } else {
                    false
                }
            }
        }
        ChatSubPage.PROJECT_OVERVIEW -> {
            if (returnToProjectsHubOnBack) {
                chatSubPage = ChatSubPage.PROJECTS_HUB
                currentViewingProjectId = null
                returnToProjectsHubOnBack = false
                lastExitWasBack = true
                notifyChanged()
                true
            } else {
                val root = rootStandaloneSession()
                markSessionReadInPlace(root.id)
                activeSessionId = root.id
                currentViewingProjectId = null
                chatSubPage = ChatSubPage.CHAT
                returnToProjectsHubOnBack = false
                lastExitWasBack = true
                notifyChanged()
                true
            }
        }
        ChatSubPage.SETTINGS -> {
            val parentRoute = settingsRoute.parent
            if (parentRoute != null) {
                settingsRoute = parentRoute
                lastExitWasBack = true
                notifyChanged()
                true
            } else {
                val root = rootStandaloneSession()
                markSessionReadInPlace(root.id)
                activeSessionId = root.id
                currentViewingProjectId = null
                chatSubPage = ChatSubPage.CHAT
                settingsRoute = SettingsRoute.ROOT
                returnToProjectsHubOnBack = false
                lastExitWasBack = true
                notifyChanged()
                true
            }
        }
        ChatSubPage.PROJECTS_HUB, ChatSubPage.SCHEDULED_TASKS -> {
            val root = rootStandaloneSession()
            markSessionReadInPlace(root.id)
            activeSessionId = root.id
            currentViewingProjectId = null
            chatSubPage = ChatSubPage.CHAT
            returnToProjectsHubOnBack = false
            lastExitWasBack = true
            notifyChanged()
            true
        }
    }

    fun selectSession(sessionId: String, allowArchived: Boolean = false, forceChatDock: Boolean = false) {
        val idx = sessions.indexOfFirst { it.id == sessionId && (allowArchived || !it.isArchived) }
        if (idx < 0) return
        val prevActiveProjId = sessions.firstOrNull { it.id == activeSessionId }?.projectId
        val target = sessions[idx]
        if (!target.isArchived) {
            markSessionReadInPlace(sessionId)
        }
        val preserveHubReturn = !forceChatDock && target.projectId != null && (
            chatSubPage == ChatSubPage.PROJECT_OVERVIEW ||
                chatSubPage == ChatSubPage.PROJECTS_HUB ||
                (chatSubPage == ChatSubPage.CHAT && prevActiveProjId == target.projectId)
            )
        activeSessionId = target.id
        explicitlyViewingArchivedSessionId = if (target.isArchived) target.id else null
        activeMiniProgram = null
        if (target.projectId == null) {
            if (target.parentSessionId == null && !target.isArchived) {
                lastStandaloneSessionId = target.id
            }
            returnToProjectsHubOnBack = false
        } else if (!preserveHubReturn) {
            returnToProjectsHubOnBack = false
        }
        lastExitWasBack = false
        sessionEntryScrollSeq += 1
        currentViewingProjectId = null
        chatSubPage = ChatSubPage.CHAT
        settingsRoute = SettingsRoute.ROOT
        val keepProjectsHostDock = !forceChatDock && target.projectId != null && (
            activeDockId == "dock_feat_projects" ||
                activeDockId == "dock_${target.projectId}" ||
                (activeDockId == CORE_PANEL_ID && previewFeatureTile?.targetId == "feat_projects")
            )
        if (!keepProjectsHostDock) {
            clearPanelFeaturePreview()
            activeDockId = CORE_CHAT_ID
        }
        clearBotOverlayState()
        appContext?.let { ctx ->
            MiloStreamService.cancelAlertForTarget(
                ctx,
                targetType = "session",
                targetId = target.id,
                cancelAllScopesForTarget = true,
            )
        }
        notifyChanged()
    }

    fun toggleSessionPinned(sessionId: String): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val old = sessions[idx]
        if (old.parentSessionId != null) return false
        val nextPinned = !old.isPinned
        val updated = old.copy(isPinned = nextPinned)
        sessions[idx] = updated
        syncSessionToDaemon(updated)
        notifyChanged()
        return nextPinned
    }

    fun renameSession(sessionId: String, newTitle: String): Boolean {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return false
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val old = sessions[idx]
        val updated = old.copy(
            title = clean,
            updatedAt = "刚刚",
            updatedAtMs = System.currentTimeMillis(),
            hasCustomTitle = true,
        )
        sessions[idx] = updated
        syncSessionToDaemon(updated)
        notifyChanged()
        return true
    }

    fun moveSessionToProject(
        sessionId: String,
        targetProjectId: String?,
        keepInBackground: Boolean = false,
    ): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val old = sessions[idx]
        val targetProj = targetProjectId?.let { id -> projects.firstOrNull { it.id == id } }
        val detachedFromParent = old.parentSessionId != null && targetProj?.id != old.projectId
        val parentTitle = if (detachedFromParent) {
            sessions.firstOrNull { it.id == old.parentSessionId }?.title ?: "父代理"
        } else {
            null
        }
        fun ChatSession.forTargetProject() = if (targetProj?.id == projectId) this else copy(
            providerSessionId = null, diffAdded = 0, diffRemoved = 0,
        )
        val updatedSelf = old.forTargetProject().copy(
            projectId = targetProj?.id,
            groupLabel = targetProj?.name ?: "今天",
            parentSessionId = if (detachedFromParent) null else old.parentSessionId,
            forkedFromLabel = if (detachedFromParent) (old.forkedFromLabel ?: "分离自 · $parentTitle") else old.forkedFromLabel,
        )
        sessions[idx] = updatedSelf
        val syncedSessions = mutableListOf(updatedSelf)
        if (!detachedFromParent) {
            for (ci in sessions.indices) {
                val child = sessions[ci]
                if (child.parentSessionId == sessionId) {
                    val updatedChild = child.forTargetProject().copy(
                        projectId = targetProj?.id,
                        groupLabel = targetProj?.name ?: "今天",
                    )
                    sessions[ci] = updatedChild
                    syncedSessions.add(updatedChild)
                }
            }
        }
        if (keepInBackground && targetProj != null && activeSessionId == sessionId) {
            val nextRoot = rootStandaloneSession()
            activeSessionId = nextRoot.id
            lastStandaloneSessionId = nextRoot.id
        } else if (targetProj == null && activeSessionId == sessionId) {
            if (sessions[idx].parentSessionId == null) {
                lastStandaloneSessionId = sessionId
            }
            returnToProjectsHubOnBack = false
            lastExitWasBack = false
        }
        syncedSessions.forEach { syncSessionToDaemon(it) }
        notifyChanged()
        return true
    }

    fun toggleSessionLocked(sessionId: String): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val nextLocked = !sessions[idx].isLocked
        val updated = sessions[idx].copy(isLocked = nextLocked)
        sessions[idx] = updated
        syncSessionToDaemon(updated)
        notifyChanged()
        return nextLocked
    }

    fun toggleSessionArchived(sessionId: String): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val old = sessions[idx]
        val nextArchived = !old.isArchived
        val orphanOnRestore = !nextArchived && old.parentSessionId != null &&
            sessions.none { it.id == old.parentSessionId && !it.isArchived }
        val parentName = if (orphanOnRestore) {
            sessions.firstOrNull { it.id == old.parentSessionId }?.title ?: "父代理"
        } else {
            null
        }
        val runningStopIds = mutableListOf<String>()
        if (nextArchived && old.isRunning) {
            runningStopIds.add(old.id)
        }
        val updatedSelf = old.copy(
            isArchived = nextArchived,
            isPinned = if (nextArchived) false else old.isPinned,
            hasUnreadCompletion = if (nextArchived) false else old.hasUnreadCompletion,
            isRunning = if (nextArchived) false else old.isRunning,
            parentSessionId = if (orphanOnRestore) null else old.parentSessionId,
            forkedFromLabel = if (orphanOnRestore) (old.forkedFromLabel ?: "分离自 · $parentName") else old.forkedFromLabel,
        )
        sessions[idx] = updatedSelf
        val syncedSessions = mutableListOf(updatedSelf)
        if (old.parentSessionId == null) {
            for (ci in sessions.indices) {
                val child = sessions[ci]
                if (child.parentSessionId == sessionId) {
                    if (nextArchived && child.isRunning) {
                        runningStopIds.add(child.id)
                    }
                    val updatedChild = child.copy(
                        isArchived = nextArchived,
                        isPinned = if (nextArchived) false else child.isPinned,
                        hasUnreadCompletion = if (nextArchived) false else child.hasUnreadCompletion,
                        isRunning = if (nextArchived) false else child.isRunning,
                    )
                    sessions[ci] = updatedChild
                    syncedSessions.add(updatedChild)
                }
            }
        }
        reconcileExplicitlyViewingArchivedSession()
        if (nextArchived) {
            val parent = old.parentSessionId?.let { pid -> sessions.firstOrNull { it.id == pid && !it.isArchived } }
            if (lastStandaloneSessionId == sessionId || sessions.firstOrNull { it.id == lastStandaloneSessionId }?.isArchived == true) {
                if (parent != null && parent.projectId == null && parent.parentSessionId == null) {
                    lastStandaloneSessionId = parent.id
                } else {
                    lastStandaloneSessionId = rootStandaloneSession().id
                }
            }
            if (syncedSessions.any { it.id == activeSessionId }) {
                if (parent != null) {
                    activeSessionId = parent.id
                    markSessionReadInPlace(parent.id)
                } else if (chatSubPage == ChatSubPage.CHAT && old.projectId != null && projects.any { it.id == old.projectId }) {
                    currentViewingProjectId = old.projectId
                    chatSubPage = ChatSubPage.PROJECT_OVERVIEW
                    val root = rootStandaloneSession()
                    activeSessionId = root.id
                    markSessionReadInPlace(root.id)
                } else {
                    val root = rootStandaloneSession()
                    activeSessionId = root.id
                    markSessionReadInPlace(root.id)
                }
            }
        }
        runningStopIds.forEach { stopId ->
            if (shouldSyncToRemote() || remoteRpcObserverForTest != null) {
                dispatchRemoteRpc("chat.stop", JSONObject().apply { put("sessionId", stopId) })
            }
        }
        syncedSessions.forEach { syncSessionToDaemon(it) }
        notifyChanged()
        return nextArchived
    }

    fun archivedSessions(): List<ChatSession> = sessions.filter { sess ->
        sess.isArchived && (
            sess.parentSessionId == null ||
                sessions.none { p -> p.id == sess.parentSessionId && p.isArchived }
            )
    }

    fun deleteSession(sessionId: String): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val target = sessions[idx]
        if (target.isLocked) return false
        sessions.removeAt(idx)
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "session.delete",
                JSONObject().apply { put("sessionId", sessionId) },
            )
        }
        val deletedIds = mutableSetOf(sessionId)
        for (ci in sessions.indices.reversed()) {
            val child = sessions[ci]
            if (child.parentSessionId == sessionId) {
                if (!child.isLocked) {
                    deletedIds.add(child.id)
                    sessions.removeAt(ci)
                } else {
                    sessions[ci] = child.copy(parentSessionId = null)
                }
            }
        }
        for (ti in scheduledTasks.indices) {
            if (scheduledTasks[ti].sessionId in deletedIds) {
                scheduledTasks[ti] = scheduledTasks[ti].copy(
                    isEnabled = false,
                    nextRunLabel = "原对话已删除",
                )
            }
        }
        val parent = target.parentSessionId?.let { pid -> sessions.firstOrNull { it.id == pid && !it.isArchived } }
        if (lastStandaloneSessionId in deletedIds) {
            if (parent != null && parent.projectId == null && parent.parentSessionId == null) {
                lastStandaloneSessionId = parent.id
            } else {
                lastStandaloneSessionId = rootStandaloneSession().id
            }
        }
        if (activeSessionId in deletedIds) {
            if (parent != null) {
                activeSessionId = parent.id
                markSessionReadInPlace(parent.id)
            } else if (chatSubPage == ChatSubPage.CHAT && target.projectId != null && projects.any { it.id == target.projectId }) {
                currentViewingProjectId = target.projectId
                chatSubPage = ChatSubPage.PROJECT_OVERVIEW
                val root = rootStandaloneSession()
                activeSessionId = root.id
                markSessionReadInPlace(root.id)
            } else {
                val root = rootStandaloneSession()
                activeSessionId = root.id
                markSessionReadInPlace(root.id)
            }
        }
        notifyChanged()
        return true
    }

    fun toggleProjectPinned(projectId: String): Boolean {
        val idx = projects.indexOfFirst { it.id == projectId }
        if (idx < 0) return false
        val nextPinned = !projects[idx].isPinned
        val updated = projects[idx].copy(isPinned = nextPinned)
        projects[idx] = updated
        syncProjectToDaemon(updated)
        notifyChanged()
        return nextPinned
    }

    fun deleteProject(projectId: String, deleteInnerSessions: Boolean = false): Boolean {
        val idx = projects.indexOfFirst { it.id == projectId }
        if (idx < 0) return false
        val wasActiveInDeletedProject = sessions.firstOrNull { it.id == activeSessionId }?.projectId == projectId
        projects.removeAt(idx)
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "project.delete",
                JSONObject().apply {
                    put("projectId", projectId)
                    put("deleteInnerSessions", deleteInnerSessions)
                },
            )
        }
        projectOverviewDrafts.remove(projectId)
        projectOverviewAttachments.remove(projectId)
        pinnableTiles.removeAll { it.kind == PinnableKind.PROJECT && it.targetId == projectId }
        val dockIdx = dockItems.indexOfFirst { it.kind == DockItemKind.PINNED_PROJECT && it.targetId == projectId }
        if (dockIdx >= 0) {
            dockItems.removeAt(dockIdx)
            if (activeDockId == "dock_$projectId") {
                activeDockId = CORE_CHAT_ID
            }
        }
        val purgedSessionIds = mutableSetOf<String>()
        for (i in sessions.indices.reversed()) {
            val sess = sessions[i]
            if (sess.projectId == projectId) {
                if (deleteInnerSessions && !sess.isLocked) {
                    purgedSessionIds.add(sess.id)
                    sessions.removeAt(i)
                } else {
                    sessions[i] = sess.copy(
                        projectId = null,
                        groupLabel = "今天",
                        parentSessionId = if (deleteInnerSessions && sess.parentSessionId != null) null else sess.parentSessionId,
                    )
                }
            }
        }
        if (purgedSessionIds.isNotEmpty()) {
            for (ti in scheduledTasks.indices) {
                if (scheduledTasks[ti].sessionId in purgedSessionIds) {
                    scheduledTasks[ti] = scheduledTasks[ti].copy(
                        isEnabled = false,
                        nextRunLabel = "原对话已删除",
                    )
                }
            }
        }
        if (editingSettingsProjectId == projectId) {
            editingSettingsProjectId = null
            if (chatSubPage == ChatSubPage.SETTINGS && settingsRoute == SettingsRoute.PROJECT_DETAIL) {
                settingsRoute = SettingsRoute.PROJECT_MANAGEMENT
                lastExitWasBack = true
            }
        }
        if (currentViewingProjectId == projectId) {
            currentViewingProjectId = null
            if (returnToProjectsHubOnBack) {
                chatSubPage = ChatSubPage.PROJECTS_HUB
                returnToProjectsHubOnBack = false
            } else {
                val root = rootStandaloneSession()
                activeSessionId = root.id
                markSessionReadInPlace(root.id)
                chatSubPage = ChatSubPage.CHAT
                lastExitWasBack = true
            }
        } else if (wasActiveInDeletedProject) {
            val root = rootStandaloneSession()
            activeSessionId = root.id
            markSessionReadInPlace(root.id)
        }
        activeSession()
        notifyChanged()
        return true
    }

    private fun resolvedModelOptionLookup(): Pair<Map<String, ModelOption>, Map<String, ModelOption>> {
        modelOptionLookupCache?.let { return it }
        val catalog = modelCatalog
        val byProviderAndKey = HashMap<String, ModelOption>(catalog.size * 2 + 4)
        val byKey = HashMap<String, ModelOption>(catalog.size * 2 + 4)
        for (opt in catalog) {
            val pnKey = "${opt.provider}\u0000${opt.name}"
            if (pnKey !in byProviderAndKey) byProviderAndKey[pnKey] = opt
            if (opt.name !in byKey) byKey[opt.name] = opt
            val slug = opt.slug
            if (!slug.isNullOrEmpty()) {
                val psKey = "${opt.provider}\u0000$slug"
                if (psKey !in byProviderAndKey) byProviderAndKey[psKey] = opt
                if (slug !in byKey) byKey[slug] = opt
            }
        }
        val built = byProviderAndKey to byKey
        modelOptionLookupCache = built
        return built
    }

    fun modelOptionFor(providerName: String, modelName: String): ModelOption? {
        val (byProviderAndKey, byKey) = resolvedModelOptionLookup()
        return byProviderAndKey["$providerName\u0000$modelName"] ?: byKey[modelName]
    }

    fun modelSupportsManualEffort(providerName: String, modelName: String): Boolean {
        val opt = modelOptionFor(providerName, modelName) ?: return true
        return opt.supportedEfforts.isNotEmpty()
    }

    fun coerceEffortForModel(
        providerName: String,
        modelName: String,
        requested: ReasoningEffort,
    ): ReasoningEffort {
        val opt = modelOptionFor(providerName, modelName) ?: return requested
        if (opt.supportedEfforts.isEmpty()) return ReasoningEffort.NONE
        if (requested in opt.supportedEfforts) return requested
        if (requested == ReasoningEffort.NONE) {
            return if (opt.defaultEffort in opt.supportedEfforts) {
                opt.defaultEffort
            } else {
                opt.supportedEfforts.last()
            }
        }
        return opt.supportedEfforts.minWithOrNull(
            compareBy<ReasoningEffort> { kotlin.math.abs(it.levelIndex - requested.levelIndex) }
                .thenBy { if (it == opt.defaultEffort) 0 else 1 }
                .thenBy { it.levelIndex },
        ) ?: opt.defaultEffort
    }

    fun resolveEffortForModelSwitch(
        providerName: String,
        modelName: String,
        fromProvider: String? = null,
        fromModel: String? = null,
        currentEffort: ReasoningEffort? = null,
    ): ReasoningEffort {
        if (fromProvider == providerName && fromModel == modelName && currentEffort != null) {
            return coerceEffortForModel(providerName, modelName, currentEffort)
        }
        val opt = modelOptionFor(providerName, modelName) ?: return currentEffort ?: ReasoningEffort.HIGH
        if (opt.supportedEfforts.isEmpty()) return ReasoningEffort.NONE
        return coerceEffortForModel(opt.provider, opt.name, opt.defaultEffort)
    }

    fun normalizeLegacyModelName(providerName: String, modelName: String): Pair<String, ReasoningEffort?> {
        val trimmed = modelName.trim()
        if (providerName != "Antigravity") return trimmed to null
        if (modelCatalog.any { it.provider == providerName && (it.name == trimmed || it.slug == trimmed) }) {
            return trimmed to null
        }
        val suffixMap = listOf(
            " (Extra High)" to ReasoningEffort.XHIGH,
            " (XHigh)" to ReasoningEffort.XHIGH,
            " (High)" to ReasoningEffort.HIGH,
            " (Medium)" to ReasoningEffort.MEDIUM,
            " (Low)" to ReasoningEffort.LOW,
        )
        for ((suffix, eff) in suffixMap) {
            if (trimmed.endsWith(suffix)) {
                val base = trimmed.removeSuffix(suffix).trim()
                return base to eff
            }
        }
        return trimmed to null
    }

    fun formattedEffortLabel(provider: String, model: String, effort: ReasoningEffort): String {
        if (!modelSupportsManualEffort(provider, model)) return ""
        val resolved = coerceEffortForModel(provider, model, effort)
        return resolved.labelForProvider(provider)
    }

    fun formattedModelTag(
        provider: String,
        model: String,
        effort: ReasoningEffort,
        extraParts: List<String> = emptyList(),
        trailingSuffix: String = "",
    ): String {
        val effortText = formattedEffortLabel(provider, model, effort)
        val parts = mutableListOf(provider, model)
        if (effortText.isNotEmpty()) parts += L("思考:$effortText", "Thinking: $effortText")
        parts += extraParts
        return parts.joinToString(" · ") + trailingSuffix
    }

    fun composerModelTriggerText(cfg: SessionModelConfig): String {
        val effortText = formattedEffortLabel(cfg.providerName, cfg.modelName, cfg.reasoningEffort)
        return if (effortText.isEmpty()) cfg.modelName else "${cfg.modelName} · $effortText"
    }

    fun setActiveSessionModelConfig(
        providerName: String,
        modelName: String,
        effort: ReasoningEffort,
        permission: ModelPermission = currentSessionModelConfig().permission,
        targetSessionId: String? = null,
        fastMode: Boolean = currentSessionModelConfig(targetSessionId).fastMode,
        planMode: Boolean = currentSessionModelConfig(targetSessionId).planMode,
        multiAgentMode: Boolean = currentSessionModelConfig(targetSessionId).multiAgentMode,
    ) {
        val finalEffort = coerceEffortForModel(providerName, modelName, effort)
        val finalFast = fastMode && (modelOptionFor(providerName, modelName)?.supportsFastMode == true)
        val resolvedId = targetSessionId ?: if (viewingProjectId == null) activeSessionId else null
        if (resolvedId == null) {
            defaultProviderName = providerName
            defaultModelName = modelName
            defaultReasoningEffort = finalEffort
            defaultModelPermission = permission
            defaultFastMode = finalFast
            defaultPlanMode = planMode
            defaultMultiAgentMode = multiAgentMode
            hasUserExplicitDefaultModel = true
            hasUserExplicitDefaultPermission = true
            syncSettingsToDaemon()
        } else {
            val idx = sessions.indexOfFirst { it.id == resolvedId }
            if (idx >= 0) {
                val updated = sessions[idx].copy(
                    providerName = providerName,
                    modelName = modelName,
                    reasoningEffort = finalEffort,
                    permission = permission,
                    fastMode = finalFast,
                    planMode = planMode,
                    multiAgentMode = multiAgentMode,
                )
                sessions[idx] = updated
                if (MiloRemoteClient.isConnected) {
                    MiloRemoteClient.fireRPC("session.upsert", MiloWireCodec.encodeSession(updated))
                }
            }
        }
        notifyChanged()
    }

    private fun isSubagentSessionTarget(targetSessionId: String?): Boolean {
        val resolvedId = targetSessionId ?: if (viewingProjectId == null) activeSessionId else null
        return resolvedId != null && sessions.firstOrNull { it.id == resolvedId }?.parentSessionId != null
    }

    fun setSessionPlanMode(enabled: Boolean, targetSessionId: String? = null) {
        val cfg = currentSessionModelConfig(targetSessionId)
        if (cfg.planMode == enabled) return
        if (!isSubagentSessionTarget(targetSessionId)) {
            defaultPlanMode = enabled
        }
        setActiveSessionModelConfig(
            providerName = cfg.providerName,
            modelName = cfg.modelName,
            effort = cfg.reasoningEffort,
            permission = cfg.permission,
            targetSessionId = targetSessionId,
            fastMode = cfg.fastMode,
            planMode = enabled,
            multiAgentMode = cfg.multiAgentMode,
        )
    }

    fun toggleSessionPlanMode(targetSessionId: String? = null): Boolean {
        val next = !currentSessionModelConfig(targetSessionId).planMode
        setSessionPlanMode(next, targetSessionId)
        return next
    }

    fun setSessionMultiAgentMode(enabled: Boolean, targetSessionId: String? = null) {
        val cfg = currentSessionModelConfig(targetSessionId)
        if (cfg.multiAgentMode == enabled) return
        setActiveSessionModelConfig(
            providerName = cfg.providerName,
            modelName = cfg.modelName,
            effort = cfg.reasoningEffort,
            permission = cfg.permission,
            targetSessionId = targetSessionId,
            fastMode = cfg.fastMode,
            planMode = cfg.planMode,
            multiAgentMode = enabled,
        )
    }

    fun toggleSessionMultiAgentMode(targetSessionId: String? = null): Boolean {
        val next = !currentSessionModelConfig(targetSessionId).multiAgentMode
        setSessionMultiAgentMode(next, targetSessionId)
        return next
    }

    fun setActiveSessionModel(modelName: String) {
        val matched = modelCatalog.firstOrNull { it.name == modelName }
        val curCfg = currentSessionModelConfig()
        setActiveSessionModelConfig(
            providerName = matched?.provider ?: curCfg.providerName,
            modelName = modelName,
            effort = curCfg.reasoningEffort,
            permission = curCfg.permission,
            fastMode = curCfg.fastMode,
            planMode = curCfg.planMode,
            multiAgentMode = curCfg.multiAgentMode,
        )
    }

    private fun addProjectRecord(
        name: String,
        subtitle: String,
        workspacePath: String? = null,
    ): ProjectItem {
        val cleanName = name.trim().ifEmpty { "project-${projects.size + 1}" }
        val cleanSub = subtitle.trim()
        val resolvedPath = workspacePath?.trim()?.takeIf { it.isNotEmpty() } ?: buildDefaultProjectPath(cleanName)
        val colors = listOf(0xFF1F6F58.toInt(), 0xFF4338CA.toInt(), 0xFF2B6CB0.toInt(), 0xFFBE185D.toInt())
        val project = ProjectItem(
            id = nextUid("proj"),
            name = cleanName,
            branch = "main",
            subtitle = cleanSub,
            accentColor = colors[projects.size % colors.size],
            workspacePath = resolvedPath,
        )
        projects.add(0, project)
        pinnableTiles.add(
            PinnableTile(
                id = "tile_${project.id}",
                title = project.name,
                subtitle = cleanSub.ifEmpty { "项目快捷入口 · ${project.branch}" },
                badge = "项目",
                icon = AppIcon.FOLDER,
                accentColor = project.accentColor,
                kind = PinnableKind.PROJECT,
                targetId = project.id,
            ),
        )
        return project
    }

    fun createProject(
        name: String,
        subtitle: String = "",
        fromProjectsHub: Boolean = (chatSubPage == ChatSubPage.PROJECTS_HUB || returnToProjectsHubOnBack),
        preserveCurrentDock: Boolean = false,
    ): ProjectItem {
        val project = addProjectRecord(name, subtitle)
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("project.create", MiloWireCodec.encodeProject(project))
        }
        openProjectOverview(project.id, fromProjectsHub = fromProjectsHub, preserveCurrentDock = preserveCurrentDock)
        return project
    }

    fun createProjectRecordOnly(
        name: String,
        subtitle: String = "",
        workspacePath: String? = null,
    ): ProjectItem {
        val project = addProjectRecord(name, subtitle, workspacePath)
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("project.create", MiloWireCodec.encodeProject(project))
        }
        notifyChanged()
        return project
    }

    fun updateProjectWorkspacePath(projectId: String, newPath: String): Boolean {
        val projIdx = projects.indexOfFirst { it.id == projectId }
        if (projIdx < 0) return false
        val old = projects[projIdx]
        val resolved = newPath.trim().ifEmpty { buildDefaultProjectPath(old.name) }.let {
            if (it.length > 1) it.trimEnd('/') else it
        }
        val updated = old.copy(workspacePath = resolved)
        projects[projIdx] = updated
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("project.update", MiloWireCodec.encodeProject(updated))
        }
        notifyChanged()
        return true
    }

    fun updateProjectBranch(projectId: String, newBranch: String): Boolean {
        val projIdx = projects.indexOfFirst { it.id == projectId }
        if (projIdx < 0) return false
        val clean = newBranch.trim()
        if (clean.isEmpty()) return false
        val old = projects[projIdx]
        val updated = old.copy(branch = clean)
        projects[projIdx] = updated
        val tileIdx = pinnableTiles.indexOfFirst { it.kind == PinnableKind.PROJECT && it.targetId == projectId }
        if (tileIdx >= 0 && old.subtitle.isEmpty()) {
            pinnableTiles[tileIdx] = pinnableTiles[tileIdx].copy(
                subtitle = "项目快捷入口 · $clean",
            )
        }
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("project.update", MiloWireCodec.encodeProject(updated))
        }
        notifyChanged()
        return true
    }

    fun updateProjectDetails(projectId: String, name: String, subtitle: String) {
        val projIdx = projects.indexOfFirst { it.id == projectId }
        if (projIdx < 0) return
        val old = projects[projIdx]
        val newName = name.trim().ifEmpty { old.name }
        val newSub = subtitle.trim()
        val updated = old.copy(name = newName, subtitle = newSub)
        projects[projIdx] = updated
        for (i in sessions.indices) {
            if (sessions[i].projectId == projectId) {
                sessions[i] = sessions[i].copy(groupLabel = newName)
            }
        }
        val tileIdx = pinnableTiles.indexOfFirst { it.kind == PinnableKind.PROJECT && it.targetId == projectId }
        if (tileIdx >= 0) {
            pinnableTiles[tileIdx] = pinnableTiles[tileIdx].copy(
                title = newName,
                subtitle = newSub.ifEmpty { "项目快捷入口 · ${old.branch}" },
            )
        }
        val dockIdx = dockItems.indexOfFirst { it.kind == DockItemKind.PINNED_PROJECT && it.targetId == projectId }
        if (dockIdx >= 0) {
            dockItems[dockIdx] = dockItems[dockIdx].copy(title = newName)
        }
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("project.update", MiloWireCodec.encodeProject(updated))
        }
        notifyChanged()
    }

    fun getComposerDraftText(sessionId: String?, viewingProjId: String? = null): String {
        if (viewingProjId != null) return projectOverviewDrafts[viewingProjId].orEmpty()
        return sessionId?.let { id -> sessions.firstOrNull { it.id == id }?.draftText }.orEmpty()
    }

    fun updateComposerDraftText(sessionId: String?, viewingProjId: String? = null, text: String) {
        if (viewingProjId != null) {
            if (text.isEmpty()) projectOverviewDrafts.remove(viewingProjId) else projectOverviewDrafts[viewingProjId] = text
            return
        }
        val id = sessionId ?: return
        val idx = sessions.indexOfFirst { it.id == id }
        if (idx >= 0 && sessions[idx].draftText != text) {
            sessions[idx] = sessions[idx].copy(draftText = text)
            ChatPersistence.scheduleSave(delayMs = 1200L)
        }
    }

    fun getComposerAttachments(sessionId: String?, viewingProjId: String? = null): List<ComposerAttachment> {
        if (viewingProjId != null) return projectOverviewAttachments[viewingProjId].orEmpty()
        return sessionId?.let { id -> sessions.firstOrNull { it.id == id }?.stagedAttachments }.orEmpty()
    }

    fun updateComposerAttachments(
        sessionId: String?,
        viewingProjId: String? = null,
        attachments: List<ComposerAttachment>,
    ) {
        val copy = attachments.toList()
        if (viewingProjId != null) {
            if (copy.isEmpty()) projectOverviewAttachments.remove(viewingProjId) else projectOverviewAttachments[viewingProjId] = copy
            return
        }
        val id = sessionId ?: return
        val idx = sessions.indexOfFirst { it.id == id }
        if (idx >= 0) {
            sessions[idx] = sessions[idx].copy(stagedAttachments = copy)
            ChatPersistence.scheduleSave()
        }
    }

    internal fun isRemoteBackedOffline(effectiveProvider: String, allowDirectApi: Boolean = true): Boolean {
        if (MiloRemoteClient.isConnected) return false
        val ctx = appContext
        if (allowDirectApi && ctx != null && MobileDirectApiClient.hasProviderKey(ctx, effectiveProvider)) {
            return false
        }
        return loadedWorkspaceServerId != null || ctx != null || MiloRemoteClient.getSavedPairedHosts().isNotEmpty()
    }

    private fun restoreSessionDraftIfEmpty(
        sessionId: String,
        failedText: String,
        failedAttachments: List<ComposerAttachment>,
    ) {
        val si = sessions.indexOfFirst { it.id == sessionId }
        if (si < 0) return
        val cur = sessions[si]
        val nextDraft = if (cur.draftText.isBlank()) failedText else cur.draftText
        val nextAtts = if (failedAttachments.isEmpty()) {
            cur.stagedAttachments
        } else {
            val existingIds = cur.stagedAttachments.map { it.id }.toSet()
            cur.stagedAttachments + failedAttachments.filter { it.id !in existingIds }
        }
        sessions[si] = cur.copy(draftText = nextDraft, stagedAttachments = nextAtts)
    }

    fun startNewChatInProject(
        projectId: String,
        firstMessageText: String,
        attachments: List<ComposerAttachment> = emptyList(),
    ): ChatSession? {
        val trimmed = firstMessageText.trim()
        val resolvedAttachments = resolveStagedAttachments(attachments)
        if (trimmed.isEmpty() && resolvedAttachments.isEmpty()) return null
        if (hasFailedAttachments(resolvedAttachments)) {
            lastToastMessage = "有附件上传失败，请点击重试或移除后再发送"
            notifyChanged(persistChat = false, persistBot = false)
            return null
        }
        if (hasUploadingAttachments(resolvedAttachments)) {
            lastToastMessage = "附件正在上传中，请等待上传完成后再发送"
            notifyChanged(persistChat = false, persistBot = false)
            return null
        }
        if (isRemoteBackedOffline(defaultProviderName, allowDirectApi = true)) {
            lastToastMessage = L(
                "未连接电脑，未发送，已保留内容和附件，请重新连接",
                "Not connected; not sent — draft and attachments preserved",
            )
            notifyChanged(persistChat = false, persistBot = false)
            return null
        }
        projectOverviewDrafts.remove(projectId)
        projectOverviewAttachments.remove(projectId)
        createSession(projectId = projectId)
        sendChatMessage(trimmed, resolvedAttachments)
        return activeSession()
    }

    fun createSession(projectId: String?, title: String? = null): ChatSession {
        val project = projects.firstOrNull { it.id == projectId }
        val sessionId = nextUid("sess")
        val customTrimmed = title?.trim()?.takeIf { it.isNotEmpty() }
        val isExplicitCustomTitle = customTrimmed != null && customTrimmed != "新对话"
        val resolvedTitle = customTrimmed ?: if (project != null) "${project.name} 新会话" else "新对话"
        val finalEffort = coerceEffortForModel(defaultProviderName, defaultModelName, defaultReasoningEffort)
        val finalFast = defaultFastMode && (modelOptionFor(defaultProviderName, defaultModelName)?.supportsFastMode == true)
        val session = ChatSession(
            id = sessionId,
            title = resolvedTitle,
            projectId = project?.id,
            groupLabel = project?.name ?: "今天",
            modelName = defaultModelName,
            updatedAt = "刚刚",
            updatedAtMs = System.currentTimeMillis(),
            messages = mutableListOf(),
            providerName = defaultProviderName,
            reasoningEffort = finalEffort,
            permission = defaultModelPermission,
            fastMode = finalFast,
            planMode = defaultPlanMode,
            multiAgentMode = defaultMultiAgentMode,
            hasCustomTitle = isExplicitCustomTitle,
        )
        sessions.add(0, session)
        activeSessionId = sessionId
        if (project == null) {
            lastStandaloneSessionId = sessionId
            returnToProjectsHubOnBack = false
        }
        lastExitWasBack = false
        sessionEntryScrollSeq += 1
        currentViewingProjectId = null
        chatSubPage = ChatSubPage.CHAT
        settingsRoute = SettingsRoute.ROOT
        val keepProjectsHostDock = project != null && (
            activeDockId == "dock_feat_projects" ||
                activeDockId == "dock_${project.id}" ||
                (activeDockId == CORE_PANEL_ID && previewFeatureTile?.targetId == "feat_projects")
            )
        if (!keepProjectsHostDock) {
            clearPanelFeaturePreview()
            activeDockId = CORE_CHAT_ID
        }
        clearBotOverlayState()
        notifyChanged()
        return session
    }

    fun formatTokenCount(tokens: Int): String = when {
        tokens >= 1_000_000 -> {
            val tenths = (tokens / 100_000) % 10
            if (tenths == 0) "${tokens / 1_000_000}M" else String.format(Locale.US, "%d.%dM", tokens / 1_000_000, tenths)
        }
        tokens >= 10_000 -> "${tokens / 1000}K"
        tokens >= 1_000 -> {
            val tenths = (tokens / 100) % 10
            if (tenths == 0) "${tokens / 1000}K" else "${tokens / 1000}.${tenths}K"
        }
        else -> "$tokens"
    }

    fun contextWindowForModel(modelName: String): Int =
        contextWindowForModel("", modelName)

    fun contextWindowForModel(providerName: String, modelName: String): Int {
        val exact = if (providerName.isNotBlank()) {
            modelOptionFor(providerName, modelName)
        } else {
            modelCatalog.firstOrNull {
                it.name.equals(modelName, ignoreCase = true) ||
                    it.slug?.equals(modelName, ignoreCase = true) == true
            }
        }
        return exact?.contextWindowTokens ?: 200_000
    }

    fun computeActiveContextBreakdown(
        draftText: String = "",
        stagedAttachmentCount: Int = 0,
        targetSessionId: String? = null,
    ): ContextWindowBreakdown {
        val projectId = if (targetSessionId == null) viewingProjectId else null
        if (projectId != null) {
            val maxTokens = contextWindowForModel(defaultProviderName, defaultModelName)
            val systemAndProjectTokens = 14_400
            val attCount = if (stagedAttachmentCount > 0) stagedAttachmentCount else projectOverviewAttachments[projectId]?.size ?: 0
            val textTokens = if (draftText.isBlank()) 0 else (draftText.trim().length * 2).coerceAtLeast(4)
            val draftTokens = textTokens + attCount * 1_200
            val usedTokens = (systemAndProjectTokens + draftTokens).coerceAtMost(maxTokens)
            return ContextWindowBreakdown(
                systemAndProjectTokens = systemAndProjectTokens,
                historyTokens = 0,
                draftTokens = draftTokens,
                usedTokens = usedTokens,
                maxTokens = maxTokens,
            )
        }
        val target = targetSessionId?.let { id -> sessions.firstOrNull { it.id == id } } ?: activeSession()
        return computeContextBreakdown(target, draftText, stagedAttachmentCount)
    }

    fun computeContextBreakdown(
        session: ChatSession = activeSession(),
        draftText: String = "",
        stagedAttachmentCount: Int = session.stagedAttachments.size,
    ): ContextWindowBreakdown {
        val maxTokens = contextWindowForModel(session.providerName, session.modelName)
        val project = projects.firstOrNull { it.id == session.projectId }
        val systemAndProjectTokens = if (project != null) 14_400 else 2_600
        val subagentOverhead = subagentsForParent(session.id).size * 850
        val rawHistory = session.messages.sumOf { msg ->
            msg.text.length * 6 +
                (msg.codeSnippet?.length ?: 0) * 8 +
                msg.attachments.size * 1_200 +
                1_650
        } + subagentOverhead
        val minHistory = if (session.messages.isEmpty()) 0 else 600
        val historyTokens = (rawHistory - session.compactedTokensSaved).coerceAtLeast(minHistory)
        val textTokens = if (draftText.isBlank()) 0 else (draftText.trim().length * 2).coerceAtLeast(4)
        val draftTokens = textTokens + stagedAttachmentCount.coerceAtLeast(0) * 1_200
        val usedTokens = (systemAndProjectTokens + historyTokens + draftTokens).coerceAtMost(maxTokens)
        return ContextWindowBreakdown(
            systemAndProjectTokens = systemAndProjectTokens,
            historyTokens = historyTokens,
            draftTokens = draftTokens,
            usedTokens = usedTokens,
            maxTokens = maxTokens,
        )
    }

    fun compactActiveSessionContext(sessionId: String = activeSessionId): Int {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return 0
        val session = sessions[idx]
        if (session.isLocked) return 0
        if (session.messages.isEmpty()) return 0
        val before = computeContextBreakdown(session)
        val targetHistory = (before.historyTokens * 0.35f).toInt().coerceAtLeast(600)
        val deltaSaved = (before.historyTokens - targetHistory).coerceAtLeast(0)
        if (deltaSaved <= 0) return 0
        sessions[idx] = session.copy(compactedTokensSaved = session.compactedTokensSaved + deltaSaved)
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "chat.compact",
                JSONObject().apply { put("sessionId", sessionId) },
            )
        }
        notifyChanged()
        return deltaSaved
    }

    fun clearSessionMessages(sessionId: String = activeSessionId): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val session = sessions[idx]
        if (session.isLocked || session.isArchived) return false
        val removedChildren = sessions.filter { it.parentSessionId == sessionId && !it.isLocked }
        if (session.messages.isEmpty() && removedChildren.isEmpty() && session.queuedPrompts.isEmpty() && !session.isRunning) return false
        session.messages.clear()
        sessions[idx] = session.copy(
            compactedTokensSaved = 0,
            activeMessageId = null,
            providerSessionId = null,
            queuedPrompts = emptyList(),
            updatedAt = "刚刚",
            updatedAtMs = System.currentTimeMillis(),
            isRunning = false,
            hasUnreadCompletion = false,
            renderRevision = session.renderRevision + 1,
        )
        sessions.removeAll { it.parentSessionId == sessionId && !it.isLocked }
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "chat.clear",
                JSONObject().apply { put("sessionId", sessionId) },
            )
            removedChildren.forEach { child ->
                MiloRemoteClient.fireRPC("session.delete", JSONObject().put("sessionId", child.id))
            }
        }
        notifyChanged()
        return true
    }

    fun matchSlashCommands(rawInput: String): List<SlashCommandId> {
        val trimmedStart = rawInput.trimStart()
        if (!trimmedStart.startsWith("/")) return emptyList()
        val afterSlash = trimmedStart.substring(1)
        if (afterSlash.contains(' ') || afterSlash.contains('\n')) return emptyList()
        if (afterSlash.isEmpty()) return SlashCommandId.entries
        val q = afterSlash
        return SlashCommandId.entries.mapNotNull { cmd ->
            val name = cmd.command.substring(1)
            val prefixBonus = if (
                name.startsWith(q, ignoreCase = true) ||
                cmd.title.startsWith(q, ignoreCase = true)
            ) {
                10_000
            } else {
                0
            }
            val fuzzy = NativePhysicsEngine.fuzzyScore(q, "$name ${cmd.title} ${cmd.keywords}")
            if (prefixBonus > 0 || fuzzy > 0) {
                cmd to (prefixBonus + fuzzy.coerceAtLeast(0))
            } else {
                null
            }
        }.sortedByDescending { it.second }.map { it.first }
    }

    fun executeSlashCommand(
        rawInput: String,
        targetSessionId: String? = null,
        viewingProjectOverride: String? = viewingProjectId,
        attachments: List<ComposerAttachment> = emptyList(),
    ): SlashCommandOutcome? {
        val trimmed = rawInput.trim()
        if (!trimmed.startsWith("/")) return null
        val breakIdx = trimmed.indexOfFirst { it == ' ' || it == '\n' }
        val token = (if (breakIdx < 0) trimmed else trimmed.substring(0, breakIdx)).lowercase()
        val argText = if (breakIdx < 0) "" else trimmed.substring(breakIdx + 1).trim()
        val cmd = SlashCommandId.entries.firstOrNull { it.command == token } ?: return null

        return when (cmd) {
            SlashCommandId.PLAN -> {
                if (argText.isNotEmpty() || attachments.isNotEmpty()) {
                    setSessionPlanMode(true, targetSessionId)
                    if (viewingProjectOverride != null) {
                        startNewChatInProject(viewingProjectOverride, argText, attachments)
                    } else {
                        if (targetSessionId != null && activeSessionId != targetSessionId) {
                            selectSession(targetSessionId)
                        }
                        sendChatMessage(argText, attachments)
                    }
                    SlashCommandOutcome(cmd)
                } else {
                    val next = toggleSessionPlanMode(targetSessionId)
                    SlashCommandOutcome(cmd, feedback = if (next) "已开启计划模式" else "已关闭计划模式")
                }
            }
            SlashCommandId.AGENTS -> {
                if (argText.isNotEmpty() || attachments.isNotEmpty()) {
                    setSessionMultiAgentMode(true, targetSessionId)
                    if (viewingProjectOverride != null) {
                        startNewChatInProject(viewingProjectOverride, argText, attachments)
                    } else {
                        if (targetSessionId != null && activeSessionId != targetSessionId) {
                            selectSession(targetSessionId)
                        }
                        sendChatMessage(argText, attachments)
                    }
                    SlashCommandOutcome(cmd)
                } else {
                    val next = toggleSessionMultiAgentMode(targetSessionId)
                    SlashCommandOutcome(cmd, feedback = if (next) "已开启多 Agent 协同模式" else "已关闭多 Agent 协同模式")
                }
            }
            SlashCommandId.COMPACT -> {
                if (viewingProjectOverride != null) {
                    return SlashCommandOutcome(cmd, feedback = "当前对话暂无可压缩上下文")
                }
                val targetId = targetSessionId ?: activeSessionId
                if (sessions.firstOrNull { it.id == targetId }?.isLocked == true) {
                    return SlashCommandOutcome(cmd, feedback = "该聊天已锁定，请先解锁")
                }
                val saved = compactActiveSessionContext(targetId)
                val msg = if (saved > 0) {
                    "已压缩上下文，释放 ${formatTokenCount(saved)} Tokens"
                } else {
                    "当前对话暂无可压缩上下文"
                }
                SlashCommandOutcome(cmd, feedback = msg)
            }
            SlashCommandId.NEW -> {
                val projId = viewingProjectOverride ?: targetSessionId?.let { id ->
                    sessions.firstOrNull { it.id == id }?.projectId
                }
                if (projId != null) {
                    createSession(projectId = projId)
                } else {
                    openOrReuseBlankStandaloneSession()
                }
                if (argText.isNotEmpty() || attachments.isNotEmpty()) {
                    sendChatMessage(argText, attachments)
                }
                SlashCommandOutcome(cmd, feedback = if (argText.isEmpty() && attachments.isEmpty()) "已开启新对话" else null)
            }
            SlashCommandId.MODEL -> {
                if (argText.isEmpty()) {
                    return SlashCommandOutcome(cmd, openModelSheet = true)
                }
                val matched = modelCatalog.filter { isProviderEnabled(it.provider) }.mapNotNull { opt ->
                    val score = NativePhysicsEngine.fuzzyScore(argText, "${opt.provider} ${opt.name}")
                    if (score > 0) opt to score else null
                }.maxByOrNull { it.second }?.first
                if (matched != null) {
                    val cur = currentSessionModelConfig(targetSessionId)
                    setActiveSessionModelConfig(
                        providerName = matched.provider,
                        modelName = matched.name,
                        effort = cur.reasoningEffort,
                        permission = cur.permission,
                        targetSessionId = targetSessionId,
                        fastMode = cur.fastMode,
                        planMode = cur.planMode,
                        multiAgentMode = cur.multiAgentMode,
                    )
                    SlashCommandOutcome(cmd, feedback = "已切换至 ${matched.name}")
                } else {
                    SlashCommandOutcome(cmd, openModelSheet = true)
                }
            }
            SlashCommandId.FAST -> {
                val cur = currentSessionModelConfig(targetSessionId)
                val opt = modelOptionFor(cur.providerName, cur.modelName)
                if (opt?.supportsFastMode != true) {
                    return SlashCommandOutcome(cmd, feedback = "${cur.modelName} 暂不支持 Fast 模式")
                }
                val nextFast = if (argText.isNotEmpty() || attachments.isNotEmpty()) true else !cur.fastMode
                setActiveSessionModelConfig(
                    providerName = cur.providerName,
                    modelName = cur.modelName,
                    effort = cur.reasoningEffort,
                    permission = cur.permission,
                    targetSessionId = targetSessionId,
                    fastMode = nextFast,
                    planMode = cur.planMode,
                    multiAgentMode = cur.multiAgentMode,
                )
                if (argText.isNotEmpty() || attachments.isNotEmpty()) {
                    if (viewingProjectOverride != null) {
                        startNewChatInProject(viewingProjectOverride, argText, attachments)
                    } else {
                        if (targetSessionId != null && activeSessionId != targetSessionId) selectSession(targetSessionId)
                        sendChatMessage(argText, attachments)
                    }
                    SlashCommandOutcome(cmd)
                } else {
                    SlashCommandOutcome(cmd, feedback = if (nextFast) "已开启 Fast 模式" else "已关闭 Fast 模式")
                }
            }
            SlashCommandId.SCHEDULE -> {
                if (argText.isEmpty()) {
                    return SlashCommandOutcome(cmd, openScheduleDialog = true)
                }
                val schedulePrompt = if (argText.contains("定时")) argText else "创建定时任务：$argText"
                if (viewingProjectOverride != null) {
                    startNewChatInProject(viewingProjectOverride, schedulePrompt, attachments)
                } else {
                    if (targetSessionId != null && activeSessionId != targetSessionId) {
                        selectSession(targetSessionId)
                    }
                    sendChatMessage(schedulePrompt, attachments)
                }
                SlashCommandOutcome(cmd)
            }
            SlashCommandId.FORK -> {
                if (viewingProjectOverride != null) {
                    createSession(projectId = viewingProjectOverride)
                    if (argText.isNotEmpty() || attachments.isNotEmpty()) {
                        sendChatMessage(argText, attachments)
                        return SlashCommandOutcome(cmd)
                    }
                    return SlashCommandOutcome(cmd, feedback = "已新建项目对话")
                }
                val src = targetSessionId?.let { id -> sessions.firstOrNull { it.id == id } } ?: activeSession()
                if (src.messages.isEmpty()) {
                    return SlashCommandOutcome(cmd, feedback = "当前对话尚无消息可分叉")
                }
                forkSessionFromMessage(src.id, src.messages.lastOrNull()?.id, src.projectId)
                if (argText.isNotEmpty() || attachments.isNotEmpty()) {
                    sendChatMessage(argText, attachments)
                    SlashCommandOutcome(cmd)
                } else {
                    SlashCommandOutcome(cmd, feedback = "已分叉当前对话")
                }
            }
            SlashCommandId.CLEAR -> {
                if (viewingProjectOverride != null) {
                    return SlashCommandOutcome(cmd, feedback = "当前无历史消息")
                }
                val targetId = targetSessionId ?: activeSessionId
                if (sessions.firstOrNull { it.id == targetId }?.isLocked == true) {
                    return SlashCommandOutcome(cmd, feedback = "该聊天已锁定，请先解锁后再清空")
                }
                val cleared = clearSessionMessages(targetId)
                SlashCommandOutcome(cmd, feedback = if (cleared) "已清空当前对话" else "当前对话已为空")
            }
        }
    }

    fun forkSessionFromMessage(
        sourceSessionId: String,
        upToMessageId: String?,
        targetProjectId: String?,
    ): ChatSession {
        val source = sessions.firstOrNull { it.id == sourceSessionId } ?: activeSession()
        val cutIndex = if (upToMessageId == null) {
            source.messages.lastIndex
        } else {
            source.messages.indexOfFirst { it.id == upToMessageId }.let {
                if (it >= 0) it else source.messages.lastIndex
            }
        }
        val slicedMessages = if (cutIndex >= 0) {
            source.messages.subList(0, cutIndex + 1).mapIndexed { index, msg ->
                msg.copy(id = nextUid("msg_f_$index"))
            }.toMutableList()
        } else {
            mutableListOf()
        }
        val sourceProjName = projects.firstOrNull { it.id == source.projectId }?.name
        val targetProject = projects.firstOrNull { it.id == targetProjectId }

        val baseTitle = source.title.removeSuffix(" · 分叉").trim()
        val shortTitle = if (baseTitle.length > 15) baseTitle.take(15) + "…" else baseTitle
        val forked = ChatSession(
            id = nextUid("sess_fork"),
            title = "$shortTitle · 分叉",
            projectId = targetProject?.id,
            groupLabel = targetProject?.name ?: "今天",
            modelName = source.modelName,
            updatedAt = "刚刚",
            updatedAtMs = System.currentTimeMillis(),
            messages = slicedMessages,
            providerName = source.providerName,
            reasoningEffort = source.reasoningEffort,
            permission = source.permission,
            fastMode = source.fastMode,
            planMode = source.planMode,
            multiAgentMode = source.multiAgentMode,
            forkedFromLabel = "分叉自 ${sourceProjName ?: "独立会话"}",
            compactedTokensSaved = 0,
            hasCustomTitle = true,
        )
        sessions.add(0, forked)
        activeSessionId = forked.id
        if (targetProject == null) {
            lastStandaloneSessionId = forked.id
            returnToProjectsHubOnBack = false
        }
        lastExitWasBack = false
        sessionEntryScrollSeq += 1
        currentViewingProjectId = null
        chatSubPage = ChatSubPage.CHAT
        activeDockId = CORE_CHAT_ID
        clearBotOverlayState()
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("session.upsert", MiloWireCodec.encodeSession(forked))
        }
        notifyChanged()
        return forked
    }

    fun forkSessionToNewProject(
        sourceSessionId: String,
        upToMessageId: String?,
        newProjectName: String,
        subtitle: String = "由会话分叉创建",
    ): Pair<ProjectItem, ChatSession> {
        val project = addProjectRecord(newProjectName, subtitle)
        val forked = forkSessionFromMessage(
            sourceSessionId = sourceSessionId,
            upToMessageId = upToMessageId,
            targetProjectId = project.id,
        )
        return project to forked
    }

    private fun bubbleSessionToTop(sessionId: String) {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx <= 0) return
        val target = sessions[idx]
        if (target.parentSessionId != null) return
        val children = sessions.filter { it.parentSessionId == sessionId }
        sessions.removeAll { it.id == sessionId || it.parentSessionId == sessionId }
        sessions.add(0, target)
        if (children.isNotEmpty()) {
            sessions.addAll(1, children)
        }
    }

    private fun resolveActiveEngineForSession(session: ChatSession): Pair<String, String> {
        if (isProviderEnabled(session.providerName)) {
            return session.providerName to session.modelName
        }
        val fallbackProv = providerSubscriptions.firstOrNull { it.isEnabled }?.provider ?: session.providerName
        val fallbackModel = modelCatalog.firstOrNull { it.provider == fallbackProv }?.name ?: session.modelName
        return fallbackProv to fallbackModel
    }

    private fun needsRemoteUpload(attachments: List<ComposerAttachment>): Boolean =
        attachments.any { att ->
            if (!att.remotePath.isNullOrBlank()) return@any false
            val u = att.uriString?.trim().orEmpty()
            (u.startsWith("content://") || u.startsWith("file://") || u.startsWith("/")) &&
                !u.startsWith("/v1/attachments/") &&
                !u.contains("/.milo/uploads/")
        }

    private data class UploadedAttachmentsBatch(
        val localAtts: List<ComposerAttachment>,
        val wireAtts: List<ComposerAttachment>,
        val failedNames: List<String>,
    )

    private data class AttachmentUploadSnapshot(
        val status: AttachmentUploadStatus,
        val progress: Float = 0f,
        val uploadedBytes: Long = 0L,
        val error: String? = null,
        val uploadId: String? = null,
        val remotePath: String? = null,
        val daemonLocalPath: String? = null,
        val sizeBytes: Long? = null,
        val mimeType: String? = null,
    )

    private val preUploadExecutor = Executors.newFixedThreadPool(2)
    private val preUploadStates = ConcurrentHashMap<String, AttachmentUploadSnapshot>()
    private val uploadAttempts = UploadAttempts()
    private val uploadStateListeners = CopyOnWriteArrayList<() -> Unit>()

    fun subscribeUploadState(listener: () -> Unit): () -> Unit {
        uploadStateListeners.add(listener)
        return { uploadStateListeners.remove(listener) }
    }

    private fun notifyUploadStateChanged() {
        postToMain {
            uploadStateListeners.forEach { runCatching { it() } }
        }
    }

    fun resolveStagedAttachment(att: ComposerAttachment): ComposerAttachment {
        val snap = preUploadStates[att.id] ?: return att
        return att.copy(
            remotePath = snap.remotePath ?: att.remotePath,
            sizeBytes = snap.sizeBytes ?: att.sizeBytes,
            mimeType = snap.mimeType?.takeIf { it.isNotBlank() } ?: att.mimeType,
            uploadStatus = snap.status,
            uploadProgress = snap.progress,
            uploadedBytes = snap.uploadedBytes,
            uploadError = snap.error,
            uploadId = snap.uploadId,
        )
    }

    fun resolveStagedAttachments(list: List<ComposerAttachment>): List<ComposerAttachment> =
        if (list.isEmpty()) emptyList() else list.map { resolveStagedAttachment(it) }

    fun hasUploadingAttachments(list: List<ComposerAttachment>): Boolean =
        list.any {
            val st = resolveStagedAttachment(it).uploadStatus
            st == AttachmentUploadStatus.PREPARING || st == AttachmentUploadStatus.UPLOADING
        }

    fun hasFailedAttachments(list: List<ComposerAttachment>): Boolean =
        list.any { resolveStagedAttachment(it).uploadStatus == AttachmentUploadStatus.FAILED }

    fun toWireAttachment(att: ComposerAttachment): ComposerAttachment {
        val snap = preUploadStates[att.id]
        val daemonPath = snap?.daemonLocalPath?.takeIf { it.isNotBlank() }
        val remote = snap?.remotePath?.takeIf { it.isNotBlank() } ?: att.remotePath
        return att.copy(
            uriString = daemonPath ?: att.uriString,
            remotePath = remote,
            sizeBytes = snap?.sizeBytes ?: att.sizeBytes,
            mimeType = snap?.mimeType?.takeIf { it.isNotBlank() } ?: att.mimeType,
            uploadStatus = AttachmentUploadStatus.IDLE,
            uploadProgress = 0f,
            uploadedBytes = 0L,
            uploadError = null,
            uploadId = null,
        )
    }

    fun startAttachmentPreUpload(att: ComposerAttachment, forceRetry: Boolean = false) {
        val existing = preUploadStates[att.id]
        if (!forceRetry && existing != null &&
            (existing.status == AttachmentUploadStatus.UPLOADING || existing.status == AttachmentUploadStatus.UPLOADED)
        ) {
            return
        }
        if (forceRetry) cancelAttachmentPreUpload(att.id)
        val size = att.sizeBytes ?: 0L
        if (size > 512L * 1024L * 1024L) {
            preUploadStates[att.id] = AttachmentUploadSnapshot(
                status = AttachmentUploadStatus.FAILED,
                error = "文件超过 512 MB 大小上限",
                sizeBytes = size,
            )
            lastToastMessage = "附件「${att.name}」超过 512 MB 上限"
            notifyUploadStateChanged()
            notifyChanged()
            return
        }
        if (att.isUploadedToDaemon) {
            preUploadStates[att.id] = AttachmentUploadSnapshot(
                status = AttachmentUploadStatus.UPLOADED,
                progress = 1f,
                uploadedBytes = size,
                remotePath = att.remotePath ?: att.uriString,
                sizeBytes = att.sizeBytes,
                mimeType = att.mimeType,
            )
            notifyUploadStateChanged()
            return
        }
        if (!MiloRemoteClient.isConnected) {
            // Offline / direct mobile API mode: no daemon to pre-upload to, validate local readiness only.
            if (size > 20L * 1024L * 1024L) {
                lastToastMessage = "未连接宿主机：手机直连模式单文件建议不超过 20 MB"
                notifyChanged()
            }
            preUploadStates.remove(att.id)
            notifyUploadStateChanged()
            return
        }
        val ctx = appContext ?: return
        val rawUri = att.uriString?.trim().orEmpty()
        if (rawUri.isEmpty()) return

        // A content URI may be edited in place without changing size. Only reuse
        // an upload for the same staged attachment, never a new picker selection.
        val cancelFlag = uploadAttempts.start(att.id)
        val uploadId = "up_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().replace("-", "").take(12)}"
        preUploadStates[att.id] = AttachmentUploadSnapshot(
            status = AttachmentUploadStatus.UPLOADING,
            progress = 0.02f,
            uploadedBytes = 0L,
            uploadId = uploadId,
            sizeBytes = att.sizeBytes,
            mimeType = att.mimeType,
        )
        notifyUploadStateChanged()

        preUploadExecutor.execute {
            val outcome = MiloRemoteClient.uploadAttachmentWithProgress(
                context = ctx,
                att = att,
                uploadId = uploadId,
                cancelFlag = cancelFlag,
            ) { sent, total ->
                if (cancelFlag.get()) return@uploadAttachmentWithProgress
                postToMain {
                    if (!uploadAttempts.isCurrent(att.id, cancelFlag)) return@postToMain
                    val current = preUploadStates[att.id] ?: return@postToMain
                    preUploadStates[att.id] = current.copy(
                        progress = if (total > 0L) (sent.toFloat() / total).coerceIn(0.02f, 0.99f) else 0f,
                        uploadedBytes = sent,
                        sizeBytes = total.takeIf { it > 0L },
                    )
                    notifyUploadStateChanged()
                }
            }
            postToMain {
                if (!uploadAttempts.finish(att.id, cancelFlag)) return@postToMain
                when (outcome) {
                    is MiloRemoteClient.UploadAttachmentOutcome.Success -> {
                        val info = outcome.info
                        preUploadStates[att.id] = AttachmentUploadSnapshot(
                            status = AttachmentUploadStatus.UPLOADED,
                            progress = 1f,
                            uploadedBytes = info.sizeBytes,
                            uploadId = uploadId,
                            remotePath = info.downloadPath.ifBlank { "/v1/attachments/${info.fileName}" },
                            daemonLocalPath = info.localPath,
                            sizeBytes = info.sizeBytes.takeIf { it > 0L } ?: att.sizeBytes,
                            mimeType = info.mimeType.ifBlank { att.mimeType },
                        )
                    }
                    is MiloRemoteClient.UploadAttachmentOutcome.Cancelled -> preUploadStates.remove(att.id)
                    is MiloRemoteClient.UploadAttachmentOutcome.Failure -> {
                        preUploadStates[att.id] = AttachmentUploadSnapshot(
                            status = AttachmentUploadStatus.FAILED,
                            error = outcome.reason,
                            uploadId = uploadId,
                            sizeBytes = att.sizeBytes,
                            mimeType = att.mimeType,
                        )
                        lastToastMessage = "附件「${att.name}」上传失败：${outcome.reason}"
                        notifyChanged()
                    }
                }
                notifyUploadStateChanged()
            }
        }
    }

    fun cancelAttachmentPreUpload(attachmentId: String) {
        uploadAttempts.cancel(attachmentId)
        val snap = preUploadStates.remove(attachmentId)
        if (snap?.status == AttachmentUploadStatus.UPLOADING && !snap.uploadId.isNullOrBlank()) {
            MiloRemoteClient.abortAttachmentUploadAsync(snap.uploadId)
        }
        notifyUploadStateChanged()
    }

    fun retryAttachmentPreUpload(att: ComposerAttachment) {
        startAttachmentPreUpload(att, forceRetry = true)
    }

    private fun uploadAttachmentsPreservingLocal(
        ctx: Context,
        attachments: List<ComposerAttachment>,
    ): UploadedAttachmentsBatch {
        val localList = ArrayList<ComposerAttachment>(attachments.size)
        val wireList = ArrayList<ComposerAttachment>(attachments.size)
        val failedNames = ArrayList<String>()
        for (rawAtt in attachments) {
            val att = resolveStagedAttachment(rawAtt)
            val snap = preUploadStates[att.id]
            if (snap?.status == AttachmentUploadStatus.UPLOADED && !snap.remotePath.isNullOrBlank()) {
                val localUpdated = att.copy(
                    remotePath = snap.remotePath,
                    sizeBytes = snap.sizeBytes ?: att.sizeBytes,
                    mimeType = snap.mimeType?.takeIf { it.isNotBlank() } ?: att.mimeType,
                    uploadStatus = AttachmentUploadStatus.IDLE,
                )
                val wireAtt = localUpdated.copy(uriString = snap.daemonLocalPath ?: localUpdated.uriString)
                localList.add(localUpdated)
                wireList.add(wireAtt)
                continue
            }
            val u = att.uriString?.trim().orEmpty()
            val shouldUpload = att.remotePath.isNullOrBlank() &&
                (u.startsWith("content://") || u.startsWith("file://") || u.startsWith("/")) &&
                !u.startsWith("/v1/attachments/") &&
                !u.contains("/.milo/uploads/")
            if (!shouldUpload) {
                localList.add(att)
                wireList.add(toWireAttachment(att))
                continue
            }
            val info = MiloRemoteClient.uploadAttachmentBlocking(ctx, att)
            if (info != null) {
                val localUpdated = att.copy(
                    remotePath = info.downloadPath.ifBlank { "/v1/attachments/${info.fileName}" },
                    sizeBytes = info.sizeBytes.takeIf { it > 0L } ?: att.sizeBytes,
                    mimeType = info.mimeType.ifBlank { att.mimeType },
                    uploadStatus = AttachmentUploadStatus.IDLE,
                )
                val wireAtt = localUpdated.copy(uriString = info.localPath)
                localList.add(localUpdated)
                wireList.add(wireAtt)
            } else {
                failedNames.add(att.name.ifBlank { "附件" })
                localList.add(att)
                wireList.add(att)
            }
        }
        return UploadedAttachmentsBatch(localList, wireList, failedNames)
    }

    private fun copyBotConversationWithWireAttachments(
        conv: BotConversation,
        bubbleId: String?,
        queueItemId: String?,
        wireAtts: List<ComposerAttachment>,
    ): BotConversation {
        fun replaceBubbles(src: List<BotChatBubble>): MutableList<BotChatBubble> =
            src.map { b -> if (bubbleId != null && b.id == bubbleId) b.copy(attachments = wireAtts) else b }.toMutableList()

        return conv.copy(
            messages = replaceBubbles(conv.messages),
            topics = conv.topics.map { t -> t.copy(messages = replaceBubbles(t.messages)) }.toMutableList(),
            sideChats = conv.sideChats.map { sc -> sc.copy(messages = replaceBubbles(sc.messages)) }.toMutableList(),
            queuedPrompts = conv.queuedPrompts.map { qp ->
                if (queueItemId != null && qp.id == queueItemId) qp.copy(attachments = wireAtts) else qp
            }.toMutableList(),
        )
    }

    private fun isReadableLocalAttachmentUri(uriString: String?): Boolean {
        val raw = uriString?.trim().orEmpty()
        if (raw.isEmpty() || raw.startsWith("/v1/attachments/") || raw.contains("/.milo/uploads/") ||
            raw.startsWith("http://") || raw.startsWith("https://")
        ) {
            return false
        }
        if (raw.startsWith("content://")) return true
        val parsed = runCatching { Uri.parse(raw) }.getOrNull()
        val path = when {
            parsed?.scheme == "file" && !parsed.path.isNullOrBlank() -> parsed.path!!
            raw.startsWith("/") -> raw
            else -> return false
        }
        val f = File(path)
        return f.exists() && f.isFile
    }

    private fun mergePreservedAttachments(
        incoming: List<ComposerAttachment>,
        existingById: Map<String, ComposerAttachment>,
    ): List<ComposerAttachment> {
        if (incoming.isEmpty()) return incoming
        return incoming.map { att ->
            var next = att
            val rawUri = next.uriString?.trim().orEmpty()
            if (next.remotePath.isNullOrBlank() &&
                (rawUri.contains("/v1/attachments/") || rawUri.contains("/.milo/uploads/"))
            ) {
                next = next.copy(remotePath = "/v1/attachments/${rawUri.substringAfterLast('/')}")
            }
            val prev = existingById[next.id]
            if (prev != null) {
                val keepPrevUri = !isReadableLocalAttachmentUri(next.uriString) && isReadableLocalAttachmentUri(prev.uriString)
                next = next.copy(
                    uriString = if (keepPrevUri) prev.uriString else next.uriString,
                    remotePath = next.remotePath ?: prev.remotePath,
                    mimeType = next.mimeType ?: prev.mimeType,
                    sizeBytes = next.sizeBytes ?: prev.sizeBytes,
                )
            }
            next
        }
    }

    private fun preservingBotConvAttachments(
        incoming: BotConversation,
        existing: BotConversation?,
    ): BotConversation {
        val byId = HashMap<String, ComposerAttachment>()
        if (existing != null) {
            existing.messages.forEach { b -> b.attachments.forEach { byId[it.id] = it } }
            existing.topics.forEach { t -> t.messages.forEach { b -> b.attachments.forEach { byId[it.id] = it } } }
            existing.sideChats.forEach { sc -> sc.messages.forEach { b -> b.attachments.forEach { byId[it.id] = it } } }
            existing.queuedPrompts.forEach { qp -> qp.attachments.forEach { byId[it.id] = it } }
        }
        fun mergeBubbles(src: List<BotChatBubble>): MutableList<BotChatBubble> =
            src.map { b ->
                if (b.attachments.isEmpty()) b else b.copy(attachments = mergePreservedAttachments(b.attachments, byId))
            }.toMutableList()

        return incoming.copy(
            messages = mergeBubbles(incoming.messages),
            topics = incoming.topics.map { t -> t.copy(messages = mergeBubbles(t.messages)) }.toMutableList(),
            sideChats = incoming.sideChats.map { sc -> sc.copy(messages = mergeBubbles(sc.messages)) }.toMutableList(),
            queuedPrompts = incoming.queuedPrompts.map { qp ->
                if (qp.attachments.isEmpty()) qp else qp.copy(attachments = mergePreservedAttachments(qp.attachments, byId))
            }.toMutableList(),
        )
    }

    internal fun upsertProcessStep(
        existing: List<BotProcessStep>,
        incoming: BotProcessStep,
    ): List<BotProcessStep> {
        if (incoming.uid.isNotEmpty()) {
            val idx = existing.indexOfFirst { it.uid == incoming.uid }
            if (idx >= 0) {
                val cur = existing[idx]
                val nextCmd = when {
                    incoming.command.isBlank() -> cur.command
                    cur.command.startsWith(incoming.command + " ") -> cur.command
                    else -> incoming.command
                }
                val merged = cur.copy(
                    title = incoming.title.ifBlank { cur.title },
                    command = nextCmd,
                    durationLabel = incoming.durationLabel.ifBlank { cur.durationLabel },
                    outputLog = incoming.outputLog.ifBlank { cur.outputLog },
                    isWarning = cur.isWarning || incoming.isWarning,
                    status = incoming.status.ifBlank { cur.status },
                    toolKind = if (incoming.toolKind.isNotBlank() && (incoming.toolKind != "tool" || cur.toolKind.isBlank())) incoming.toolKind else cur.toolKind,
                    toolName = incoming.toolName.ifBlank { cur.toolName },
                    target = incoming.target.ifBlank { cur.target },
                    argsSummary = if (incoming.argsSummary.isNotEmpty()) incoming.argsSummary else cur.argsSummary,
                    startedAtMs = if (cur.startedAtMs > 0L) cur.startedAtMs else incoming.startedAtMs,
                    durationMs = if (incoming.durationMs > 0L) incoming.durationMs else cur.durationMs,
                    afterTextOffset = cur.afterTextOffset ?: incoming.afterTextOffset,
                )
                return existing.toMutableList().apply { set(idx, merged) }
            }
        }
        return existing + incoming
    }

    fun sendChatMessage(
        text: String,
        attachments: List<ComposerAttachment> = emptyList(),
        overrideModelName: String? = null,
        behavior: String = "auto",
        targetSessionId: String? = null,
    ): Boolean {
        val trimmed = text.trim()
        val resolvedAttachments = resolveStagedAttachments(attachments)
        if (trimmed.isEmpty() && resolvedAttachments.isEmpty()) return false
        if (hasFailedAttachments(resolvedAttachments)) {
            lastToastMessage = "有附件上传失败，请点击重试或移除后再发送"
            notifyChanged()
            return false
        }
        if (hasUploadingAttachments(resolvedAttachments)) {
            lastToastMessage = "附件正在上传中，请等待上传完成后再发送"
            notifyChanged()
            return false
        }
        val cleanLocalAttachments = resolvedAttachments.map {
            it.copy(uploadStatus = AttachmentUploadStatus.IDLE, uploadProgress = 0f, uploadedBytes = 0L, uploadError = null, uploadId = null)
        }
        val wireReadyAttachments = resolvedAttachments.map { toWireAttachment(it) }
        val resolvedSessionId = targetSessionId ?: activeSessionId
        val idx = sessions.indexOfFirst { it.id == resolvedSessionId }
        if (idx < 0) return false
        val session = sessions[idx]
        if (session.isLocked || session.isArchived) {
            lastToastMessage = if (session.isArchived) {
                L("会话已归档，请先恢复后再发送", "Chat is archived; restore it before sending")
            } else {
                L("会话已锁定，请先解锁后再发送", "Chat is locked; unlock it before sending")
            }
            notifyChanged(persistChat = false, persistBot = false)
            return false
        }
        val wasAlreadyRunning = session.isRunning
        val effectiveBehavior = if (!wasAlreadyRunning) {
            if (behavior.equals("steer", ignoreCase = true)) "steer" else "interrupt"
        } else {
            when (behavior.lowercase(Locale.ROOT)) {
                "steer", "queue", "interrupt" -> behavior.lowercase(Locale.ROOT)
                else -> if (midTurnSendMode == MidTurnSendMode.STEER) "steer" else "queue"
            }
        }
        val parsedSchedule = if (trimmed.isNotEmpty() && session.parentSessionId == null) {
            parseScheduledTaskIntent(trimmed)
        } else {
            null
        }
        val (preResolvedProvider, _) = if (overrideModelName != null) {
            val opt = modelCatalog.firstOrNull { it.name == overrideModelName }
            (opt?.provider ?: session.providerName) to overrideModelName
        } else {
            resolveActiveEngineForSession(session)
        }
        if (parsedSchedule == null && !MiloRemoteClient.isConnected) {
            val blockMidTurnOffline = wasAlreadyRunning &&
                (effectiveBehavior == "queue" || effectiveBehavior == "steer") &&
                isRemoteBackedOffline(preResolvedProvider, allowDirectApi = false)
            val blockGeneralOffline = isRemoteBackedOffline(preResolvedProvider, allowDirectApi = true)
            if (blockMidTurnOffline || blockGeneralOffline) {
                lastToastMessage = L(
                    "未连接电脑，未发送，已保留内容和附件，请重新连接",
                    "Not connected; not sent — draft and attachments preserved",
                )
                notifyChanged(persistChat = false, persistBot = false)
                return false
            }
        }
        val userMsgId = nextUid("msg_u")

        if (wasAlreadyRunning && parsedSchedule == null && effectiveBehavior == "queue") {
            val queueItemId = nextUid("sqp")
            val nextQueued = session.queuedPrompts + BotQueuedPrompt(
                id = queueItemId,
                text = trimmed,
                createdAt = "刚刚",
                bubbleId = userMsgId,
                attachments = cleanLocalAttachments,
            )
            val queuedSess = session.copy(
                updatedAt = "进行中",
                draftText = "",
                stagedAttachments = emptyList(),
                queuedPrompts = nextQueued,
                renderRevision = session.renderRevision + 1,
            )
            val originHostSid = loadedWorkspaceServerId
            sessions[idx] = queuedSess
            if (MiloRemoteClient.isConnected) {
                val useMultiAgent = queuedSess.parentSessionId == null && queuedSess.multiAgentMode
                val dispatchQueueRpc: (ChatSession, List<ComposerAttachment>) -> Unit = { wireSess, finalAtts ->
                    MiloRemoteClient.callRPCOrderedAsync(
                        "chat.send",
                        JSONObject().apply {
                            put("sessionId", wireSess.id)
                            put("session", MiloWireCodec.encodeSession(wireSess))
                            put("text", trimmed)
                            put("mode", "queue")
                            put("behavior", "queue")
                            put("userMessageId", userMsgId)
                            put("assistantMessageId", "")
                            put("attachments", JSONArray().apply { finalAtts.forEach { put(MiloWireCodec.encodeAttachment(it)) } })
                            if (overrideModelName != null) put("overrideModelName", overrideModelName)
                            put("isolationMode", defaultWorkspaceIsolation.name)
                            put("forceMultiAgent", useMultiAgent)
                        },
                        timeoutMs = 15_000L,
                    ) { resp ->
                        if (originHostSid != loadedWorkspaceServerId) return@callRPCOrderedAsync
                        if (resp == null || !resp.optBoolean("ok", false)) {
                            val curSi = sessions.indexOfFirst { it.id == wireSess.id }
                            if (curSi >= 0) {
                                val nextSeq = if (MiloRemoteClient.isConnected) {
                                    sessions[curSi].messageSeq
                                } else {
                                    sessions[curSi].messageSeq + 1
                                }
                                sessions[curSi] = sessions[curSi].copy(
                                    queuedPrompts = sessions[curSi].queuedPrompts.filterNot { it.id == queueItemId },
                                    messageSeq = nextSeq,
                                    renderRevision = sessions[curSi].renderRevision + 1,
                                )
                                restoreSessionDraftIfEmpty(wireSess.id, trimmed, cleanLocalAttachments)
                            }
                            lastToastMessage = L(
                                "排队发送失败，已保留内容和附件，请重连后重试",
                                "Queue send failed; draft and attachments preserved",
                            )
                            notifyChanged()
                        }
                    }
                }
                val ctx = appContext
                if (ctx != null && needsRemoteUpload(cleanLocalAttachments)) {
                    Thread {
                        val batch = uploadAttachmentsPreservingLocal(ctx, cleanLocalAttachments)
                        postToMain {
                            if (originHostSid != loadedWorkspaceServerId) return@postToMain
                            val curSi = sessions.indexOfFirst { it.id == queuedSess.id }
                            if (curSi < 0) return@postToMain
                            if (batch.failedNames.isNotEmpty()) {
                                sessions[curSi] = sessions[curSi].copy(
                                    queuedPrompts = sessions[curSi].queuedPrompts.filterNot { it.id == queueItemId },
                                    renderRevision = sessions[curSi].renderRevision + 1,
                                )
                                restoreSessionDraftIfEmpty(queuedSess.id, trimmed, cleanLocalAttachments)
                                lastToastMessage = "附件上传失败：${batch.failedNames.joinToString("、")}"
                                notifyChanged()
                                return@postToMain
                            }
                            val qList = sessions[curSi].queuedPrompts.map { qp ->
                                if (qp.id == queueItemId) qp.copy(attachments = batch.localAtts) else qp
                            }
                            val updatedLocal = sessions[curSi].copy(
                                queuedPrompts = qList,
                                renderRevision = sessions[curSi].renderRevision + 1,
                            )
                            sessions[curSi] = updatedLocal
                            val wireSessToSend = updatedLocal.copy(
                                queuedPrompts = updatedLocal.queuedPrompts.map { qp ->
                                    if (qp.id == queueItemId) qp.copy(attachments = batch.wireAtts) else qp
                                },
                            )
                            notifyChanged()
                            dispatchQueueRpc(wireSessToSend, batch.wireAtts)
                        }
                    }.start()
                } else {
                    val wireSessToSend = queuedSess.copy(
                        queuedPrompts = queuedSess.queuedPrompts.map { qp ->
                            if (qp.id == queueItemId) qp.copy(attachments = wireReadyAttachments) else qp
                        },
                    )
                    dispatchQueueRpc(wireSessToSend, wireReadyAttachments)
                }
            }
            notifyChanged()
            return true
        }

        val originHostSid = loadedWorkspaceServerId
        if (wasAlreadyRunning && parsedSchedule == null && effectiveBehavior == "steer") {
            val lastAsstIdx = session.messages.indexOfLast { !it.isUser }
            if (lastAsstIdx >= 0 && lastAsstIdx == session.messages.lastIndex) {
                val prev = session.messages[lastAsstIdx]
                if (prev.text.isEmpty()) {
                    session.messages[lastAsstIdx] = prev.copy(text = "_（已根据新引导切换执行方向）_")
                } else if (!prev.text.contains("已接收实时引导")) {
                    session.messages[lastAsstIdx] = prev.copy(text = prev.text + "\n\n_（已接收实时引导，切换推进方向）_")
                }
            }
        }

        val isFirstUserMessage = session.messages.isEmpty()
        val recordedUserText = if (wasAlreadyRunning && parsedSchedule == null && effectiveBehavior == "steer" && trimmed.isNotEmpty()) {
            "[引导当前任务] $trimmed"
        } else {
            trimmed
        }
        session.messages.add(
            ChatMessage(
                id = userMsgId,
                isUser = true,
                text = recordedUserText,
                timestamp = "刚刚",
                attachments = cleanLocalAttachments,
            ),
        )
        val sendTimeMs = System.currentTimeMillis()
        var updatedSession = if (isFirstUserMessage && !session.hasCustomTitle) {
            val rawTitle = trimmed.ifEmpty {
                attachments.firstOrNull()?.name ?: "新对话"
            }
            val autoTitle = if (rawTitle.length > 18) rawTitle.take(18) + "…" else rawTitle
            session.copy(
                title = autoTitle,
                updatedAt = "刚刚",
                updatedAtMs = sendTimeMs,
                isRunning = wasAlreadyRunning && MiloRemoteClient.isConnected,
                hasUnreadCompletion = false,
                draftText = "",
                stagedAttachments = emptyList(),
                renderRevision = session.renderRevision + 1,
            )
        } else {
            session.copy(
                updatedAt = "刚刚",
                updatedAtMs = sendTimeMs,
                isRunning = wasAlreadyRunning && MiloRemoteClient.isConnected,
                hasUnreadCompletion = false,
                draftText = "",
                stagedAttachments = emptyList(),
                renderRevision = session.renderRevision + 1,
            )
        }
        if (updatedSession.parentSessionId != null && updatedSession.subagentStatus != SubAgentStatus.COMPLETED) {
            updatedSession = updatedSession.copy(
                subagentStatus = SubAgentStatus.COMPLETED,
                durationLabel = "已完成",
            )
        }
        sessions[idx] = updatedSession

        val updated = sessions[idx]
        val (effectiveProvider, effectiveModel) = if (overrideModelName != null) {
            val opt = modelCatalog.firstOrNull { it.name == overrideModelName }
            (opt?.provider ?: updated.providerName) to overrideModelName
        } else {
            resolveActiveEngineForSession(updated)
        }
        val effectiveEffort = coerceEffortForModel(effectiveProvider, effectiveModel, updated.reasoningEffort)
        val projectName = projects.firstOrNull { it.id == updated.projectId }?.name
        val useMultiAgent = parsedSchedule == null &&
            updated.parentSessionId == null &&
            updated.multiAgentMode

        if (parsedSchedule == null && MiloRemoteClient.isConnected) {
            val asstId = nextUid("msg_a")
            val effortLabel = formattedEffortLabel(effectiveProvider, effectiveModel, effectiveEffort)
            val placeholder = ChatMessage(
                id = asstId,
                isUser = false,
                text = "",
                timestamp = "刚刚",
                modelTag = formattedModelTag(effectiveProvider, effectiveModel, effectiveEffort),
                providerName = effectiveProvider,
                modelName = effectiveModel,
                effortLabel = effortLabel,
            )
            val liveIdx = sessions.indexOfFirst { it.id == updated.id }
            if (liveIdx >= 0) {
                sessions[liveIdx].messages.add(placeholder)
                val liveSess = sessions[liveIdx].copy(
                    modelName = effectiveModel,
                    providerName = effectiveProvider,
                    updatedAt = "进行中",
                    updatedAtMs = System.currentTimeMillis(),
                    isRunning = true,
                    activeMessageId = asstId,
                    renderRevision = sessions[liveIdx].renderRevision + 1,
                )
                sessions[liveIdx] = liveSess
                bubbleSessionToTop(liveSess.id)
                val rpcMode = if (wasAlreadyRunning) effectiveBehavior else "send"
                val dispatchChatRpc: (ChatSession, List<ComposerAttachment>) -> Unit = { wireSess, finalAtts ->
                    MiloRemoteClient.callRPCOrderedAsync(
                        "chat.send",
                        JSONObject().apply {
                            put("sessionId", wireSess.id)
                            put("session", MiloWireCodec.encodeSession(wireSess))
                            put("text", trimmed)
                            put("mode", rpcMode)
                            put("behavior", effectiveBehavior)
                            put("userMessageId", userMsgId)
                            put("assistantMessageId", asstId)
                            put("attachments", JSONArray().apply { finalAtts.forEach { put(MiloWireCodec.encodeAttachment(it)) } })
                            if (overrideModelName != null) put("overrideModelName", overrideModelName)
                            put("isolationMode", defaultWorkspaceIsolation.name)
                            put("forceMultiAgent", useMultiAgent)
                        },
                        timeoutMs = 15_000L,
                    ) { resp ->
                        if (originHostSid != loadedWorkspaceServerId) return@callRPCOrderedAsync
                        if (resp == null || !resp.optBoolean("ok", false)) {
                            val curSi = sessions.indexOfFirst { it.id == wireSess.id }
                            if (curSi >= 0) {
                                val msgs = sessions[curSi].messages
                                val ai = msgs.indexOfFirst { it.id == asstId }
                                if (ai >= 0 && msgs[ai].text.isBlank() && msgs[ai].processSteps.isEmpty()) {
                                    msgs.removeAt(ai)
                                }
                                val nextSeq = if (MiloRemoteClient.isConnected) {
                                    sessions[curSi].messageSeq
                                } else {
                                    sessions[curSi].messageSeq + 1
                                }
                                sessions[curSi] = sessions[curSi].copy(
                                    isRunning = false,
                                    activeMessageId = null,
                                    updatedAt = "发送失败",
                                    messageSeq = nextSeq,
                                    renderRevision = sessions[curSi].renderRevision + 1,
                                )
                                restoreSessionDraftIfEmpty(wireSess.id, trimmed, cleanLocalAttachments)
                            }
                            lastToastMessage = L(
                                "发送失败，已保留内容和附件，请重连后重试",
                                "Send failed; draft and attachments preserved",
                            )
                            notifyChanged()
                        }
                    }
                }
                val ctx = appContext
                if (ctx != null && needsRemoteUpload(cleanLocalAttachments)) {
                    Thread {
                        val batch = uploadAttachmentsPreservingLocal(ctx, cleanLocalAttachments)
                        postToMain {
                            if (originHostSid != loadedWorkspaceServerId) return@postToMain
                            val curSi = sessions.indexOfFirst { it.id == liveSess.id }
                            if (curSi < 0) return@postToMain
                            if (batch.failedNames.isNotEmpty()) {
                                val msgs = sessions[curSi].messages
                                val ai = msgs.indexOfFirst { it.id == asstId }
                                if (ai >= 0) {
                                    msgs[ai] = msgs[ai].copy(text = "⚠️ 附件上传失败（${batch.failedNames.joinToString("、")}），未发送到宿主机，请检查连接后重试。")
                                }
                                sessions[curSi] = sessions[curSi].copy(
                                    isRunning = false,
                                    activeMessageId = null,
                                    updatedAt = "上传失败",
                                    renderRevision = sessions[curSi].renderRevision + 1,
                                )
                                restoreSessionDraftIfEmpty(liveSess.id, trimmed, cleanLocalAttachments)
                                lastToastMessage = "附件上传失败：${batch.failedNames.joinToString("、")}"
                                notifyChanged()
                                return@postToMain
                            }
                            val msgs = sessions[curSi].messages
                            val ui = msgs.indexOfFirst { it.id == userMsgId }
                            if (ui >= 0) {
                                msgs[ui] = msgs[ui].copy(attachments = batch.localAtts)
                                sessions[curSi] = sessions[curSi].copy(renderRevision = sessions[curSi].renderRevision + 1)
                                notifyChanged()
                            }
                            val wireSessToSend = sessions[curSi].copy(
                                messages = sessions[curSi].messages.map { m ->
                                    if (m.id == userMsgId) m.copy(attachments = batch.wireAtts) else m
                                }.toMutableList(),
                            )
                            dispatchChatRpc(wireSessToSend, batch.wireAtts)
                        }
                    }.start()
                } else {
                    val wireSessToSend = liveSess.copy(
                        messages = liveSess.messages.map { m ->
                            if (m.id == userMsgId) m.copy(attachments = wireReadyAttachments) else m
                        }.toMutableList(),
                    )
                    dispatchChatRpc(wireSessToSend, wireReadyAttachments)
                }
            }
            notifyChanged()
            return true
        }

        if (parsedSchedule != null) {
            val createdTask = ScheduledTaskItem(
                id = nextUid("task"),
                sessionId = updated.id,
                title = parsedSchedule.title,
                prompt = trimmed,
                cadence = parsedSchedule.cadence,
                timeLabel = parsedSchedule.timeLabel,
                modelName = effectiveModel,
                isEnabled = true,
                nextRunLabel = nextRunLabelFor(parsedSchedule.cadence, parsedSchedule.timeLabel),
                lastRunLabel = null,
            )
            scheduledTasks.add(0, createdTask)
            if (MiloRemoteClient.isConnected) {
                // The daemon exposes schedule.upsert (there is no schedule.create).
                MiloRemoteClient.fireRPC("schedule.upsert", MiloWireCodec.encodeScheduledTask(createdTask))
            }
            val scopeLabel = if (projectName != null) "项目 `$projectName`" else "独立会话"
            val reply = ChatMessage(
                id = nextUid("msg_a"),
                isUser = false,
                text = """
                    ### 已创建定时任务「${createdTask.title}」

                    - **归属**：$scopeLabel
                    - **频率与时间**：${createdTask.cadence.label} · `${createdTask.timeLabel}`
                    - **下次触发**：${createdTask.nextRunLabel}（已自动归类至「定时任务」）
                """.trimIndent(),
                timestamp = "刚刚",
                modelTag = "$effectiveProvider · $effectiveModel · 定时任务",
                providerName = effectiveProvider,
                modelName = effectiveModel,
                effortLabel = effectiveEffort.labelForProvider(effectiveProvider),
            )
            val curIdx = sessions.indexOfFirst { it.id == updated.id }
            if (curIdx >= 0) {
                sessions[curIdx].messages.add(reply)
                sessions[curIdx] = sessions[curIdx].copy(
                    updatedAt = "刚刚",
                    updatedAtMs = System.currentTimeMillis(),
                    renderRevision = sessions[curIdx].renderRevision + 1,
                )
                bubbleSessionToTop(updated.id)
            }
            notifyChanged()
            return true
        }

        val realCtx = appContext
        if (realCtx != null) {
            val effortLabel = effectiveEffort.labelForProvider(effectiveProvider)
            if (MobileDirectApiClient.hasProviderKey(realCtx, effectiveProvider)) {
                val asstId = nextUid("msg_a")
                val placeholder = ChatMessage(
                    id = asstId,
                    isUser = false,
                    text = "",
                    timestamp = "刚刚",
                    modelTag = "$effectiveProvider · $effectiveModel · 移动端直连",
                    providerName = effectiveProvider,
                    modelName = effectiveModel,
                    effortLabel = effortLabel,
                )
                val liveIdx = sessions.indexOfFirst { it.id == updated.id }
                if (liveIdx >= 0) {
                    val historySnapshot = sessions[liveIdx].messages.map { m ->
                        (if (m.isUser) "user" else "assistant") to m.text
                    }
                    sessions[liveIdx].messages.add(placeholder)
                    sessions[liveIdx] = sessions[liveIdx].copy(
                        modelName = effectiveModel,
                        providerName = effectiveProvider,
                        updatedAt = "进行中",
                        updatedAtMs = System.currentTimeMillis(),
                        isRunning = true,
                        activeMessageId = asstId,
                    )
                    bubbleSessionToTop(updated.id)
                    val streamRun = beginDirectStream(updated.id)
                    notifyChanged()
                    Thread {
                        val systemPrompt = buildString {
                            append("You are Milo, a concise engineering assistant running in direct mobile mode.")
                            if (projectName != null) append(" Current project context: $projectName.")
                        }
                        val batcher = DirectStreamBatcher(flushDelayMs = 28L) { thinkDelta, textDelta ->
                            if (streamRun.cancelled) return@DirectStreamBatcher
                            val si = sessions.indexOfFirst { it.id == updated.id }
                            if (si >= 0 && sessions[si].isRunning && sessions[si].activeMessageId == asstId) {
                                val msgs = sessions[si].messages
                                val mi = if (msgs.lastOrNull()?.id == asstId) msgs.lastIndex else msgs.indexOfLast { it.id == asstId }
                                if (mi >= 0) {
                                    val curMsg = msgs[mi]
                                    val nextThink = if (thinkDelta.isNotEmpty()) {
                                        appendStreamingText("st:${updated.id}:$asstId", curMsg.thinkingText.orEmpty(), thinkDelta)
                                    } else {
                                        curMsg.thinkingText
                                    }
                                    val nextText = if (textDelta.isNotEmpty()) {
                                        appendStreamingText("sm:${updated.id}:$asstId", curMsg.text, textDelta)
                                    } else {
                                        curMsg.text
                                    }
                                    msgs[mi] = curMsg.copy(thinkingText = nextThink, text = nextText)
                                    sessions[si] = sessions[si].copy(
                                        updatedAtMs = System.currentTimeMillis(),
                                        renderRevision = sessions[si].renderRevision + 1,
                                    )
                                    lastStreamingSessionId = updated.id
                                    lastStreamingMessageId = asstId
                                    notifyStreamingChanged(chatDirty = true, botDirty = false)
                                }
                            }
                        }
                        val err = MobileDirectApiClient.streamChat(
                            context = realCtx,
                            provider = effectiveProvider,
                            model = effectiveModel,
                            systemPrompt = systemPrompt,
                            messages = historySnapshot,
                            lastTurnAttachments = attachments,
                            streamRun = streamRun,
                            onModelConnected = {
                                postToMain {
                                    if (streamRun.cancelled) return@postToMain
                                    dispatchTurnPhaseEvent(
                                        WireTurnPhaseEvent(
                                            targetType = "session",
                                            phase = "connected",
                                            sessionId = updated.id,
                                            messageId = asstId,
                                        ),
                                    )
                                }
                            },
                            onThinkingDelta = { thinkChunk -> batcher.appendThinking(thinkChunk) },
                            onChunk = { chunk -> batcher.appendText(chunk) },
                        )
                        batcher.flushNow()
                        postToMain {
                            if (chatStreams[updated.id] !== streamRun) return@postToMain
                            chatStreams.remove(updated.id)
                            clearStreamingTextBuffer("st:${updated.id}:$asstId")
                            clearStreamingTextBuffer("sm:${updated.id}:$asstId")
                            val si = sessions.indexOfFirst { it.id == updated.id }
                            if (si >= 0 && sessions[si].isRunning && sessions[si].activeMessageId == asstId) {
                                val msgs = sessions[si].messages
                                val mi = msgs.indexOfLast { it.id == asstId }
                                if (mi >= 0 && err != null) {
                                    msgs[mi] = msgs[mi].copy(text = directFailureText(msgs[mi].text, err))
                                }
                                val isViewedNow = isSessionActivelyViewed(updated.id)
                                sessions[si] = sessions[si].copy(
                                    updatedAt = "刚刚",
                                    updatedAtMs = System.currentTimeMillis(),
                                    isRunning = false,
                                    activeMessageId = null,
                                    hasUnreadCompletion = !isViewedNow,
                                )
                                notifyChanged()
                            }
                        }
                    }.start()
                }
            } else {
                val guide = ChatMessage(
                    id = nextUid("msg_a"),
                    isUser = false,
                    text = "当前未连接到电脑宿主机，且「$effectiveProvider」未配置移动端直连 API Key。\n\n- 连接电脑执行真实 CLI/代码任务：打开 **设置 → 连接电脑** 扫码、点附近电脑或手动输入 IP / Tailscale / SSH 地址。\n- 离线单独对话：在 **设置 → 提供商与用量** 为当前引擎配置 API Key。",
                    timestamp = "刚刚",
                    modelTag = "$effectiveProvider · 未连接宿主机",
                    providerName = effectiveProvider,
                    modelName = effectiveModel,
                    effortLabel = effortLabel,
                )
                val curIdx = sessions.indexOfFirst { it.id == updated.id }
                if (curIdx >= 0) {
                    sessions[curIdx].messages.add(guide)
                    sessions[curIdx] = sessions[curIdx].copy(
                        updatedAt = "刚刚",
                        updatedAtMs = System.currentTimeMillis(),
                        renderRevision = sessions[curIdx].renderRevision + 1,
                    )
                    bubbleSessionToTop(updated.id)
                }
                notifyChanged()
            }
            return true
        }

        // Offline JVM unit-test compatibility path (when appContext == null)
        val reply = if (useMultiAgent) {
            val goalLabel = when {
                trimmed.isNotEmpty() -> trimmed
                attachments.isNotEmpty() -> attachments.joinToString("、") { it.name }
                else -> "当前任务"
            }
            val spawned = spawnSubagentsForSession(
                parentSession = updated,
                goalLabel = goalLabel,
                projectName = projectName,
            )
            buildCoordinatorMultiAgentReply(
                prompt = goalLabel,
                provider = effectiveProvider,
                model = effectiveModel,
                effort = effectiveEffort,
                permission = updated.permission,
                fastMode = updated.fastMode,
                planMode = updated.planMode,
                attachments = attachments,
                projectName = projectName,
                spawned = spawned,
            )
        } else {
            buildAssistantReply(
                prompt = trimmed,
                provider = effectiveProvider,
                model = effectiveModel,
                effort = effectiveEffort,
                permission = updated.permission,
                fastMode = updated.fastMode,
                planMode = updated.planMode,
                attachments = attachments,
                projectName = projectName,
            )
        }
        val curIdx = sessions.indexOfFirst { it.id == updated.id }
        if (curIdx >= 0) {
            sessions[curIdx].messages.add(reply)
            sessions[curIdx] = sessions[curIdx].copy(
                updatedAt = "刚刚",
                updatedAtMs = System.currentTimeMillis(),
                renderRevision = sessions[curIdx].renderRevision + 1,
            )
            bubbleSessionToTop(updated.id)
        }
        notifyChanged()
        return true
    }

    fun steerChatMessage(text: String, sessionId: String = activeSessionId): Boolean {
        val clean = text.trim()
        if (clean.isEmpty() || !MiloRemoteClient.isConnected) return false
        MiloRemoteClient.fireRPC(
            "chat.steer",
            JSONObject().apply {
                put("sessionId", sessionId)
                put("prompt", clean)
            },
        )
        return true
    }

    fun removeSessionQueuedPrompt(sessionId: String, promptId: String): Boolean =
        updateQueuedPrompt(sessionId, promptId, promote = false)

    fun promoteSessionQueuedPromptToSteer(sessionId: String, promptId: String): Boolean =
        updateQueuedPrompt(sessionId, promptId, promote = true)

    internal fun queueActionAccepted(response: JSONObject?, promote: Boolean): Boolean =
        response?.optBoolean("ok") == true &&
            response.optJSONObject("result")?.optBoolean(if (promote) "promoted" else "removed") == true

    private fun updateQueuedPrompt(sessionId: String, promptId: String, promote: Boolean): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val session = sessions[idx]
        if (session.isLocked || session.isArchived) return false
        val target = session.queuedPrompts.firstOrNull { it.id == promptId } ?: return false
        if (MiloRemoteClient.isConnected) {
            val host = loadedWorkspaceServerId
            // The daemon publishes the updated queue via sessionUpsert. Never remove locally on dispatch.
            MiloRemoteClient.callRPCOrderedAsync(
                if (promote) "chat.queuePromoteSteer" else "chat.queueRemove",
                JSONObject().put("sessionId", sessionId).put("promptId", promptId),
                timeoutMs = 15_000L,
            ) { response ->
                if (host != loadedWorkspaceServerId) return@callRPCOrderedAsync
                lastToastMessage = when {
                    !queueActionAccepted(response, promote) -> L("未能确认操作，请检查最新队列", "Action unconfirmed. Check the latest queue.")
                    promote -> L("已转为实时引导", "Promoted to live steer")
                    else -> L("已移除排队消息", "Queued message removed")
                }
                notifyChanged(persistChat = false, persistBot = false)
            }
            return true
        }
        if (isRemoteBackedOffline(session.providerName, allowDirectApi = false)) {
            lastToastMessage = L("未连接电脑，队列未更改，请重新连接", "Reconnect to the computer to change the queue.")
            return false
        }
        sessions[idx] = session.copy(
            queuedPrompts = session.queuedPrompts.filterNot { it.id == promptId },
            renderRevision = session.renderRevision + 1,
        )
        if (promote) return sendChatMessage(target.text, target.attachments, behavior = "steer", targetSessionId = sessionId)
        notifyChanged()
        return true
    }

    fun canRegenerateAssistantMessage(session: ChatSession, assistantMessageId: String? = null): Boolean {
        if (session.isLocked || session.isArchived || session.messages.isEmpty()) return false
        val targetMsgIdx = if (assistantMessageId != null) {
            session.messages.indexOfFirst { it.id == assistantMessageId && !it.isUser }
        } else {
            session.messages.indexOfLast { !it.isUser }
        }
        if (targetMsgIdx <= 0) return false
        val prevUser = session.messages.subList(0, targetMsgIdx).lastOrNull { it.isUser } ?: return false
        return prevUser.text.isNotBlank() || prevUser.attachments.isNotEmpty()
    }

    fun regenerateAssistantMessage(sessionId: String, assistantMessageId: String? = null): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val session = sessions[idx]
        if (!canRegenerateAssistantMessage(session, assistantMessageId)) return false
        val targetMsgIdx = if (assistantMessageId != null) {
            session.messages.indexOfFirst { it.id == assistantMessageId && !it.isUser }
        } else {
            session.messages.indexOfLast { !it.isUser }
        }
        if (!session.canRegenerateAt(targetMsgIdx)) return false
        if (MiloRemoteClient.isConnected) {
            val originHostSid = loadedWorkspaceServerId
            val targetAsstId = session.messages[targetMsgIdx].id
            MiloRemoteClient.callRPCOrderedAsync(
                "chat.regenerate",
                JSONObject().apply {
                    put("sessionId", sessionId)
                    put("assistantMessageId", targetAsstId)
                },
                timeoutMs = 15_000L,
            ) { resp ->
                if (originHostSid != loadedWorkspaceServerId) return@callRPCOrderedAsync
                if (resp == null || !resp.optBoolean("ok", false)) {
                    val err = resp?.optString("error").orEmpty().trim()
                    lastToastMessage = if (err.isNotEmpty()) {
                        "重新生成失败：$err"
                    } else {
                        "重新生成失败，已保留原回复"
                    }
                    notifyChanged(persistChat = false, persistBot = false)
                }
            }
            return true
        }
        if (isRemoteBackedOffline(session.providerName, allowDirectApi = false)) {
            if (isRemoteBackedOffline(session.providerName)) {
                lastToastMessage = L("请先连接电脑，已保留原回复", "Connect to the computer first. Original reply preserved.")
                return false
            }
            val user = session.messages.subList(0, targetMsgIdx).last { it.isUser }
            return editAndResendUserMessage(sessionId, user.id, user.text)
        }
        val prevUser = session.messages.subList(0, targetMsgIdx).lastOrNull { it.isUser } ?: return false
        val prompt = prevUser.text
        val attachments = prevUser.attachments
        if (prompt.isBlank() && attachments.isEmpty()) return false
        val (prov, mdl) = resolveActiveEngineForSession(session)
        val eff = coerceEffortForModel(prov, mdl, session.reasoningEffort)
        val projectName = projects.firstOrNull { it.id == session.projectId }?.name
        val freshReply = buildAssistantReply(
            prompt = prompt,
            provider = prov,
            model = mdl,
            effort = eff,
            permission = session.permission,
            fastMode = session.fastMode,
            planMode = session.planMode,
            attachments = attachments,
            projectName = projectName,
        )
        session.messages[targetMsgIdx] = freshReply
        sessions[idx] = session.copy(
            updatedAt = "刚刚",
            updatedAtMs = System.currentTimeMillis(),
            hasUnreadCompletion = false,
            renderRevision = session.renderRevision + 1,
        )
        notifyChanged()
        return true
    }

    fun editAndResendUserMessage(sessionId: String, userMessageId: String, newText: String): Boolean {
        val clean = newText.trim()
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val session = sessions[idx]
        if (session.isLocked || session.isArchived) return false
        val msgIdx = session.messages.indexOfFirst { it.id == userMessageId && it.isUser }
        if (msgIdx < 0) return false
        val origAttachments = session.messages[msgIdx].attachments
        if (clean.isEmpty() && origAttachments.isEmpty()) return false
        if (MiloRemoteClient.isConnected) {
            val host = loadedWorkspaceServerId
            val newUId = nextUid("msg_u")
            val newAId = nextUid("msg_a")
            fun dispatchEditResend(finalAtts: List<ComposerAttachment>) {
                MiloRemoteClient.callRPCOrderedAsync(
                    "chat.editResend",
                    JSONObject().apply {
                        put("sessionId", sessionId)
                        put("userMessageId", userMessageId)
                        put("newUserMessageId", newUId)
                        put("assistantMessageId", newAId)
                        put("newText", clean)
                        put("attachments", JSONArray().apply { finalAtts.forEach { put(MiloWireCodec.encodeAttachment(it)) } })
                    },
                    timeoutMs = 15_000L,
                ) { response ->
                    if (host != loadedWorkspaceServerId) return@callRPCOrderedAsync
                    lastToastMessage = if (response?.optBoolean("ok") == true) {
                        L("已更新并重新发送", "Updated and resent")
                    } else {
                        L("未能确认重发，请检查对话", "Resend unconfirmed. Check the conversation.")
                    }
                    notifyChanged(persistChat = false, persistBot = false)
                }
            }
            val ctx = appContext
            if (ctx != null && needsRemoteUpload(origAttachments)) {
                Thread {
                    val batch = uploadAttachmentsPreservingLocal(ctx, origAttachments)
                    postToMain {
                        if (host != loadedWorkspaceServerId) return@postToMain
                        if (batch.failedNames.isNotEmpty()) {
                            lastToastMessage = L("附件上传失败，未重新发送", "Attachment upload failed. Message not resent.")
                            notifyChanged(persistChat = false, persistBot = false)
                            return@postToMain
                        }
                        dispatchEditResend(batch.wireAtts)
                    }
                }.start()
            } else {
                dispatchEditResend(origAttachments)
            }
            return true
        }
        if (isRemoteBackedOffline(resolveActiveEngineForSession(session).first)) {
            lastToastMessage = L("请先连接电脑，已保留原对话", "Connect to the computer first. Original conversation preserved.")
            return false
        }
        // Only local direct API and the offline fixture reach this path.
        sessions[idx] = session.copy(messages = session.messages.take(msgIdx).toMutableList(), messageSeq = session.messageSeq + 1)
        if (sendChatMessage(clean, origAttachments, targetSessionId = sessionId)) return true
        sessions[idx] = session
        notifyChanged()
        return false
    }

    fun deleteChatMessage(sessionId: String, messageId: String): Boolean {
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx < 0) return false
        val session = sessions[idx]
        if (session.isLocked || session.isArchived) return false
        if (session.isRunning) return false
        val removed = session.messages.removeAll { it.id == messageId }
        if (!removed) return false
        sessions[idx] = session.copy(
            updatedAt = "刚刚",
            updatedAtMs = System.currentTimeMillis(),
            renderRevision = session.renderRevision + 1,
        )
        syncSessionToDaemon(sessions[idx])
        notifyChanged()
        return true
    }

    private data class ParsedScheduleSpec(
        val title: String,
        val cadence: TaskRepeatCadence,
        val timeLabel: String,
    )

    private fun parseScheduledTaskIntent(prompt: String): ParsedScheduleSpec? {
        if (prompt.startsWith("⏱ [定时任务：")) return null
        val trimmed = prompt.trim()
        if (trimmed.endsWith("?") || trimmed.endsWith("？")) return null
        if (Regex("""(为什么|怎么|如何|排查|分析|解释|原理|原因|报错|内存泄漏|源码|语法|区别|什么是)""").containsMatchIn(trimmed) &&
            !Regex("""^(创建|设置|新建|添加)定时任务""").containsMatchIn(trimmed)
        ) {
            return null
        }

        val hasExplicitKeyword = Regex(
            """((?:设置|创建|新建|添加|安排|开启|定个|加个).{0,6}定时(?:任务|提醒|执行)?|^定时(?:任务)?\s*[:：]|^定时(?:提醒|发送|推送|汇总|检查|巡检|执行))""",
        ).containsMatchIn(trimmed)
        val hasFourHours = Regex("""每\s*(?:隔\s*)?[4四]\s*小时""").containsMatchIn(trimmed)
        val hasRecurringCue = Regex("""(每天|每日|每周|每星期|每礼拜|每个工作日|工作日)""").containsMatchIn(trimmed) &&
            Regex("""(\d{1,2}\s*[:：点时]|提醒|发送|推送|汇总|整理|检查|巡检|简报|总结|复盘|生成|播报)""").containsMatchIn(trimmed)
        val hasRemindCue = trimmed.contains("提醒我") &&
            Regex("""(\d{1,2}\s*[:：点时]|明天|明早|今晚|每天|每日|每周|工作日)""").containsMatchIn(trimmed)

        if (!hasExplicitKeyword && !hasFourHours && !hasRecurringCue && !hasRemindCue) {
            return null
        }

        val cadence = when {
            trimmed.contains("工作日") -> TaskRepeatCadence.WEEKDAYS
            Regex("""每(周|星期|礼拜)""").containsMatchIn(trimmed) -> TaskRepeatCadence.WEEKLY
            hasFourHours -> TaskRepeatCadence.FOUR_HOURS
            Regex("""(每天|每日|每早|每晚)""").containsMatchIn(trimmed) -> TaskRepeatCadence.DAILY
            Regex("""(明天|明早|今晚|单次|一次)""").containsMatchIn(trimmed) -> TaskRepeatCadence.ONCE
            else -> TaskRepeatCadence.DAILY
        }

        val pmSet = setOf("下午", "晚上", "今晚", "傍晚")
        val colonMatch = Regex("""(下午|晚上|今晚|傍晚)?\s*(\d{1,2})\s*[:：]\s*(\d{2})""").find(trimmed)
        val chMatch = Regex("""(下午|晚上|今晚|傍晚|早上|上午|明早)?\s*(\d{1,2})\s*[点时](?:(\d{1,2})\s*分?)?(半)?""").find(trimmed)
        val timeLabel = when {
            colonMatch != null -> {
                val period = colonMatch.groupValues[1]
                var h = colonMatch.groupValues[2].toIntOrNull() ?: 9
                val m = (colonMatch.groupValues[3].toIntOrNull() ?: 0).coerceIn(0, 59)
                if (period.isNotEmpty() && h in 1..11) h += 12
                h = h.coerceIn(0, 23)
                "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}"
            }
            chMatch != null -> {
                val period = chMatch.groupValues[1]
                var h = chMatch.groupValues[2].toIntOrNull() ?: 9
                val m = if (chMatch.groupValues[4] == "半") {
                    30
                } else {
                    (chMatch.groupValues[3].toIntOrNull() ?: 0).coerceIn(0, 59)
                }
                if (period in pmSet && h in 1..11) h += 12
                h = h.coerceIn(0, 23)
                "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}"
            }
            trimmed.contains("晚") -> "18:00"
            trimmed.contains("早") -> "08:30"
            else -> "09:00"
        }

        val stripped = trimmed
            .replace(Regex("""^(请|帮我|麻烦|给我)+"""), "")
            .replace(Regex("""(设置|创建|新建|添加|安排)(一个|一条)?定时(任务|提醒)?"""), "")
            .replace(Regex("""^定时任务\s*[:：]?"""), "")
            .replace(Regex("""^定时(?=[提醒发送推送汇总检查巡检执行])"""), "")
            .replace(Regex("""每\s*(?:隔\s*)?[4四]\s*小时"""), "")
            .replace(Regex("""每个?工作日"""), "")
            .replace(Regex("""每(周|星期|礼拜)[一二三四五六日天]?"""), "")
            .replace(Regex("""每[天日早晚]"""), "")
            .replace(Regex("""(明天|明早|今晚|早上|上午|下午|晚上|傍晚)"""), "")
            .replace(Regex("""\d{1,2}\s*[:：]\s*\d{2}"""), "")
            .replace(Regex("""\d{1,2}\s*[点时](?:\d{1,2}\s*分?|半)?"""), "")
            .replace("提醒我", "")
            .trim { it in "：:，,、。.- \t\n" }
            .ifEmpty { trimmed }
        val cleanTitle = if (stripped.length > 16) stripped.take(16) + "…" else stripped

        return ParsedScheduleSpec(
            title = cleanTitle,
            cadence = cadence,
            timeLabel = timeLabel,
        )
    }

    private fun pickWorkerEngine(
        preferredProvider: String,
        preferredModel: String,
        fallbackProvider: String,
        fallbackModel: String,
    ): Pair<String, String> {
        val enabledProviders = providerSubscriptions.filter { it.isEnabled }.map { it.provider }
        if (preferredProvider in enabledProviders) {
            return preferredProvider to preferredModel
        }
        return fallbackProvider to fallbackModel
    }

    private fun spawnSubagentsForSession(
        parentSession: ChatSession,
        goalLabel: String,
        projectName: String?,
    ): List<ChatSession> {
        val scopeDesc = projectName?.let { "项目 `$it`" } ?: "当前独立会话"
        val researchEngine = pickWorkerEngine("Claude", "Claude 4.6 Sonnet", parentSession.providerName, parentSession.modelName)
        val implEngine = pickWorkerEngine("ChatGPT", "GPT-5.4 Pro", parentSession.providerName, parentSession.modelName)
        val reviewEngine = pickWorkerEngine("Antigravity", "Gemini 3.1 Pro", parentSession.providerName, parentSession.modelName)
        val shortGoal = if (goalLabel.length > 26) goalLabel.take(26) + "…" else goalLabel

        val spawnTimeMs = System.currentTimeMillis()
        val childResearch = ChatSession(
            id = nextUid("sa"),
            title = "上下文与结构调研",
            projectId = parentSession.projectId,
            groupLabel = parentSession.groupLabel,
            modelName = researchEngine.second,
            updatedAt = "刚刚",
            updatedAtMs = spawnTimeMs,
            messages = mutableListOf(
                ChatMessage(
                    id = nextUid("sa_u"),
                    isUser = true,
                    text = "在只读沙箱梳理「$shortGoal」于${scopeDesc}的关联模块、状态约束与潜在冲突点。",
                    timestamp = "刚刚",
                ),
                ChatMessage(
                    id = nextUid("sa_a"),
                    isUser = false,
                    text = """
                        ### 只读调研结论

                        - 已针对 **$shortGoal** 完成 $scopeDesc 上下文检索与边界锁定。
                        - 关键状态流与主题 token 保持一致，无跨层循环依赖。
                    """.trimIndent(),
                    timestamp = "刚刚",
                    modelTag = "${researchEngine.first} · ${researchEngine.second} · 推理:中",
                    providerName = researchEngine.first,
                    modelName = researchEngine.second,
                    effortLabel = "中",
                ),
            ),
            providerName = researchEngine.first,
            reasoningEffort = ReasoningEffort.MEDIUM,
            permission = ModelPermission.READ_ONLY,
            parentSessionId = parentSession.id,
            subagentStatus = SubAgentStatus.COMPLETED,
            subagentRoleBadge = "只读调研",
            isolationBadge = "只读沙箱",
            durationLabel = "4.2s",
        )

        val childImpl = ChatSession(
            id = nextUid("sa"),
            title = "方案起草与隔离实施",
            projectId = parentSession.projectId,
            groupLabel = parentSession.groupLabel,
            modelName = implEngine.second,
            updatedAt = "刚刚",
            updatedAtMs = spawnTimeMs,
            messages = mutableListOf(
                ChatMessage(
                    id = nextUid("sa_u"),
                    isUser = true,
                    text = "基于调研简报在隔离 Worktree 内起草「$shortGoal」核心改动草案并做局部验证。",
                    timestamp = "刚刚",
                ),
                ChatMessage(
                    id = nextUid("sa_a"),
                    isUser = false,
                    text = """
                        ### 方案与隔离改动（`wt/agent-2`）

                        - 完成 **$shortGoal** 主流程拆解与最小侵入改造（`+64 -19`）。
                        - 所有关键交互均复用既有状态管线与 120Hz 动画时序。
                    """.trimIndent(),
                    timestamp = "刚刚",
                    modelTag = "${implEngine.first} · ${implEngine.second} · 推理:高",
                    providerName = implEngine.first,
                    modelName = implEngine.second,
                    effortLabel = "高",
                ),
            ),
            providerName = implEngine.first,
            reasoningEffort = ReasoningEffort.HIGH,
            permission = parentSession.permission,
            parentSessionId = parentSession.id,
            subagentStatus = SubAgentStatus.NEEDS_REVIEW,
            subagentRoleBadge = "代码实施",
            isolationBadge = "wt/agent-2",
            diffAdded = 64,
            diffRemoved = 19,
            durationLabel = "9.6s",
        )

        val childReview = ChatSession(
            id = nextUid("sa"),
            title = "独立审查与交叉核验",
            projectId = parentSession.projectId,
            groupLabel = parentSession.groupLabel,
            modelName = reviewEngine.second,
            updatedAt = "刚刚",
            updatedAtMs = spawnTimeMs,
            messages = mutableListOf(
                ChatMessage(
                    id = nextUid("sa_u"),
                    isUser = true,
                    text = "从独立视角审查「$shortGoal」的改动完备性、边界分支与深浅色/布局兼容性。",
                    timestamp = "刚刚",
                ),
                ChatMessage(
                    id = nextUid("sa_a"),
                    isUser = false,
                    text = """
                        ### 独立交叉审查意见

                        - 已针对 **$shortGoal** 复核全部边界情形与主题视觉规范。
                        - 未发现阻断项或未处理异常，可安全并入主干。
                    """.trimIndent(),
                    timestamp = "刚刚",
                    modelTag = "${reviewEngine.first} · ${reviewEngine.second} · 推理:高",
                    providerName = reviewEngine.first,
                    modelName = reviewEngine.second,
                    effortLabel = "高",
                ),
            ),
            providerName = reviewEngine.first,
            reasoningEffort = ReasoningEffort.HIGH,
            permission = ModelPermission.READ_ONLY,
            parentSessionId = parentSession.id,
            subagentStatus = SubAgentStatus.COMPLETED,
            subagentRoleBadge = "交叉审查",
            isolationBadge = "验证沙箱",
            durationLabel = "5.4s",
        )

        val spawned = listOf(childResearch, childImpl, childReview)
        val parentIdx = sessions.indexOfFirst { it.id == parentSession.id }
        val insertPos = if (parentIdx >= 0) (parentIdx + 1).coerceAtMost(sessions.size) else 0
        sessions.addAll(insertPos, spawned)
        return spawned
    }

    private fun buildCoordinatorMultiAgentReply(
        prompt: String,
        provider: String,
        model: String,
        effort: ReasoningEffort,
        permission: ModelPermission,
        fastMode: Boolean,
        planMode: Boolean,
        attachments: List<ComposerAttachment>,
        projectName: String?,
        spawned: List<ChatSession>,
    ): ChatMessage {
        val effortLabel = formattedEffortLabel(provider, model, effort)
        val fastSuffix = if (fastMode) " · Fast" else ""
        val planSuffix = if (planMode) " · 计划" else ""
        val scopeBadge = if (projectName != null) "`$projectName`" else "当前会话"
        val attachBullets = if (attachments.isNotEmpty()) {
            "\n\n**已载入附件**\n" + attachments.joinToString("\n") { "- **${it.kind.label}**：`${it.name}`" }
        } else {
            ""
        }
        val planNote = if (planMode) "（已同步启用计划约束校验）" else ""
        val synthesizedText = """
            已分派 **${spawned.size} 个子代理**协同推进 **$prompt**$planNote（$scopeBadge · `${defaultWorkspaceIsolation.label}`）：$attachBullets

            1. **${spawned[0].title}**（`${spawned[0].modelName}`）：完成只读调研并锁定最小影响面。
            2. **${spawned[1].title}**（`${spawned[1].modelName}` · `+${spawned[1].diffAdded} -${spawned[1].diffRemoved}`）：在隔离 Worktree 产出改动方案，待查看确认。
            3. **${spawned[2].title}**（`${spawned[2].modelName}`）：独立核验边界场景，无阻断回归。

            > 点按输入框上方悬浮的 **Subagent** 胶囊可展开、切入任意子代理对话，或执行分离与归档。
        """.trimIndent()
        return ChatMessage(
            id = "msg_a_${System.currentTimeMillis()}",
            isUser = false,
            text = synthesizedText,
            timestamp = "刚刚",
            modelTag = formattedModelTag(provider, model, effort, listOf("权限:${permission.shortLabel}"), "$fastSuffix$planSuffix"),
            providerName = provider,
            modelName = model,
            effortLabel = effortLabel,
        )
    }

    private fun buildAssistantReply(
        prompt: String,
        provider: String,
        model: String,
        effort: ReasoningEffort,
        permission: ModelPermission,
        fastMode: Boolean = false,
        planMode: Boolean = false,
        attachments: List<ComposerAttachment> = emptyList(),
        projectName: String?,
    ): ChatMessage {
        val effortLabel = formattedEffortLabel(provider, model, effort)
        val fastSuffix = if (fastMode) " · Fast" else ""
        val planSuffix = if (planMode) " · 计划" else ""
        val scopeBadge = if (projectName != null) "`$projectName`" else "当前会话"
        val attachBullets = if (attachments.isNotEmpty()) {
            "\n\n**已载入附件**\n" + attachments.joinToString("\n") { "- **${it.kind.label}**：`${it.name}`" }
        } else {
            ""
        }
        val goalLabel = when {
            prompt.isNotEmpty() -> prompt
            attachments.isNotEmpty() -> attachments.joinToString("、") { it.name }
            else -> "当前任务"
        }
        val replyText = when {
            planMode ->
                """
                    ### 计划模式 · 分步执行方案

                    目标：**$goalLabel**（作用域：$scopeBadge）

                    1. **边界核对**：检索现有模块状态、依赖约束与权限边界（`${permission.label}`）。
                    2. **拆解实施**：按最小改动原则拆分节点，并行校验核心路径与异常处理。
                    3. **验收收尾**：执行单元测试、Lint 检查并输出可验证结果。$attachBullets
                """.trimIndent()
            attachments.isNotEmpty() && prompt.isEmpty() ->
                """
                    已通过宿主机订阅通道接收附件。$attachBullets

                    > 告诉我你想对这些文件执行的下一步分析、审查或改造方向。
                """.trimIndent()
            prompt.contains("画") || prompt.contains("图") || prompt.contains("UI") ->
                """
                    可以按以下方式快速调整界面与创作工作流：$attachBullets

                    - 进入 **「面板」**，长按 **「绘画」** 卡片直接磁吸拖入底部悬浮栏。
                    - 长按任意对话回复可发起分支，或点击标题直返上一级项目工作区。
                """.trimIndent()
            prompt.contains("bot", ignoreCase = true) || prompt.contains("微信") ->
                """
                    **Bot 入口设计要点**：$attachBullets

                    - 底部仅保留 **「消息」** 与 **「联系人」** 两项核心导航，降低视觉噪音。
                    - 在消息顶部轻轻下拉即可触发三点阻尼，一键展开轻量化小程序面板。
                """.trimIndent()
            else ->
                """
                    已完成 **$goalLabel** 的上下文梳理（$scopeBadge · `${defaultWorkspaceIsolation.label}`）：$attachBullets

                    - **订阅通道**：经宿主机 `$provider` CLI 订阅直连，当前权限设为 `${permission.label}`。
                    - **后续指令**：可直接继续追问细节，或输入 `/` 调用 `/plan`、`/compact`、`/fork` 等快捷命令。
                """.trimIndent()
        }
        return ChatMessage(
            id = "msg_a_${System.currentTimeMillis()}",
            isUser = false,
            text = replyText,
            timestamp = "刚刚",
            modelTag = formattedModelTag(provider, model, effort, listOf("权限:${permission.shortLabel}"), "$fastSuffix$planSuffix"),
            providerName = provider,
            modelName = model,
            effortLabel = effortLabel,
        )
    }

    private var botOrderCursor = 1000

    private fun nextBotOrderSeq(): Int {
        botOrderCursor += 1
        return botOrderCursor
    }

    private fun syncBotUpsertRpc(bot: BotContact) {
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("bot.upsert", MiloWireCodec.encodeBot(bot))
        }
    }

    private fun syncBotDeleteRpc(botId: String) {
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("bot.delete", JSONObject().apply { put("botId", botId) })
        }
    }

    private fun syncBotConvUpsertRpc(conv: BotConversation) {
        if (MiloRemoteClient.isConnected) {
            val snapshot = deepCopyBotConversation(conv)
            MiloRemoteClient.fireRPC("botConv.upsert") {
                MiloWireCodec.encodeBotConversation(snapshot)
            }
        }
    }

    private fun syncBotConvDeleteRpc(convId: String) {
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("botConv.delete", JSONObject().apply { put("conversationId", convId) })
        }
    }

    private data class BotConvReadWatermark(
        val lastReadBubbleId: String = "",
        val seenReadSeq: Long = 0L,
        val pendingMarkRead: Boolean = false,
        val readScopeIds: Set<String> = emptySet(),
    )

    private data class PendingBotMarkRead(
        val serverId: String,
        val conversationId: String,
        val topicId: String?,
        val sideChatId: String?,
        val clearAllScopes: Boolean,
    )

    private const val PREF_BOT_READ_WATERMARKS = "bot_read_watermarks_v1"
    private val botReadWatermarks = mutableMapOf<String, BotConvReadWatermark>()
    private val pendingBotMarkReads = mutableMapOf<String, PendingBotMarkRead>()

    private fun currentBotWatermarkServerId(): String =
        loadedWorkspaceServerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: MiloRemoteClient.currentServerId?.trim().orEmpty()

    private fun scopedBotWatermarkKey(
        conversationId: String,
        serverId: String = currentBotWatermarkServerId(),
    ): String {
        val sid = serverId.trim()
        return if (sid.isEmpty()) conversationId else "$sid::$conversationId"
    }

    private fun getBotReadWatermark(
        conversationId: String,
        serverId: String = currentBotWatermarkServerId(),
    ): BotConvReadWatermark? {
        val sid = serverId.trim()
        if (sid.isEmpty()) return botReadWatermarks[conversationId]
        val scopedKey = "$sid::$conversationId"
        botReadWatermarks[scopedKey]?.let { return it }
        // Backward-compatible one-time migration for pre-scoping legacy unscoped keys on single-host setups.
        if (MiloRemoteClient.getSavedPairedHosts().size <= 1 &&
            botReadWatermarks.keys.none { it.endsWith("::$conversationId") }
        ) {
            botReadWatermarks.remove(conversationId)?.let { legacy ->
                botReadWatermarks[scopedKey] = legacy
                persistBotReadWatermarks()
                return legacy
            }
        }
        return null
    }

    internal fun clearBotReadWatermarksForTests() {
        botReadWatermarks.clear()
        pendingBotMarkReads.clear()
    }

    internal fun botReadWatermarkKeysForTests(): Set<String> = botReadWatermarks.keys.toSet()

    internal fun pendingBotMarkReadKeysForTests(): Set<String> = pendingBotMarkReads.keys.toSet()

    internal fun putLegacyUnscopedBotReadWatermarkForTests(
        conversationId: String,
        lastReadBubbleId: String,
        seenReadSeq: Long = 0L,
        pendingMarkRead: Boolean = false,
        readScopeIds: Set<String> = emptySet(),
    ) {
        botReadWatermarks[conversationId] = BotConvReadWatermark(
            lastReadBubbleId = lastReadBubbleId,
            seenReadSeq = seenReadSeq,
            pendingMarkRead = pendingMarkRead,
            readScopeIds = readScopeIds,
        )
    }

    private fun loadBotReadWatermarks(ctx: Context) {
        val raw = runCatching {
            ctx.getSharedPreferences("milo_app_prefs", Context.MODE_PRIVATE)
                .getString(PREF_BOT_READ_WATERMARKS, null)
        }.getOrNull() ?: return
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val cid = keys.next()
                val item = obj.optJSONObject(cid) ?: continue
                val scopes = mutableSetOf<String>()
                item.optJSONArray("scopes")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i, "")
                        if (s.isNotEmpty()) scopes.add(s)
                    }
                }
                botReadWatermarks[cid] = BotConvReadWatermark(
                    lastReadBubbleId = item.optString("lastBubbleId", ""),
                    seenReadSeq = item.optLong("seenReadSeq", 0L),
                    pendingMarkRead = item.optBoolean("pending", false),
                    readScopeIds = scopes,
                )
            }
        }
    }

    private fun persistBotReadWatermarks() {
        val ctx = appContext ?: return
        runCatching {
            val root = JSONObject()
            botReadWatermarks.forEach { (cid, wm) ->
                root.put(
                    cid,
                    JSONObject().apply {
                        put("lastBubbleId", wm.lastReadBubbleId)
                        put("seenReadSeq", wm.seenReadSeq)
                        put("pending", wm.pendingMarkRead)
                        put("scopes", JSONArray(wm.readScopeIds.toList()))
                    },
                )
            }
            ctx.getSharedPreferences("milo_app_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_BOT_READ_WATERMARKS, root.toString())
                .apply()
        }
    }

    internal fun latestBotConvBubbleId(conv: BotConversation): String {
        var bestKey = ""
        var bestMs = Long.MIN_VALUE
        fun consider(msgs: List<BotChatBubble>) {
            for (b in msgs) {
                if (b.isContextResetMarker || b.id.isBlank()) continue
                val key = if (b.deliveryStatus == BotDeliveryStatus.REPLYING) {
                    when {
                        b.approvalCard != null && b.approvalCard.decision == ApprovalDecision.PENDING ->
                            "${b.id}:appr:${b.approvalCard.id}"
                        b.takeoverCard != null && !b.takeoverCard.isResolved ->
                            "${b.id}:takeover:${b.takeoverCard.id}"
                        b.questionCard != null && b.questionCard.selectedOption == null ->
                            "${b.id}:question:${b.questionCard.id}"
                        else -> continue
                    }
                } else {
                    when {
                        b.takeoverCard != null && !b.takeoverCard.isResolved ->
                            "${b.id}:takeover:${b.takeoverCard.id}"
                        b.approvalCard != null && b.approvalCard.decision == ApprovalDecision.PENDING ->
                            "${b.id}:appr:${b.approvalCard.id}"
                        b.questionCard != null && b.questionCard.selectedOption == null ->
                            "${b.id}:question:${b.questionCard.id}"
                        else -> b.id
                    }
                }
                if (b.createdAtMs >= bestMs) {
                    bestMs = b.createdAtMs
                    bestKey = key
                }
            }
        }
        consider(conv.messages)
        for (t in conv.topics) consider(t.messages)
        for (sc in conv.sideChats) consider(sc.messages)
        return bestKey
    }

    fun isBotConversationActivelyViewed(conversationId: String): Boolean =
        isAppInForeground &&
            isBotChatForeground &&
            activeBotConversationId == conversationId &&
            activeMiniProgram == null

    internal fun isBotConversationScopeActivelyViewed(
        conversationId: String,
        topicId: String = "",
        sideChatId: String = "",
    ): Boolean {
        if (!isBotConversationActivelyViewed(conversationId)) return false
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return true
        return if (conv.kind == BotConvKind.GROUP) {
            val wantedTopic = topicId.trim()
            wantedTopic.isEmpty() || conv.activeTopicId.orEmpty() == wantedTopic
        } else {
            val wantedSide = sideChatId.trim()
            val currentSide = conv.activeSideChatId.orEmpty()
            currentSide == wantedSide
        }
    }

    private fun recordBotConvReadWatermark(
        conv: BotConversation,
        topicId: String? = null,
        sideChatId: String? = null,
        clearAllScopes: Boolean = false,
        pendingMarkRead: Boolean = true,
    ) {
        val latestId = latestBotConvBubbleId(conv)
        if (latestId.isNotEmpty()) {
            conv.lastReadBubbleId = latestId
        }
        val sid = currentBotWatermarkServerId()
        val wmKey = scopedBotWatermarkKey(conv.id, sid)
        val prev = getBotReadWatermark(conv.id, sid)
        val nextScopes = when {
            clearAllScopes -> setOf("*")
            prev != null && "*" in prev.readScopeIds -> prev.readScopeIds
            else -> buildSet {
                if (prev != null) addAll(prev.readScopeIds)
                if (!topicId.isNullOrBlank()) add("topic:$topicId")
                if (!sideChatId.isNullOrBlank()) add("side:$sideChatId")
            }
        }
        val nextBubbleId = latestId.ifEmpty { prev?.lastReadBubbleId.orEmpty() }
        val keepPending = prev?.pendingMarkRead == true &&
            (latestId.isEmpty() || prev.lastReadBubbleId == nextBubbleId)
        botReadWatermarks[wmKey] = BotConvReadWatermark(
            lastReadBubbleId = nextBubbleId,
            seenReadSeq = maxOf(prev?.seenReadSeq ?: 0L, conv.readSeq),
            pendingMarkRead = pendingMarkRead || keepPending,
            readScopeIds = nextScopes,
        )
        persistBotReadWatermarks()
    }

    private fun clearBotConvReadWatermark(conversationId: String) {
        val sid = currentBotWatermarkServerId()
        val wmKey = scopedBotWatermarkKey(conversationId, sid)
        pendingBotMarkReads.remove(wmKey)
        if (sid.isBlank()) pendingBotMarkReads.remove(conversationId)
        var changed = botReadWatermarks.remove(wmKey) != null
        if (sid.isBlank() && botReadWatermarks.remove(conversationId) != null) {
            changed = true
        }
        if (changed) {
            persistBotReadWatermarks()
        }
    }

    private fun queuePendingBotMarkRead(
        conversationId: String,
        topicId: String?,
        sideChatId: String?,
        clearAllScopes: Boolean,
    ) {
        val sid = currentBotWatermarkServerId()
        val key = scopedBotWatermarkKey(conversationId, sid)
        val prev = pendingBotMarkReads[key]
        pendingBotMarkReads[key] = if (prev != null) {
            PendingBotMarkRead(
                serverId = sid,
                conversationId = conversationId,
                topicId = topicId?.takeIf { it.isNotBlank() } ?: prev.topicId,
                sideChatId = sideChatId?.takeIf { it.isNotBlank() } ?: prev.sideChatId,
                clearAllScopes = prev.clearAllScopes || clearAllScopes,
            )
        } else {
            PendingBotMarkRead(
                serverId = sid,
                conversationId = conversationId,
                topicId = topicId?.takeIf { it.isNotBlank() },
                sideChatId = sideChatId?.takeIf { it.isNotBlank() },
                clearAllScopes = clearAllScopes,
            )
        }
    }

    private fun flushPendingBotMarkReads() {
        if ((!MiloRemoteClient.isConnected && remoteRpcObserverForTest == null) || pendingBotMarkReads.isEmpty()) return
        val activeSid = currentBotWatermarkServerId()
        val allowBlankFallback = activeSid.isEmpty() || MiloRemoteClient.getSavedPairedHosts().size <= 1
        val toFlush = mutableListOf<Pair<String, PendingBotMarkRead>>()
        pendingBotMarkReads.forEach { (key, req) ->
            if ((req.serverId.isNotEmpty() && req.serverId == activeSid) ||
                (req.serverId.isEmpty() && allowBlankFallback)
            ) {
                toFlush.add(key to req)
            }
        }
        if (toFlush.isEmpty()) return
        toFlush.forEach { (key, _) -> pendingBotMarkReads.remove(key) }
        toFlush.forEach { (_, req) ->
            dispatchRemoteRpc(
                "botConv.markRead",
                JSONObject().apply {
                    put("conversationId", req.conversationId)
                    if (!req.topicId.isNullOrBlank()) put("topicId", req.topicId)
                    if (!req.sideChatId.isNullOrBlank()) put("sideChatId", req.sideChatId)
                    if (req.clearAllScopes) put("clearAllScopes", true)
                },
            )
        }
    }

    private fun sendBotConvMarkReadRpc(
        conversationId: String,
        topicId: String? = null,
        sideChatId: String? = null,
        clearAllScopes: Boolean = false,
    ) {
        val sid = currentBotWatermarkServerId()
        val key = scopedBotWatermarkKey(conversationId, sid)
        if (MiloRemoteClient.isConnected || remoteRpcObserverForTest != null) {
            pendingBotMarkReads.remove(key)
            if (sid.isEmpty()) pendingBotMarkReads.remove(conversationId)
            dispatchRemoteRpc(
                "botConv.markRead",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    if (!topicId.isNullOrBlank()) put("topicId", topicId)
                    if (!sideChatId.isNullOrBlank()) put("sideChatId", sideChatId)
                    if (clearAllScopes) put("clearAllScopes", true)
                },
            )
        } else {
            queuePendingBotMarkRead(conversationId, topicId, sideChatId, clearAllScopes)
        }
    }

    private fun sendBotConvSetUnreadRpc(conversationId: String, unreadCount: Int) {
        val sid = currentBotWatermarkServerId()
        pendingBotMarkReads.remove(scopedBotWatermarkKey(conversationId, sid))
        if (sid.isEmpty()) pendingBotMarkReads.remove(conversationId)
        if (!shouldSyncToRemote() && remoteRpcObserverForTest == null) return
        dispatchRemoteRpc(
            "botConv.setUnread",
            JSONObject().apply {
                put("conversationId", conversationId)
                put("unreadCount", unreadCount)
            },
        )
    }

    private fun sanitizeBotBubbleRunawayUrlsInPlace(msgs: MutableList<BotChatBubble>): Boolean {
        var changed = false
        for (i in msgs.indices) {
            val m = msgs[i]
            if (m.isFromUser || m.isContextResetMarker || m.text.length <= 2_048) continue
            val clean = com.nexusai.app.ui.chat.ChatMarkdownRenderer.sanitizeRunawayMarkdownUrls(m.text)
            if (clean !== m.text && clean != m.text) {
                msgs[i] = m.copy(text = clean)
                changed = true
            }
        }
        return changed
    }

    private fun reconcileIncomingBotConversation(
        incoming: BotConversation,
        old: BotConversation?,
        syncReadBackToRemote: Boolean,
        fromRemote: Boolean = true,
    ): BotConversation {
        val rawIncomingUnread = incoming.unreadCount.coerceAtLeast(0)
        val rawUnreadTopicIds = incoming.topics.filter { it.hasUnread }.mapTo(HashSet()) { it.id }
        val rawUnreadSideIds = incoming.sideChats.filter { it.hasUnread }.mapTo(HashSet()) { it.id }
        val merged = preservingBotConvLocalState(incoming, old, fromRemote = fromRemote)
        sanitizeBotBubbleRunawayUrlsInPlace(merged.messages)
        merged.topics.forEach { sanitizeBotBubbleRunawayUrlsInPlace(it.messages) }
        merged.sideChats.forEach { sanitizeBotBubbleRunawayUrlsInPlace(it.messages) }
        if (merged.unreadCount < 0) merged.unreadCount = 0
        val latestId = latestBotConvBubbleId(merged)
        var shouldSyncMarkRead = false
        var syncTopicId: String? = null
        var syncSideChatId: String? = null
        var syncClearAllScopes = false
        var clearedFg = false
        var suppressedSelf = false

        // 1. If the user is actively viewing this Bot conversation right now, suppress & clear unread immediately.
        if (isBotConversationActivelyViewed(merged.id)) {
            if (merged.unreadCount > 0) {
                merged.unreadCount = 0
                clearedFg = true
            }
            if (merged.kind == BotConvKind.GROUP) {
                val activeTopic = merged.topics.firstOrNull { it.id == merged.activeTopicId }
                    ?: merged.topics.firstOrNull()
                if (activeTopic != null && activeTopic.hasUnread) {
                    activeTopic.hasUnread = false
                    syncTopicId = activeTopic.id
                    clearedFg = true
                }
            } else {
                val activeSide = merged.activeSideChat()
                if (activeSide != null && activeSide.hasUnread) {
                    activeSide.hasUnread = false
                    syncSideChatId = activeSide.id
                    clearedFg = true
                }
            }
            if (clearedFg) {
                recordBotConvReadWatermark(
                    conv = merged,
                    topicId = if (merged.kind == BotConvKind.GROUP) merged.activeTopicId else null,
                    sideChatId = if (merged.kind != BotConvKind.GROUP) merged.activeSideChatId else null,
                    pendingMarkRead = true,
                )
                shouldSyncMarkRead = true
                appContext?.let { ctx ->
                    MiloStreamService.cancelAlertForTarget(
                        ctx,
                        targetType = "bot",
                        targetId = merged.id,
                        topicId = if (merged.kind == BotConvKind.GROUP) merged.activeTopicId.orEmpty() else "",
                        sideChatId = if (merged.kind != BotConvKind.GROUP) merged.activeSideChatId.orEmpty() else "",
                    )
                }
            } else if (latestId.isNotEmpty() && getBotReadWatermark(merged.id)?.lastReadBubbleId != latestId) {
                recordBotConvReadWatermark(
                    conv = merged,
                    topicId = if (merged.kind == BotConvKind.GROUP) merged.activeTopicId else null,
                    sideChatId = if (merged.kind != BotConvKind.GROUP) merged.activeSideChatId else null,
                    pendingMarkRead = false,
                )
            }
        }

        // 2. Self-inconsistent stale snapshot: daemon says lastReadBubbleId already matches latest bubble.
        if (merged.unreadCount > 0 && merged.lastReadBubbleId.isNotEmpty() && merged.lastReadBubbleId == latestId) {
            merged.unreadCount = 0
            suppressedSelf = true
            shouldSyncMarkRead = true
        }

        // 3. Persistent local read watermark: never resurrect unread badge for messages already read on this device
        //    (covers reconnects before outbound markRead lands, offline reads across app restarts, and old daemons).
        val wmSid = currentBotWatermarkServerId()
        val wmKey = scopedBotWatermarkKey(merged.id, wmSid)
        val wm = getBotReadWatermark(merged.id, wmSid)
        if (wm != null && !clearedFg) {
            val noNewBubble = latestId.isEmpty() || latestId == wm.lastReadBubbleId
            val explicitRemoteManualUnread =
                merged.unreadCount > 0 &&
                    merged.readSeq > wm.seenReadSeq &&
                    merged.lastReadBubbleId.isEmpty() &&
                    !wm.pendingMarkRead

            if (explicitRemoteManualUnread) {
                clearBotConvReadWatermark(merged.id)
            } else {
                var suppressedStale = false
                if (merged.unreadCount > 0 && noNewBubble && (wm.pendingMarkRead || merged.readSeq <= wm.seenReadSeq || merged.lastReadBubbleId.isNotEmpty())) {
                    merged.unreadCount = 0
                    suppressedStale = true
                }
                val clearAll = "*" in wm.readScopeIds
                if (noNewBubble && (wm.pendingMarkRead || merged.readSeq <= wm.seenReadSeq)) {
                    for (t in merged.topics) {
                        if (t.hasUnread && (clearAll || "topic:${t.id}" in wm.readScopeIds)) {
                            t.hasUnread = false
                            suppressedStale = true
                        }
                    }
                    for (sc in merged.sideChats) {
                        if (sc.hasUnread && (clearAll || "side:${sc.id}" in wm.readScopeIds)) {
                            sc.hasUnread = false
                            suppressedStale = true
                        }
                    }
                }
                if (suppressedStale) {
                    if (latestId.isNotEmpty()) merged.lastReadBubbleId = latestId
                    shouldSyncMarkRead = true
                    if (clearAll) syncClearAllScopes = true
                } else if (!suppressedSelf &&
                    rawIncomingUnread == 0 &&
                    merged.readSeq >= wm.seenReadSeq &&
                    rawUnreadTopicIds.none { clearAll || "topic:$it" in wm.readScopeIds } &&
                    rawUnreadSideIds.none { clearAll || "side:$it" in wm.readScopeIds }
                ) {
                    val nextSeq = maxOf(wm.seenReadSeq, merged.readSeq)
                    if (wm.pendingMarkRead || nextSeq != wm.seenReadSeq) {
                        botReadWatermarks[wmKey] = wm.copy(
                            seenReadSeq = nextSeq,
                            pendingMarkRead = false,
                        )
                        persistBotReadWatermarks()
                    }
                }
            }
        }

        if (shouldSyncMarkRead && syncReadBackToRemote) {
            sendBotConvMarkReadRpc(
                conversationId = merged.id,
                topicId = syncTopicId,
                sideChatId = syncSideChatId,
                clearAllScopes = syncClearAllScopes,
            )
        }
        return merged
    }

    private fun sanitizeColdBootBubbleList(bubbles: MutableList<BotChatBubble>) {
        for (i in bubbles.indices) {
            val b = bubbles[i]
            if (b.deliveryStatus == BotDeliveryStatus.REPLYING) {
                bubbles[i] = b.copy(deliveryStatus = BotDeliveryStatus.REPLIED)
            }
        }
    }

    internal fun restorePersistedBotState(
        loadedBots: List<BotContact>,
        loadedConvs: List<BotConversation>,
    ) {
        if (loadedBots.isEmpty()) return
        bots.clear()
        loadedBots.forEach { b ->
            val safeState = if (b.runState == BotRunState.RUNNING) {
                if (!b.cronLabel.isNullOrBlank()) BotRunState.SCHEDULED_WATCH else BotRunState.IDLE
            } else {
                b.runState
            }
            bots.add(if (safeState != b.runState) b.copy(runState = safeState) else b)
        }
        botConversations.clear()
        loadedConvs.forEach { conv ->
            if (conv.runState == BotRunState.RUNNING) {
                conv.runState = BotRunState.IDLE
            }
            sanitizeColdBootBubbleList(conv.messages)
            sanitizeBotBubbleRunawayUrlsInPlace(conv.messages)
            conv.sideChats.forEach {
                sanitizeColdBootBubbleList(it.messages)
                sanitizeBotBubbleRunawayUrlsInPlace(it.messages)
            }
            conv.topics.forEach {
                sanitizeColdBootBubbleList(it.messages)
                sanitizeBotBubbleRunawayUrlsInPlace(it.messages)
            }
            botConversations.add(
                reconcileIncomingBotConversation(
                    incoming = conv,
                    old = null,
                    syncReadBackToRemote = false,
                    fromRemote = false,
                ),
            )
        }
        botOrderCursor = maxOf(1000, loadedConvs.maxOfOrNull { it.orderSeq } ?: 1000)
        pruneInvalidBotNavStack()
        syncBotBadge()
    }

    fun currentHostId(): String =
        connectedDevices.firstOrNull { it.isCurrent }?.id ?: connectedDevices.firstOrNull()?.id.orEmpty()

    internal fun matchesCurrentHostFilter(
        hostId: String,
        curHostId: String = currentHostId(),
    ): Boolean {
        if (showOtherDevices) return true
        if (hostId.isBlank() || curHostId.isBlank()) return true
        if (hostId == curHostId) return true
        if (connectedDevices.size <= 1) return true
        if (hostId == "dev_macbook_host" && connectedDevices.none { it.id == "dev_macbook_host" }) return true
        return false
    }

    fun setShowOtherDevices(enabled: Boolean) {
        if (showOtherDevices == enabled) return
        showOtherDevices = enabled
        notifyChanged()
    }

    fun hostById(hostId: String): ConnectedDevice? =
        connectedDevices.firstOrNull { it.id == hostId } ?: connectedDevices.firstOrNull()

    fun botById(botId: String): BotContact? = bots.firstOrNull { it.id == botId }

    fun updateBotSoulPrompt(botId: String, soulPrompt: String): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        bots[idx] = bots[idx].copy(soulPrompt = soulPrompt.trim())
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun updateBotAvatar(
        botId: String,
        avatarStyle: BotAvatarStyle,
        avatarColor: Int = avatarStyle.defaultColor,
    ): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        bots[idx] = bots[idx].copy(
            avatarStyle = avatarStyle,
            avatarColor = avatarColor,
        )
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun conversationDisplayName(conv: BotConversation): String {
        val primaryBot = botById(conv.botId)
        if (conv.kind == BotConvKind.GROUP) {
            return conv.title.ifBlank { "${primaryBot?.name ?: "多联系人"} 协同群" }
        }
        val multiForSameBot = botConversations.count { it.kind != BotConvKind.GROUP && it.botId == conv.botId } > 1
        if ((conv.hasCustomTitle || multiForSameBot) && conv.title.isNotBlank()) {
            return conv.title
        }
        val primaryName = primaryBot?.name?.takeIf { it.isNotBlank() }
        if (primaryName != null) return primaryName
        if (!conv.hasCustomTitle && (conv.title == "幕僚长总控" || conv.title == "幕僚长 · 总控")) {
            return "幕僚长"
        }
        return conv.title
    }

    fun setBotListFilter(filter: BotListFilter) {
        if (botListFilter == filter) return
        botListFilter = filter
        notifyChanged()
    }

    fun setBotSearchQuery(query: String) {
        if (botSearchQuery == query) return
        botSearchQuery = query
        notifyChanged()
    }

    fun conversationsForBot(botId: String): List<BotConversation> =
        botConversations.filter { conv ->
            conv.botId == botId || (conv.kind == BotConvKind.GROUP && botId in conv.memberBotIds)
        }.sortedByDescending { it.orderSeq }

    private fun buildHistoryPreviewText(bubble: BotChatBubble): String {
        bubble.forwardRecord?.let { fr ->
            val excerpt = fr.lines.take(2).joinToString(" · ")
            return if (excerpt.isNotEmpty()) "[聊天记录] ${fr.title}：$excerpt" else "[聊天记录] ${fr.title}"
        }
        val cleaned = bubble.text
            .replace("**", "")
            .replace("`", "")
            .replace('\n', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleaned.isNotEmpty()) return cleaned
        return bubble.approvalCard?.let { "[审批] ${it.title} · ${it.commandPreview}" }
            ?: bubble.questionCard?.let { "[待确认] ${it.question}" }
            ?: bubble.takeoverCard?.let { "[需接管] ${it.title} · ${it.detail}" }
            ?: bubble.runDiffCard?.let { "[代码变更] ${it.summary}" }
            ?: bubble.attachments.takeIf { it.isNotEmpty() }?.joinToString(" ") { "[${it.kind.label}] ${it.name}" }
            ?: ""
    }

    private fun matchesHistoryFilter(bubble: BotChatBubble, filter: BotHistoryFilter): Boolean = when (filter) {
        BotHistoryFilter.ALL -> true
        BotHistoryFilter.MEDIA -> bubble.attachments.any {
            it.kind == AttachmentKind.IMAGE || it.kind == AttachmentKind.CAMERA_PHOTO || it.kind == AttachmentKind.VIDEO
        }
        BotHistoryFilter.FILES -> bubble.attachments.any { it.kind == AttachmentKind.FILE }
        BotHistoryFilter.CODE -> bubble.runDiffCard != null || bubble.text.contains("```") || bubble.processSteps.isNotEmpty()
    }

    private fun matchesHistoryQuery(item: BotChatHistoryItem, rawQuery: String): Boolean {
        val q = rawQuery.trim()
        if (q.isEmpty()) return true
        val b = item.bubble
        return b.text.contains(q, ignoreCase = true) ||
            item.previewText.contains(q, ignoreCase = true) ||
            item.senderName.contains(q, ignoreCase = true) ||
            item.conversationTitle.contains(q, ignoreCase = true) ||
            (item.topicTitle?.contains(q, ignoreCase = true) == true) ||
            b.attachments.any { it.name.contains(q, ignoreCase = true) } ||
            (b.runDiffCard?.let { diff ->
                diff.summary.contains(q, ignoreCase = true) ||
                    diff.files.any { it.path.contains(q, ignoreCase = true) }
            } == true) ||
            (b.approvalCard?.let { ap ->
                ap.title.contains(q, ignoreCase = true) || ap.commandPreview.contains(q, ignoreCase = true)
            } == true) ||
            (b.questionCard?.let { qc ->
                qc.question.contains(q, ignoreCase = true) || qc.options.any { it.contains(q, ignoreCase = true) }
            } == true) ||
            (b.takeoverCard?.let { tk ->
                tk.title.contains(q, ignoreCase = true) || tk.detail.contains(q, ignoreCase = true)
            } == true) ||
            (b.forwardRecord?.let { fr ->
                fr.title.contains(q, ignoreCase = true) || fr.lines.any { it.contains(q, ignoreCase = true) }
            } == true)
    }

    private data class IndexedHistoryItem(
        val item: BotChatHistoryItem,
        val convSeq: Int,
        val msgIndex: Int,
    )

    private fun buildMatchingHistoryItem(
        conv: BotConversation,
        convTitle: String,
        topicId: String?,
        topicTitle: String?,
        bubble: BotChatBubble,
        defaultBotName: String,
        filter: BotHistoryFilter,
        query: String,
    ): BotChatHistoryItem? {
        if (bubble.isContextResetMarker || !matchesHistoryFilter(bubble, filter)) return null
        val speaker = if (bubble.isFromUser) null else (bubble.speakerBotId?.let(::botById) ?: botById(conv.botId))
        val senderName = if (bubble.isFromUser) "我" else (speaker?.name ?: defaultBotName)
        val historyItem = BotChatHistoryItem(
            conversationId = conv.id,
            conversationTitle = convTitle,
            isGroupConversation = conv.kind == BotConvKind.GROUP,
            topicId = topicId,
            topicTitle = topicTitle,
            bubble = bubble,
            senderName = senderName,
            speakerBot = speaker,
            previewText = buildHistoryPreviewText(bubble),
        )
        return historyItem.takeIf { matchesHistoryQuery(it, query) }
    }

    private fun sortIndexedHistory(collected: List<IndexedHistoryItem>): List<BotChatHistoryItem> =
        collected
            .sortedWith(
                compareByDescending<IndexedHistoryItem> { it.item.bubble.createdAtMs }
                    .thenByDescending { it.convSeq }
                    .thenByDescending { it.msgIndex },
            )
            .map { it.item }

    fun queryBotChatHistory(
        botId: String,
        query: String = "",
        filter: BotHistoryFilter = BotHistoryFilter.ALL,
        scopeConversationId: String? = null,
        scopeBucketId: String? = null,
        onlyMainBucket: Boolean = false,
    ): List<BotChatHistoryItem> {
        val bot = botById(botId) ?: return emptyList()
        val collected = mutableListOf<IndexedHistoryItem>()
        conversationsForBot(botId).forEach { conv ->
            if (scopeConversationId != null && conv.id != scopeConversationId) return@forEach
            val convTitle = conversationDisplayName(conv)
            val isGroup = conv.kind == BotConvKind.GROUP
            val buckets: List<Triple<String?, String?, List<BotChatBubble>>> = when {
                isGroup && conv.topics.isNotEmpty() -> conv.topics.map { Triple(it.id, it.title, it.messages) }
                !isGroup -> listOf(Triple(null, "主聊", conv.messages)) +
                    conv.sideChats.map { Triple(it.id, it.title, it.messages) }
                else -> listOf(Triple(null, null, conv.messages))
            }
            buckets.forEach { (bucketId, bucketTitle, msgs) ->
                if (!isGroup && onlyMainBucket && bucketId != null) return@forEach
                if (scopeBucketId != null && bucketId != scopeBucketId) return@forEach
                msgs.forEachIndexed { msgIdx, bubble ->
                    if (isGroup) {
                        val relevantInGroup = bubble.speakerBotId == botId ||
                            (bubble.isFromUser && (bubble.text.contains("@${bot.name}") || bubble.text.contains(bot.handle, ignoreCase = true)))
                        if (!relevantInGroup) return@forEachIndexed
                    }
                    buildMatchingHistoryItem(conv, convTitle, bucketId, bucketTitle, bubble, bot.name, filter, query)?.let {
                        collected.add(IndexedHistoryItem(it, conv.orderSeq, msgIdx))
                    }
                }
            }
        }
        return sortIndexedHistory(collected)
    }

    fun queryGroupChatHistory(
        conversationId: String,
        query: String = "",
        filter: BotHistoryFilter = BotHistoryFilter.ALL,
        topicId: String? = null,
    ): List<BotChatHistoryItem> {
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind == BotConvKind.GROUP }
            ?: return emptyList()
        val convTitle = conversationDisplayName(conv)
        val collected = mutableListOf<IndexedHistoryItem>()
        val topicBuckets: List<Pair<BotGroupTopic?, List<BotChatBubble>>> = if (conv.topics.isNotEmpty()) {
            conv.topics
                .filter { topicId == null || it.id == topicId }
                .map { it to it.messages }
        } else {
            listOf(null to conv.messages)
        }
        topicBuckets.forEach { (topic, msgs) ->
            msgs.forEachIndexed { msgIdx, bubble ->
                buildMatchingHistoryItem(conv, convTitle, topic?.id, topic?.title, bubble, "助手", filter, query)?.let {
                    collected.add(IndexedHistoryItem(it, conv.orderSeq, msgIdx))
                }
            }
        }
        return sortIndexedHistory(collected)
    }

    fun consumePendingBotJumpBubbleId(conversationId: String): String? {
        if (pendingBotJumpConvId != conversationId) return null
        val bubbleId = pendingBotJumpBubbleId
        pendingBotJumpConvId = null
        pendingBotJumpBubbleId = null
        return bubbleId
    }

    fun sortedBotConversations(
        filter: BotListFilter = botListFilter,
        query: String = botSearchQuery,
    ): List<BotConversation> {
        val q = query.trim()
        val curHostId = currentHostId()
        val filtered = botConversations.filter { conv ->
            val deviceMatch = matchesCurrentHostFilter(conv.hostId, curHostId) ||
                (conv.kind == BotConvKind.GROUP && conv.memberBotIds.any { mId ->
                    matchesCurrentHostFilter(botById(mId)?.hostId.orEmpty(), curHostId)
                })
            if (!deviceMatch) return@filter false
            val filterMatch = when (filter) {
                BotListFilter.ALL -> true
                BotListFilter.BY_HOST -> true
                BotListFilter.ACTION_NEEDED ->
                    conv.runState != BotRunState.IDLE ||
                        conv.unreadCount > 0
                BotListFilter.GROUPS -> conv.kind == BotConvKind.GROUP
            }
            if (!filterMatch) return@filter false
            if (q.isEmpty()) return@filter true
            val primaryBot = botById(conv.botId)
            val hostName = hostById(conv.hostId)?.name.orEmpty()
            val memberNames = conv.memberBotIds.mapNotNull { botById(it)?.name }.joinToString(" ")
            val titleMatch = conv.title.isNotBlank() && NativePhysicsEngine.fuzzyScore(q, conv.title) > 0
            val botMatch = primaryBot != null && (
                NativePhysicsEngine.fuzzyScore(q, primaryBot.name) > 0 ||
                    NativePhysicsEngine.fuzzyScore(q, primaryBot.handle) > 0 ||
                    NativePhysicsEngine.fuzzyScore(q, primaryBot.roleTag) > 0
                )
            val hostMatch = hostName.isNotEmpty() && NativePhysicsEngine.fuzzyScore(q, hostName) > 0
            val membersMatch = memberNames.isNotEmpty() && NativePhysicsEngine.fuzzyScore(q, memberNames) > 0
            val previewMatch = NativePhysicsEngine.fuzzyScore(q, conv.lastPreview) > 0
            titleMatch || botMatch || hostMatch || membersMatch || previewMatch
        }
        return filtered.sortedWith { a, b ->
            if (filter == BotListFilter.BY_HOST && a.hostId != b.hostId) {
                a.hostId.compareTo(b.hostId)
            } else {
                val scoreA = NativePhysicsEngine.rankBotConversation(
                    isPinned = a.isPinned,
                    stateCode = a.runState.code,
                    unreadCount = a.unreadCount,
                    queuedCount = a.queuedPrompts.size,
                    orderSeq = a.orderSeq,
                )
                val scoreB = NativePhysicsEngine.rankBotConversation(
                    isPinned = b.isPinned,
                    stateCode = b.runState.code,
                    unreadCount = b.unreadCount,
                    queuedCount = b.queuedPrompts.size,
                    orderSeq = b.orderSeq,
                )
                scoreB.compareTo(scoreA)
            }
        }
    }

    fun filteredBotContacts(query: String = botSearchQuery): List<BotContact> {
        val q = query.trim()
        val curHostId = currentHostId()
        val deviceFiltered = bots.filter { bot ->
            matchesCurrentHostFilter(bot.hostId, curHostId)
        }
        if (q.isEmpty()) {
            return deviceFiltered.sortedWith { a, b ->
                val cmp = PinyinIndexer.sortKey(a.name).compareTo(PinyinIndexer.sortKey(b.name))
                if (cmp != 0) cmp else a.name.compareTo(b.name)
            }
        }
        return deviceFiltered.mapNotNull { bot ->
            val hostName = hostById(bot.hostId)?.name.orEmpty()
            val s1 = NativePhysicsEngine.fuzzyScore(q, bot.name)
            val s2 = NativePhysicsEngine.fuzzyScore(q, bot.handle)
            val s3 = NativePhysicsEngine.fuzzyScore(q, bot.roleTag)
            val s4 = NativePhysicsEngine.fuzzyScore(q, bot.skills.joinToString(" "))
            val s5 = if (hostName.isNotEmpty()) NativePhysicsEngine.fuzzyScore(q, hostName) else -1
            val best = maxOf(s1, s2, s3, s4, s5)
            if (best > 0) bot to best else null
        }.sortedWith { a, b ->
            val cmp = b.second.compareTo(a.second)
            if (cmp != 0) cmp else PinyinIndexer.sortKey(a.first.name).compareTo(PinyinIndexer.sortKey(b.first.name))
        }.map { it.first }
    }

    fun createBot(
        name: String,
        roleTag: String,
        model: String,
        roleKind: BotRoleKind = BotRoleKind.SPECIALIST,
        hostId: String = connectedDevices.firstOrNull { it.isCurrent }?.id ?: "dev_macbook_host",
        providerName: String? = null,
        fallbackModel: String = "GPT-5.4 Pro",
        permission: ModelPermission = ModelPermission.APPROVAL,
        cronLabel: String? = null,
        initialSkills: List<String> = emptyList(),
        soulPrompt: String = "",
        avatarStyle: BotAvatarStyle? = null,
        avatarColor: Int? = null,
        effort: ReasoningEffort = ReasoningEffort.HIGH,
        fastMode: Boolean = false,
        autoUpdateMemory: Boolean = true,
    ): BotContact {
        val cleanName = name.trim().ifEmpty {
            if (roleKind == BotRoleKind.DISPATCHER) "幕僚长 #${bots.size + 1}" else "专属队友 #${bots.size + 1}"
        }
        val cleanRole = roleTag.trim().ifEmpty {
            if (roleKind == BotRoleKind.DISPATCHER) "目标拆解与派工" else "自定义助手"
        }
        val cleanSoul = soulPrompt.trim().ifEmpty {
            "围绕「$cleanRole」提供高信噪比的专业协助与执行反馈。"
        }
        val resolvedProvider = providerName ?: modelCatalog.firstOrNull { it.name == model }?.provider ?: "Claude"
        val resolvedOption = modelOptionFor(resolvedProvider, model)
        val resolvedEffort = coerceEffortForModel(resolvedProvider, model, effort)
        val resolvedFastMode = fastMode && (resolvedOption?.supportsFastMode == true)
        val chosenStyle = avatarStyle ?: BotAvatarStyle.entries[bots.size % BotAvatarStyle.entries.size]
        val chosenColor = avatarColor ?: if (roleKind == BotRoleKind.DISPATCHER) {
            0xFF171922.toInt()
        } else {
            chosenStyle.defaultColor
        }
        val botId = nextUid("bot")
        val handleSlug = cleanName.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), "").take(10)
            .ifEmpty { "bot${bots.size + 1}" }
        val host = hostById(hostId)
        val bot = BotContact(
            id = botId,
            name = cleanName,
            roleTag = cleanRole,
            category = if (roleKind == BotRoleKind.DISPATCHER) "星标助手" else "效率与创作",
            model = model,
            avatarColor = chosenColor,
            avatarGlyph = cleanName.first().toString(),
            isStarred = roleKind == BotRoleKind.DISPATCHER,
            statusText = "${host?.name ?: "Mac"} · 刚刚就绪",
            handle = "@$handleSlug",
            hostId = host?.id ?: hostId,
            providerName = resolvedProvider,
            fallbackModel = fallbackModel,
            effort = resolvedEffort,
            permission = permission,
            roleKind = roleKind,
            workspacePath = "~/Workspace/new-app-ai",
            runState = if (!cronLabel.isNullOrBlank()) BotRunState.SCHEDULED_WATCH else BotRunState.IDLE,
            skills = initialSkills.ifEmpty {
                if (roleKind == BotRoleKind.DISPATCHER) {
                    listOf("目标拆解", "并行工单", "多引擎汇总")
                } else {
                    listOf("代码与文档分析", "宿主机 CLI 执行")
                }
            }.toMutableList(),
            memories = mutableListOf("输出保持高信噪比，避免空泛总结"),
            cronLabel = cronLabel?.takeIf { it.isNotBlank() },
            avatarStyle = chosenStyle,
            soulPrompt = cleanSoul,
            fastMode = resolvedFastMode,
            memoryMarkdown = buildSeedMemoryMarkdown(
                cleanRole,
                "~/Workspace/new-app-ai",
                listOf("输出保持高信噪比，避免空泛总结"),
            ),
            autoUpdateMemory = autoUpdateMemory,
        )
        bots.add(0, bot)
        val convKind = if (roleKind == BotRoleKind.DISPATCHER) BotConvKind.DISPATCHER else BotConvKind.DIRECT
        val welcome = if (roleKind == BotRoleKind.DISPATCHER) {
            "你好，我是「$cleanName」（幕僚长 · $model）。职责定义：$cleanSoul"
        } else {
            "你好，我是「$cleanName」（$cleanRole · $model）。职责定义：$cleanSoul"
        }
        val createdConv = BotConversation(
            botId = bot.id,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                BotChatBubble(
                    id = nextUid("bc_init"),
                    isFromUser = false,
                    text = welcome,
                    timestamp = "刚刚",
                    speakerBotId = bot.id,
                    engineBadge = model,
                ),
            ),
            id = nextUid("bconv"),
            title = cleanName,
            kind = convKind,
            memberBotIds = listOf(bot.id),
            hostId = bot.hostId,
            runState = bot.runState,
            orderSeq = nextBotOrderSeq(),
            soulPrompt = cleanSoul,
        )
        botConversations.add(0, createdConv)
        syncBotUpsertRpc(bot)
        syncBotConvUpsertRpc(createdConv)
        notifyChanged()
        return bot
    }

    fun createBotFromNaturalPrompt(prompt: String): BotContact {
        val raw = prompt.trim().ifEmpty { "帮我持续跟进工程构建与异常告警，每天 18:00 推简报给我" }
        val isDispatcher = raw.contains("拆解") || raw.contains("总控") || raw.contains("幕僚") || raw.contains("调度")
        val targetHost = when {
            raw.contains("nas", ignoreCase = true) -> connectedDevices.firstOrNull { it.id == "dev_home_nas" }?.id
            raw.contains("server", ignoreCase = true) || raw.contains("linux", ignoreCase = true) ->
                connectedDevices.firstOrNull { it.id == "dev_ubuntu_dev" }?.id
            else -> connectedDevices.firstOrNull { it.isCurrent }?.id
        } ?: "dev_macbook_host"
        val chosenModel = when {
            raw.contains("设计") || raw.contains("UI", ignoreCase = true) -> "GPT-5.4 Pro"
            raw.contains("总结") || raw.contains("简报") || raw.contains("巡检") -> "Gemini 3.1 Pro"
            raw.contains("SQL", ignoreCase = true) || raw.contains("算法") -> "DeepSeek R2"
            else -> "Claude 4.6 Opus"
        }
        val cronMatch = Regex("""(每天|每日|每\s*4\s*小时|每周)[^\n，。]*""").find(raw)?.value
        val roleTitle = when {
            isDispatcher -> "多引擎统筹拆解"
            raw.contains("审查") || raw.contains("PR", ignoreCase = true) -> "代码变更审查"
            raw.contains("巡检") || raw.contains("运维") || raw.contains("容器") -> "服务健康巡检"
            raw.contains("简报") || raw.contains("日报") -> "自动摘要与推送"
            else -> "专职执行队友"
        }
        val shortName = when {
            isDispatcher -> "任务幕僚长"
            raw.contains("巡检") || raw.contains("告警") -> "巡检值守官"
            raw.contains("简报") || raw.contains("日报") -> "自动简报官"
            raw.contains("审查") -> "变更把关官"
            else -> raw.take(6).trim().ifEmpty { "AI 队友" }
        }
        return createBot(
            name = shortName,
            roleTag = roleTitle,
            model = chosenModel,
            roleKind = if (isDispatcher) BotRoleKind.DISPATCHER else BotRoleKind.SPECIALIST,
            hostId = targetHost,
            permission = if (raw.contains("确认") || raw.contains("批准")) ModelPermission.APPROVAL else ModelPermission.AUTO_EDIT,
            cronLabel = cronMatch,
            soulPrompt = raw,
        )
    }

    fun createBotGroup(
        title: String,
        memberBotIds: List<String>,
        mode: GroupDiscussionMode = GroupDiscussionMode.PARALLEL,
        projectId: String? = null,
    ): BotConversation {
        val validMembers = memberBotIds.filter { botById(it) != null }.distinct().ifEmpty {
            bots.take(3).map { it.id }
        }
        val leadId = validMembers.first()
        val leadBot = botById(leadId)
        val cleanTitle = title.trim().ifEmpty {
            validMembers.take(2).mapNotNull { botById(it)?.name }.joinToString(" · ") + " 协同群"
        }
        val convId = nextUid("bconv_grp")
        val topicId = nextUid("topic")
        val initBubble = BotChatBubble(
            id = nextUid("bg_init"),
            isFromUser = false,
            text = "已创建协同群「$cleanTitle」（模式：**${mode.label}**）。发送消息或输入 `@` 点名队友即可开始协作。",
            timestamp = "刚刚",
            speakerBotId = leadId,
            engineBadge = leadBot?.model ?: "Claude 4.6 Opus",
        )
        val group = BotConversation(
            botId = leadId,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(),
            id = convId,
            title = cleanTitle,
            kind = BotConvKind.GROUP,
            memberBotIds = validMembers,
            hostId = leadBot?.hostId ?: "dev_macbook_host",
            projectId = projectId,
            discussionMode = mode,
            topics = mutableListOf(
                BotGroupTopic(
                    id = topicId,
                    title = "全部讨论",
                    messages = mutableListOf(initBubble),
                ),
            ),
            activeTopicId = topicId,
            orderSeq = nextBotOrderSeq(),
        )
        botConversations.add(0, group)
        syncBotConvUpsertRpc(group)
        activeDockId = CORE_BOT_ID
        activeBotSubTab = BotSubTab.MESSAGES
        openBotConversation(group.id, fromProfile = false)
        return group
    }

    private fun markBotConversationReadInPlace(
        conv: BotConversation,
        targetTopicId: String? = null,
        targetSideChatId: String? = null,
        highlightBubbleId: String? = null,
        forceScope: Boolean = false,
    ) {
        var clearedUnread = conv.unreadCount > 0
        var scopeChanged = false
        conv.unreadCount = 0
        if (conv.kind == BotConvKind.GROUP) {
            if (!targetTopicId.isNullOrBlank() && conv.topics.any { it.id == targetTopicId }) {
                if (conv.activeTopicId != targetTopicId) scopeChanged = true
                conv.activeTopicId = targetTopicId
            }
        } else if (forceScope) {
            val nextSide = targetSideChatId?.takeIf { id -> id.isNotBlank() && conv.sideChats.any { it.id == id } }
            if (conv.activeSideChatId != nextSide) scopeChanged = true
            conv.activeSideChatId = nextSide
        } else if (targetSideChatId != null) {
            val nextSide = targetSideChatId.takeIf { id -> id.isNotBlank() && conv.sideChats.any { it.id == id } }
            if (conv.activeSideChatId != nextSide) scopeChanged = true
            conv.activeSideChatId = nextSide
        } else if (highlightBubbleId != null) {
            val nextSide = targetTopicId?.takeIf { id -> conv.sideChats.any { it.id == id } }
            if (conv.activeSideChatId != nextSide) scopeChanged = true
            conv.activeSideChatId = nextSide
        }
        var clearedTopicId: String? = null
        var clearedSideId: String? = null
        if (conv.kind == BotConvKind.GROUP) {
            val activeTopic = conv.topics.firstOrNull { it.id == conv.activeTopicId }
            if (activeTopic != null) {
                if (activeTopic.hasUnread) clearedUnread = true
                activeTopic.hasUnread = false
                clearedTopicId = activeTopic.id
            }
        } else {
            val activeSide = conv.activeSideChat()
            if (activeSide != null) {
                if (activeSide.hasUnread) clearedUnread = true
                activeSide.hasUnread = false
                clearedSideId = activeSide.id
            }
        }
        val latestId = latestBotConvBubbleId(conv)
        val watermarkAdvanced = latestId.isNotEmpty() && conv.lastReadBubbleId != latestId
        recordBotConvReadWatermark(
            conv = conv,
            topicId = clearedTopicId,
            sideChatId = clearedSideId,
            pendingMarkRead = clearedUnread || watermarkAdvanced,
        )
        if (scopeChanged) {
            syncBotConvUpsertRpc(conv)
        }
        if (clearedUnread || watermarkAdvanced) {
            sendBotConvMarkReadRpc(
                conversationId = conv.id,
                topicId = clearedTopicId,
                sideChatId = clearedSideId,
            )
        }
    }

    fun openBotConversation(
        conversationId: String,
        fromProfile: Boolean = false,
        targetTopicId: String? = null,
        highlightBubbleId: String? = null,
        preserveActiveDock: Boolean = false,
        targetSideChatId: String? = null,
        forceScope: Boolean = false,
    ) {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return
        activeMiniProgram = null
        markBotConversationReadInPlace(
            conv = conv,
            targetTopicId = targetTopicId,
            targetSideChatId = targetSideChatId,
            highlightBubbleId = highlightBubbleId,
            forceScope = forceScope,
        )
        appContext?.let { ctx ->
            MiloStreamService.cancelAlertForTarget(
                ctx,
                targetType = "bot",
                targetId = conv.id,
                topicId = if (conv.kind == BotConvKind.GROUP) conv.activeTopicId.orEmpty() else "",
                sideChatId = if (conv.kind != BotConvKind.GROUP) conv.activeSideChatId.orEmpty() else "",
            )
        }
        if (fromProfile && activeDockId == DOCK_CHIEF_ID && conv.id == currentChiefConversationId()) {
            pendingBotJumpConvId = if (highlightBubbleId != null) conv.id else null
            pendingBotJumpBubbleId = highlightBubbleId
            if (highlightBubbleId == null) {
                botEntryScrollSeq += 1
            }
            botNavStack.clear()
            lastBotExitWasBack = true
            notifyChanged()
            return
        }
        if (!preserveActiveDock && !(fromProfile && botNavStack.isNotEmpty())) {
            clearPanelFeaturePreview()
            activeDockId = CORE_BOT_ID
        }
        pendingBotJumpConvId = if (highlightBubbleId != null) conv.id else null
        pendingBotJumpBubbleId = highlightBubbleId
        if (highlightBubbleId == null) {
            botEntryScrollSeq += 1
        }
        val nextEntry = BotNavEntry.Chat(conv.id)
        if (!fromProfile) {
            botNavStack.clear()
            botNavStack.addLast(nextEntry)
        } else {
            pruneInvalidBotNavStack()
            if (botNavStack.lastOrNull() != nextEntry) {
                botNavStack.addLast(nextEntry)
            }
        }
        lastBotExitWasBack = false
        notifyChanged()
    }

    fun resolveChiefBotId(): String? {
        return bots.firstOrNull { it.id == "bot_chief" }?.id
            ?: bots.firstOrNull { it.roleKind == BotRoleKind.DISPATCHER }?.id
    }

    fun resolveChiefBot(): BotContact? {
        val chiefId = resolveChiefBotId() ?: return null
        return botById(chiefId)
    }

    fun chiefAvatarStyleAndColor(): Pair<BotAvatarStyle, Int> {
        val chief = resolveChiefBot()
        return if (chief != null) {
            chief.avatarStyle to chief.avatarColor
        } else {
            BotAvatarStyle.WISE_OWL to 0xFF171922.toInt()
        }
    }

    fun currentChiefConversationId(): String? {
        val chiefId = resolveChiefBotId() ?: return null
        return botConversations.firstOrNull { it.kind == BotConvKind.DISPATCHER && it.botId == chiefId }?.id
            ?: botConversations.firstOrNull { it.kind != BotConvKind.GROUP && it.botId == chiefId }?.id
    }

    fun resolveChiefConversation(): BotConversation? {
        val chiefId = resolveChiefBotId() ?: return null
        return botConversations.firstOrNull { it.kind == BotConvKind.DISPATCHER && it.botId == chiefId }
            ?: botConversations.firstOrNull { it.kind != BotConvKind.GROUP && it.botId == chiefId }
            ?: ensurePrimaryBotConversation(chiefId)
    }

    fun chiefUnreadCount(): Int {
        val chiefId = resolveChiefBotId() ?: return 0
        val conv = botConversations.firstOrNull { it.kind == BotConvKind.DISPATCHER && it.botId == chiefId }
            ?: botConversations.firstOrNull { it.kind != BotConvKind.GROUP && it.botId == chiefId }
            ?: return 0
        return if (conv.isMuted) 0 else conv.unreadCount.coerceAtLeast(0)
    }

    fun chiefRunState(): BotRunState {
        val chiefId = resolveChiefBotId() ?: return BotRunState.IDLE
        val conv = botConversations.firstOrNull { it.kind == BotConvKind.DISPATCHER && it.botId == chiefId }
            ?: botConversations.firstOrNull { it.kind != BotConvKind.GROUP && it.botId == chiefId }
        if (conv != null && conv.runState != BotRunState.IDLE) return conv.runState
        return botById(chiefId)?.runState ?: BotRunState.IDLE
    }

    fun openChiefConversation(preserveActiveDock: Boolean = true): Boolean {
        val conv = resolveChiefConversation() ?: return false
        openBotConversation(conv.id, fromProfile = false, preserveActiveDock = preserveActiveDock)
        return true
    }

    fun startNewConversationWithBot(
        botId: String,
        title: String = "",
        fromProfile: Boolean = false,
        soulPrompt: String? = null,
    ): BotConversation? {
        val bot = botById(botId) ?: return null
        val sameBotCount = botConversations.count { it.kind != BotConvKind.GROUP && it.botId == botId }
        val resolvedTitle = title.trim().ifEmpty { "${bot.name} · 对话 #${sameBotCount + 1}" }
        val effectiveSoul = soulPrompt?.trim()?.takeIf { it.isNotEmpty() } ?: bot.soulPrompt
        val introText = if (!soulPrompt.isNullOrBlank() && soulPrompt.trim() != bot.soulPrompt && effectiveSoul.isNotEmpty()) {
            "已开启独立新会话 · 本次职责：$effectiveSoul"
        } else {
            "已开启独立新会话（沿用「${bot.name}」职责定义，上下文独立隔离）。"
        }
        val conv = BotConversation(
            botId = bot.id,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                BotChatBubble(
                    id = nextUid("bc_new"),
                    isFromUser = false,
                    text = introText,
                    timestamp = "刚刚",
                    speakerBotId = bot.id,
                    engineBadge = bot.model,
                ),
            ),
            id = nextUid("bconv"),
            title = resolvedTitle,
            kind = if (bot.roleKind == BotRoleKind.DISPATCHER) BotConvKind.DISPATCHER else BotConvKind.DIRECT,
            memberBotIds = listOf(bot.id),
            hostId = bot.hostId,
            runState = BotRunState.IDLE,
            orderSeq = nextBotOrderSeq(),
            soulPrompt = effectiveSoul,
        )
        botConversations.add(0, conv)
        syncBotConvUpsertRpc(conv)
        openBotConversation(conv.id, fromProfile = fromProfile)
        return conv
    }

    fun openBotProfile(botId: String, fromChat: Boolean = false) {
        if (botById(botId) == null) return
        markActiveForegroundTargetsReadIfNeeded(notify = false)
        pruneInvalidBotNavStack()
        val entry = BotNavEntry.BotProfile(botId)
        val top = botNavStack.lastOrNull()
        when {
            fromChat && top is BotNavEntry.Chat -> {
                botNavStack.addLast(entry)
            }
            fromChat && activeDockId == DOCK_CHIEF_ID && top == null -> {
                botNavStack.addLast(entry)
            }
            !fromChat && top is BotNavEntry.GroupProfile -> {
                botNavStack.addLast(entry)
            }
            else -> {
                clearPanelFeaturePreview()
                activeDockId = CORE_BOT_ID
                botNavStack.clear()
                botNavStack.addLast(entry)
            }
        }
        lastBotExitWasBack = false
        notifyChanged()
    }

    fun openBotGroupProfile(conversationId: String, fromChat: Boolean = true) {
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind == BotConvKind.GROUP } ?: return
        markActiveForegroundTargetsReadIfNeeded(notify = false)
        pruneInvalidBotNavStack()
        val entry = BotNavEntry.GroupProfile(conv.id)
        if (fromChat && botNavStack.lastOrNull() is BotNavEntry.Chat) {
            botNavStack.addLast(entry)
        } else {
            clearPanelFeaturePreview()
            activeDockId = CORE_BOT_ID
            botNavStack.clear()
            botNavStack.addLast(entry)
        }
        lastBotExitWasBack = false
        notifyChanged()
    }

    fun openCreateBotPage() {
        markActiveForegroundTargetsReadIfNeeded(notify = false)
        clearPanelFeaturePreview()
        activeDockId = CORE_BOT_ID
        botNavStack.clear()
        botNavStack.addLast(BotNavEntry.Form(BotOverlayForm.CREATE_BOT))
        lastBotExitWasBack = false
        notifyChanged()
    }

    fun openCreateGroupPage() {
        markActiveForegroundTargetsReadIfNeeded(notify = false)
        clearPanelFeaturePreview()
        activeDockId = CORE_BOT_ID
        botNavStack.clear()
        botNavStack.addLast(BotNavEntry.Form(BotOverlayForm.CREATE_GROUP))
        lastBotExitWasBack = false
        notifyChanged()
    }

    fun navigateBackInBotStack(): Boolean {
        pruneInvalidBotNavStack()
        if (botNavStack.isEmpty()) return false
        val outgoing = botNavStack.lastOrNull()
        if (outgoing is BotNavEntry.Chat && isAppInForeground) {
            botConversations.firstOrNull { it.id == outgoing.conversationId }?.let { conv ->
                markBotConversationReadInPlace(conv)
                appContext?.let { ctx ->
                    MiloStreamService.cancelAlertForTarget(
                        ctx,
                        targetType = "bot",
                        targetId = conv.id,
                        topicId = if (conv.kind == BotConvKind.GROUP) conv.activeTopicId.orEmpty() else "",
                        sideChatId = if (conv.kind != BotConvKind.GROUP) conv.activeSideChatId.orEmpty() else "",
                    )
                }
            }
        }
        botNavStack.removeLast()
        pruneInvalidBotNavStack()
        markActiveForegroundTargetsReadIfNeeded(notify = false)
        lastBotExitWasBack = true
        notifyChanged()
        return true
    }

    fun ensurePrimaryBotConversation(botId: String): BotConversation? {
        val bot = bots.firstOrNull { it.id == botId } ?: return null
        val existing = botConversations.firstOrNull { it.kind != BotConvKind.GROUP && it.botId == botId }
        if (existing != null) return existing
        val created = BotConversation(
            botId = bot.id,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                BotChatBubble(
                    id = nextUid("bc_auto"),
                    isFromUser = false,
                    text = "我是 ${bot.name}（${hostById(bot.hostId)?.name ?: "宿主机"} · ${bot.model}），有什么需要处理的？",
                    timestamp = "刚刚",
                    speakerBotId = bot.id,
                    engineBadge = bot.model,
                ),
            ),
            id = nextUid("bconv"),
            title = bot.name,
            kind = if (bot.roleKind == BotRoleKind.DISPATCHER) BotConvKind.DISPATCHER else BotConvKind.DIRECT,
            memberBotIds = listOf(bot.id),
            hostId = bot.hostId,
            orderSeq = nextBotOrderSeq(),
            soulPrompt = bot.soulPrompt,
        )
        botConversations.add(0, created)
        syncBotConvUpsertRpc(created)
        return created
    }

    fun openBotChat(botId: String) {
        val conv = ensurePrimaryBotConversation(botId) ?: return
        openBotConversation(conv.id, fromProfile = false)
    }

    fun openBotMainOrSideChat(
        botId: String,
        sideChatId: String? = null,
        fromProfile: Boolean = true,
    ): BotConversation? {
        val conv = ensurePrimaryBotConversation(botId) ?: return null
        val targetSide = sideChatId?.takeIf { id -> conv.sideChats.any { it.id == id } }
        openBotConversation(conv.id, fromProfile = fromProfile, targetSideChatId = targetSide, forceScope = true)
        return conv
    }

    fun setGroupDiscussionMode(conversationId: String, mode: GroupDiscussionMode) {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return
        if (conv.kind != BotConvKind.GROUP || conv.discussionMode == mode) return
        conv.discussionMode = mode
        syncBotConvUpsertRpc(conv)
        notifyChanged()
    }

    fun selectGroupTopic(conversationId: String, topicId: String) {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return
        val topic = conv.topics.firstOrNull { it.id == topicId } ?: return
        val scopeChanged = conv.activeTopicId != topic.id
        val hadUnread = topic.hasUnread || conv.unreadCount > 0
        conv.activeTopicId = topic.id
        topic.hasUnread = false
        conv.unreadCount = 0
        val latestId = latestBotConvBubbleId(conv)
        val watermarkAdvanced = latestId.isNotEmpty() && conv.lastReadBubbleId != latestId
        recordBotConvReadWatermark(conv, topicId = topic.id, pendingMarkRead = hadUnread || watermarkAdvanced)
        if (scopeChanged) {
            syncBotConvUpsertRpc(conv)
        }
        if (hadUnread || watermarkAdvanced) {
            sendBotConvMarkReadRpc(conv.id, topicId = topic.id)
        }
        appContext?.let { ctx ->
            MiloStreamService.cancelAlertForTarget(ctx, targetType = "bot", targetId = conv.id, topicId = topic.id)
        }
        notifyChanged()
    }

    fun createGroupTopic(conversationId: String, title: String): BotGroupTopic? {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return null
        val clean = title.trim().ifEmpty { "话题 #${conv.topics.size + 1}" }
        val leadId = conv.memberBotIds.firstOrNull() ?: conv.botId
        val topic = BotGroupTopic(
            id = nextUid("topic"),
            title = clean,
            messages = mutableListOf(
                BotChatBubble(
                    id = nextUid("bt_init"),
                    isFromUser = false,
                    text = "已开启群内话题 **#$clean**（沿用当前群组成员，上下文与草稿独立保存）。",
                    timestamp = "刚刚",
                    speakerBotId = leadId,
                    engineBadge = botById(leadId)?.model ?: "Claude 4.6 Opus",
                ),
            ),
        )
        conv.topics.add(topic)
        conv.activeTopicId = topic.id
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return topic
    }

    fun selectBotSideChat(conversationId: String, sideChatId: String?) {
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind != BotConvKind.GROUP } ?: return
        val targetSide = if (sideChatId != null) conv.sideChats.firstOrNull { it.id == sideChatId } ?: return else null
        val hadUnread = targetSide?.hasUnread == true || conv.unreadCount > 0
        targetSide?.hasUnread = false
        conv.unreadCount = 0
        val scopeChanged = conv.activeSideChatId != sideChatId
        conv.activeSideChatId = sideChatId
        val latestId = latestBotConvBubbleId(conv)
        val watermarkAdvanced = latestId.isNotEmpty() && conv.lastReadBubbleId != latestId
        recordBotConvReadWatermark(conv, sideChatId = sideChatId, pendingMarkRead = hadUnread || watermarkAdvanced)
        if (scopeChanged) {
            syncBotConvUpsertRpc(conv)
        }
        if (hadUnread || watermarkAdvanced) {
            sendBotConvMarkReadRpc(conv.id, sideChatId = sideChatId)
        }
        appContext?.let { ctx ->
            MiloStreamService.cancelAlertForTarget(ctx, targetType = "bot", targetId = conv.id, sideChatId = sideChatId.orEmpty())
        }
        if (!scopeChanged && !hadUnread && !watermarkAdvanced) return
        notifyChanged()
    }

    fun createBotSideChat(
        conversationId: String,
        title: String,
        soulPrompt: String = "",
    ): BotSideChat? = addBotSideChatInternal(conversationId, title, soulPrompt, notify = true)

    private fun addBotSideChatInternal(
        conversationId: String,
        title: String,
        soulPrompt: String,
        notify: Boolean,
    ): BotSideChat? {
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind != BotConvKind.GROUP } ?: return null
        val clean = title.trim().ifEmpty { "旁聊 #${conv.sideChats.size + 1}" }
        val bot = botById(conv.botId)
        val modelName = conv.sessionModelOverride ?: bot?.model ?: "Claude 4.6 Opus"
        val side = BotSideChat(
            id = nextUid("side"),
            title = clean,
            messages = mutableListOf(
                BotChatBubble(
                    id = nextUid("bs_init"),
                    isFromUser = false,
                    text = "已开启旁聊 **#$clean**（独立临时上下文，不计入主聊记忆）。",
                    timestamp = "刚刚",
                    speakerBotId = conv.botId,
                    engineBadge = modelName,
                ),
            ),
            soulPrompt = soulPrompt.trim(),
        )
        conv.sideChats.add(side)
        conv.activeSideChatId = side.id
        syncBotConvUpsertRpc(conv)
        if (notify) notifyChanged()
        return side
    }

    fun createBotSideChatForBot(
        botId: String,
        title: String = "",
        fromProfile: Boolean = false,
        soulPrompt: String = "",
    ): BotSideChat? {
        val conv = ensurePrimaryBotConversation(botId) ?: return null
        val side = addBotSideChatInternal(conv.id, title, soulPrompt, notify = false) ?: return null
        openBotConversation(conv.id, fromProfile = fromProfile)
        return side
    }

    fun createBotSideChatInProfile(
        botId: String,
        title: String = "",
        soulPrompt: String = "",
    ): BotSideChat? {
        val conv = ensurePrimaryBotConversation(botId) ?: return null
        return addBotSideChatInternal(conv.id, title, soulPrompt, notify = true)
    }

    fun moveBotSideChat(conversationId: String, fromIndex: Int, toIndex: Int): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind != BotConvKind.GROUP } ?: return false
        if (fromIndex !in conv.sideChats.indices || toIndex !in conv.sideChats.indices) return false
        if (fromIndex != toIndex) {
            val moved = conv.sideChats.removeAt(fromIndex)
            conv.sideChats.add(toIndex, moved)
        }
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return true
    }

    fun renameBotSideChat(conversationId: String, sideChatId: String, newTitle: String): Boolean {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return false
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind != BotConvKind.GROUP } ?: return false
        val side = conv.sideChats.firstOrNull { it.id == sideChatId } ?: return false
        side.title = clean
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return true
    }

    fun deleteBotSideChat(conversationId: String, sideChatId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind != BotConvKind.GROUP } ?: return false
        val idx = conv.sideChats.indexOfFirst { it.id == sideChatId }
        if (idx < 0) return false
        conv.sideChats.removeAt(idx)
        if (conv.activeSideChatId == sideChatId) {
            conv.activeSideChatId = conv.sideChats.getOrNull(idx.coerceAtMost(conv.sideChats.lastIndex))?.id
        }
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return true
    }

    private fun clearGroupSessionOverrides(conv: BotConversation): Boolean {
        if (conv.kind != BotConvKind.GROUP) return false
        var changed = false
        if (conv.sessionProviderOverride != null) {
            conv.sessionProviderOverride = null
            changed = true
        }
        if (conv.sessionModelOverride != null) {
            conv.sessionModelOverride = null
            changed = true
        }
        if (conv.sessionEffortOverride != null) {
            conv.sessionEffortOverride = null
            changed = true
        }
        if (conv.sessionPermissionOverride != null) {
            conv.sessionPermissionOverride = null
            changed = true
        }
        if (conv.sessionFastModeOverride != null) {
            conv.sessionFastModeOverride = null
            changed = true
        }
        return changed
    }

    fun currentBotConversationModelConfig(conversationId: String): SessionModelConfig {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return currentSessionModelConfig()
        val bot = botById(conv.botId)
        val allowOverride = conv.kind != BotConvKind.GROUP
        val model = (if (allowOverride) conv.sessionModelOverride else null) ?: bot?.model ?: defaultModelName
        val provider = (if (allowOverride) conv.sessionProviderOverride else null)
            ?: modelOptionFor(bot?.providerName ?: defaultProviderName, model)?.provider
            ?: bot?.providerName
            ?: defaultProviderName
        val effort = coerceEffortForModel(
            provider,
            model,
            (if (allowOverride) conv.sessionEffortOverride else null) ?: bot?.effort ?: defaultReasoningEffort,
        )
        val perm = (if (allowOverride) conv.sessionPermissionOverride else null) ?: bot?.permission ?: ModelPermission.APPROVAL
        val fast = (if (allowOverride) conv.sessionFastModeOverride else null) ?: bot?.fastMode ?: false
        return SessionModelConfig(
            providerName = provider,
            modelName = model,
            reasoningEffort = effort,
            permission = perm,
            fastMode = fast,
        )
    }

    fun setBotConversationModelConfig(
        conversationId: String,
        providerName: String,
        modelName: String,
        effort: ReasoningEffort,
        permission: ModelPermission,
        fastMode: Boolean,
    ): SessionModelConfig {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return currentSessionModelConfig()
        if (conv.kind == BotConvKind.GROUP) {
            if (clearGroupSessionOverrides(conv)) {
                syncBotConvUpsertRpc(conv)
                notifyChanged()
            }
            return currentBotConversationModelConfig(conversationId)
        }
        val matchedOpt = modelOptionFor(providerName, modelName)
        val resolvedProv = matchedOpt?.provider ?: providerName
        val resolvedEffort = coerceEffortForModel(resolvedProv, modelName, effort)
        conv.sessionProviderOverride = resolvedProv
        conv.sessionModelOverride = modelName
        conv.sessionEffortOverride = resolvedEffort
        conv.sessionPermissionOverride = permission
        conv.sessionFastModeOverride = fastMode
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return currentBotConversationModelConfig(conversationId)
    }

    fun updateBotConversationDraft(conversationId: String, draft: String) {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return
        if (conv.currentDraft() != draft) {
            conv.updateCurrentDraft(draft)
            BotPersistence.scheduleSave()
        }
    }

    fun setBotConversationModelOverride(
        conversationId: String,
        modelName: String?,
        effort: ReasoningEffort? = null,
    ) {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return
        if (conv.kind == BotConvKind.GROUP) {
            if (clearGroupSessionOverrides(conv)) {
                syncBotConvUpsertRpc(conv)
                notifyChanged()
            }
            return
        }
        conv.sessionModelOverride = modelName
        conv.sessionEffortOverride = effort
        syncBotConvUpsertRpc(conv)
        notifyChanged()
    }

    fun toggleBotConversationPinned(conversationId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        conv.isPinned = !conv.isPinned
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return conv.isPinned
    }

    fun toggleBotConversationMuted(conversationId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        conv.isMuted = !conv.isMuted
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return conv.isMuted
    }

    fun resetBotConversationContext(conversationId: String) {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return
        conv.activeMessages().add(
            BotChatBubble(
                id = nextUid("b_reset"),
                isFromUser = false,
                text = "已重置引擎上下文（/reset）· 界面历史记录与人设保留",
                timestamp = "刚刚",
                isContextResetMarker = true,
            ),
        )
        conv.lastTime = "刚刚"
        conv.orderSeq = nextBotOrderSeq()
        syncBotConvUpsertRpc(conv)
        notifyChanged()
    }

    fun stopBotConversationRun(conversationId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        if (!conv.runState.canStop) return false
        val directRun = botStreams.remove(conversationId)
        directRun?.cancel()
        if (directRun != null) {
            clearStreamingTextBuffer("bm:$conversationId:")
            clearStreamingTextBuffer("bt:$conversationId:")
        }
        conv.runState = BotRunState.IDLE
        conv.liveStatusText = null
        conv.liveEmoji = null
        conv.liveAction = null
        conv.liveEye = null
        for (i in conv.tickets.indices) {
            if (conv.tickets[i].status == BotTicketStatus.RUNNING) {
                conv.tickets[i] = conv.tickets[i].copy(
                    status = BotTicketStatus.DONE,
                    summary = "已手动停止",
                )
            }
        }
        for (bIdx in bots.indices) {
            val b = bots[bIdx]
            val matchesConv = b.id == conv.botId || (conv.kind == BotConvKind.GROUP && b.id in conv.memberBotIds)
            if (matchesConv && b.runState.canStop) {
                val stillRunningElsewhere = botConversations.any { other ->
                    other.id != conv.id &&
                        other.runState.canStop &&
                        (other.botId == b.id || (other.kind == BotConvKind.GROUP && b.id in other.memberBotIds))
                }
                if (!stillRunningElsewhere) {
                    bots[bIdx] = b.copy(
                        runState = if (!b.cronLabel.isNullOrBlank()) BotRunState.SCHEDULED_WATCH else BotRunState.IDLE,
                        statusText = "${hostById(b.hostId)?.name ?: "宿主机"} · 已停止",
                    )
                }
            }
        }
        // bot.stop cancels the conversation, even if the user switched topics.
        fun rejectPending(messages: MutableList<BotChatBubble>) {
            for (i in messages.indices) {
                val card = messages[i].approvalCard ?: continue
                if (card.decision == ApprovalDecision.PENDING) {
                    messages[i] = messages[i].copy(approvalCard = card.copy(decision = ApprovalDecision.REJECTED))
                }
            }
        }
        rejectPending(conv.messages)
        conv.topics.forEach { rejectPending(it.messages) }
        conv.sideChats.forEach { rejectPending(it.messages) }
        val stopMsgs = botStreamMessages.remove(conversationId) ?: conv.activeMessages()
        for (mi in stopMsgs.indices) {
            val m = stopMsgs[mi]
            if (m.reactions.any { !it.isFromUser }) {
                stopMsgs[mi] = m.copy(reactions = m.reactions.filter { it.isFromUser })
            }
        }
        val lastRealIdx = stopMsgs.indexOfLast { !it.isContextResetMarker }
        if (directRun != null) {
            for (mi in stopMsgs.indices) {
                val m = stopMsgs[mi]
                if (!m.isFromUser && m.deliveryStatus == BotDeliveryStatus.REPLYING) {
                    stopMsgs[mi] = m.copy(deliveryStatus = BotDeliveryStatus.INTERRUPTED)
                }
            }
        } else if (lastRealIdx >= 0) {
            val last = stopMsgs[lastRealIdx]
            if (!last.isFromUser && last.deliveryStatus != BotDeliveryStatus.INTERRUPTED) {
                stopMsgs[lastRealIdx] = last.copy(deliveryStatus = BotDeliveryStatus.INTERRUPTED)
            }
        }
        stopMsgs.add(
            BotChatBubble(
                id = nextUid("b_stop"),
                isFromUser = false,
                text = "已停止生成",
                timestamp = "刚刚",
                isContextResetMarker = true,
            ),
        )
        conv.lastTime = "刚刚"
        if (directRun == null && MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("bot.stop", JSONObject().apply { put("conversationId", conversationId) })
        }
        notifyChanged()
        return true
    }

    private const val STEER_PREFIX = "[引导当前任务] "

    internal var activeRemoteHostVersion: String = ""

    internal fun remoteHostSupportsNativeBotQuoteContext(): Boolean =
        com.nexusai.app.model.isMiloVersionAtLeast(activeRemoteHostVersion, 2, 35, 14)

    private fun isOutOfBandBotBubble(b: BotChatBubble): Boolean {
        if (!b.proactiveKind.isNullOrBlank()) return true
        val id = b.id.trim()
        if (id.startsWith("ba_pr") ||
            id.startsWith("ba_rt") ||
            id.startsWith("ba_tk") ||
            id.startsWith("ba_btk") ||
            id.startsWith("bu_fw")
        ) {
            return true
        }
        return b.forwardRecord != null
    }

    private fun isProactiveNegativeReplyOption(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        return lower.contains("少推这类") || lower.contains("少发这类") ||
            lower.contains("别推这类") || lower.contains("不感兴趣") ||
            lower.contains("less like this")
    }

    private fun cleanupOrphanedReplyingBubbles(msgs: MutableList<BotChatBubble>, keepBubbleId: String? = null) {
        val it = msgs.listIterator()
        while (it.hasNext()) {
            val b = it.next()
            if (!b.isFromUser && b.id != keepBubbleId && b.deliveryStatus == BotDeliveryStatus.REPLYING) {
                if (b.text.isBlank() &&
                    b.thinkingText.isNullOrBlank() &&
                    b.processSteps.isEmpty() &&
                    b.attachments.isEmpty() &&
                    b.approvalCard == null &&
                    b.questionCard == null &&
                    b.takeoverCard == null &&
                    b.runDiffCard == null
                ) {
                    it.remove()
                } else {
                    it.set(b.copy(deliveryStatus = BotDeliveryStatus.INTERRUPTED, activityLabel = null))
                }
            }
        }
    }

    /**
     * Builds a backward-compatible `<milo_ref_context>...</milo_ref_context>` envelope for
     * un-upgraded (`< 2.35.14`) remote `milod` servers so even legacy hosts immediately pass the
     * full quoted original text and proactive/out-of-band card bodies to the underlying CLI/API model.
     */
    internal fun buildLegacyRemoteRefContextEnvelope(
        userText: String,
        conv: BotConversation,
        scopeMsgs: List<BotChatBubble>,
        excludeUserBubbleId: String? = null,
        excludeBotBubbleId: String? = null,
        replyQuote: BotReplyQuote? = null,
    ): String {
        val cleanUser = com.nexusai.app.model.stripMiloRefContext(userText).trim()
        val blocks = mutableListOf<String>()

        var endIdx = scopeMsgs.size
        if (!excludeUserBubbleId.isNullOrBlank()) {
            val foundIdx = scopeMsgs.indexOfLast { it.id == excludeUserBubbleId }
            if (foundIdx >= 0) endIdx = foundIdx
        }
        val quotedId = replyQuote?.bubbleId?.trim().orEmpty()
        val oob = mutableListOf<BotChatBubble>()
        for (i in (endIdx - 1) downTo 0) {
            val b = scopeMsgs[i]
            if (b.id == excludeUserBubbleId || b.id == excludeBotBubbleId) continue
            if (b.isContextResetMarker) break
            if (!b.isFromUser && !isOutOfBandBotBubble(b) && b.deliveryStatus == BotDeliveryStatus.REPLIED) {
                break
            }
            if (isOutOfBandBotBubble(b) || b.isFromUser) {
                if (quotedId.isNotEmpty() && b.id == quotedId) continue
                oob.add(b)
                if (oob.size >= 8) break
            }
        }
        if (oob.isNotEmpty()) {
            oob.reverse()
            val botName = botById(conv.botId)?.name?.takeIf { it.isNotBlank() } ?: conv.title.ifBlank { "助手" }
            val sb = StringBuilder()
            sb.append("[会话增量上下文同步：以下消息是在上一轮已完成会话之后新增的主动消息、转发记录或尚未完成的提问，当前会话历史尚未包含其原文，请结合这些原文回应用户]\n")
            var hasEntry = false
            for (b in oob) {
                var body = formatBotBubbleBodyForModel(b).take(2000)
                if (b.isFromUser && b.replyQuote != null && b.replyQuote.bubbleId.trim() != quotedId) {
                    body = formatBotBubbleForModelContext(b, scopeMsgs, conv).take(2400)
                }
                if (body.isBlank()) continue
                hasEntry = true
                when {
                    b.isFromUser && (b.forwardRecord != null || b.id.startsWith("bu_fw")) ->
                        sb.append("- 用户刚才转发进对话的记录：\n")
                    b.isFromUser ->
                        sb.append("- 用户上一条尚未执行完的消息：\n")
                    !b.proactiveKind.isNullOrBlank() || b.id.startsWith("ba_pr") -> {
                        val badge = com.nexusai.app.model.localizedProactiveKindBadge(b.proactiveKind)
                            ?.replace(Regex("""^[^\p{L}\p{N}]+\s*"""), "")
                            ?.takeIf { it.isNotBlank() } ?: "主动消息"
                        sb.append("- 你（$botName）刚才主动发给用户的消息（$badge）：\n")
                    }
                    b.id.startsWith("ba_rt") ->
                        sb.append("- 你（$botName）刚才发送给用户的定时巡检提醒：\n")
                    else ->
                        sb.append("- 你（$botName）刚才发送的系统消息：\n")
                }
                body.replace("\r\n", "\n").split('\n').forEach { line ->
                    sb.append("  > ").append(line).append('\n')
                }
            }
            if (hasEntry) {
                blocks.add(sb.toString().trimEnd('\n'))
            }
        }

        if (replyQuote != null) {
            val synthetic = BotChatBubble(
                id = excludeUserBubbleId ?: "bu_tmp",
                isFromUser = true,
                text = "",
                timestamp = "刚刚",
                replyQuote = replyQuote,
            )
            val quoteOnly = formatBotBubbleForModelContext(synthetic, scopeMsgs, conv).trim()
            if (quoteOnly.isNotEmpty()) {
                blocks.add(quoteOnly)
            }
        }

        if (blocks.isEmpty()) return cleanUser
        return buildString {
            append(com.nexusai.app.model.MILO_REF_CONTEXT_OPEN).append('\n')
            append(blocks.joinToString("\n\n")).append('\n')
            append(com.nexusai.app.model.MILO_REF_CONTEXT_CLOSE)
            if (cleanUser.isNotEmpty()) {
                append('\n').append(cleanUser)
            }
        }
    }

    /** Re-send a user message that failed to deliver: drop the failed bubble and send it again at the bottom. */
    fun resendFailedBotBubble(conversationId: String, bubbleId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val msgs = conv.activeMessages()
        val idx = msgs.indexOfFirst { it.id == bubbleId }
        if (idx < 0) return false
        val failed = msgs[idx]
        if (!failed.isFromUser || failed.deliveryStatus != BotDeliveryStatus.FAILED) return false
        msgs.removeAt(idx)
        val cleanFailed = com.nexusai.app.model.stripMiloRefContext(failed.text)
        val isSteer = cleanFailed.startsWith(STEER_PREFIX)
        sendBotConversationMessage(
            conversationId = conversationId,
            text = cleanFailed.removePrefix(STEER_PREFIX),
            miniProgramTag = failed.miniProgramTag,
            asSteer = isSteer,
            attachments = failed.attachments,
            replyQuote = failed.replyQuote,
        )
        return true
    }

    fun findBotBubbleInConversation(conv: BotConversation, bubbleId: String): BotChatBubble? {
        val bid = bubbleId.trim()
        if (bid.isEmpty()) return null
        conv.activeMessages().lastOrNull { it.id == bid }?.let { return it }
        conv.messages.lastOrNull { it.id == bid }?.let { return it }
        for (tp in conv.topics) {
            tp.messages.lastOrNull { it.id == bid }?.let { return it }
        }
        for (sc in conv.sideChats) {
            sc.messages.lastOrNull { it.id == bid }?.let { return it }
        }
        return null
    }

    internal fun formatBotBubbleBodyForModel(b: BotChatBubble): String {
        var body = com.nexusai.app.model.stripMiloRefContext(b.text).trim()
        val fw = b.forwardRecord
        if (fw != null && fw.lines.isNotEmpty()) {
            val title = fw.title.trim().ifEmpty { "聊天记录" }
            val linesText = fw.lines.take(30).mapNotNull { it.trim().takeIf { l -> l.isNotEmpty() } }
                .joinToString("\n") { "- $it" }
            val suffix = if (fw.lines.size > 30) "\n…（共 ${fw.lines.size} 条）" else ""
            val fwBlock = "[转发聊天记录 · $title]\n$linesText$suffix".take(1800)
            body = if (body.isEmpty() || body == "[聊天记录] $title") fwBlock else "$body\n\n$fwBlock"
        }
        val qc = b.questionCard
        if (!b.isFromUser && qc != null && qc.question.isNotBlank()) {
            val opts = if (qc.options.isNotEmpty()) "（选项：${qc.options.joinToString(" / ")}）" else ""
            val chosen = qc.selectedOption?.takeIf { it.isNotBlank() }?.let { "，用户已选：$it" }.orEmpty()
            val qLine = "[附确认问题：${qc.question.trim()}$opts$chosen]"
            body = if (body.isEmpty()) qLine else "$body\n$qLine"
        }
        if (body.isEmpty() && b.attachments.isNotEmpty()) {
            val names = b.attachments.mapNotNull { it.name.trim().takeIf { n -> n.isNotEmpty() } }
            if (names.isNotEmpty()) {
                body = "[附件：${names.joinToString("、")}]"
            }
        }
        return body
    }

    internal fun formatBotBubbleForModelContext(
        b: BotChatBubble,
        scopeMsgs: List<BotChatBubble>,
        conv: BotConversation,
    ): String {
        val baseBody = formatBotBubbleBodyForModel(b)
        val rq = b.replyQuote ?: return baseBody
        val target = scopeMsgs.lastOrNull { it.id == rq.bubbleId.trim() }
            ?: findBotBubbleInConversation(conv, rq.bubbleId)
        val rawSender = rq.senderName.trim()
        val sender = when {
            rawSender == "我" || rawSender.equals("Me", ignoreCase = true) -> "用户"
            rawSender.isNotEmpty() -> rawSender
            target != null -> if (target.isFromUser) "用户" else {
                val spkId = target.speakerBotId ?: if (conv.kind != BotConvKind.GROUP) conv.botId else null
                spkId?.let { botById(it)?.name } ?: conv.title.ifBlank { "助手" }
            }
            else -> ""
        }
        val originTag = when {
            target != null && (!target.proactiveKind.isNullOrBlank() || target.id.startsWith("ba_pr")) -> {
                val badge = com.nexusai.app.model.localizedProactiveKindBadge(target.proactiveKind)
                    ?.replace(Regex("""^[^\p{L}\p{N}]+\s*"""), "")
                    ?.takeIf { it.isNotBlank() } ?: "主动消息"
                "（主动消息 · $badge）"
            }
            target != null && target.id.startsWith("ba_rt") -> "（定时巡检消息）"
            else -> ""
        }
        val quotedText = if (target != null) {
            val full = formatBotBubbleBodyForModel(target).take(2400)
            val exc = rq.excerpt.trim()
            val normFull = full.replace("**", "").replace("`", "").replace(Regex("""\s+"""), " ")
            val normExc = exc.removeSuffix("…").removeSuffix("...").replace("**", "").replace("`", "").replace(Regex("""\s+"""), " ").trim()
            if (normExc.isNotEmpty() && !normFull.contains(normExc)) {
                if (full.isEmpty()) exc else "$full\n[引用焦点：$exc]"
            } else {
                full
            }
        } else {
            rq.excerpt.trim()
        }
        if (quotedText.isEmpty() && sender.isEmpty()) return baseBody
        val sb = StringBuilder()
        if (sender.isNotEmpty()) {
            sb.append("[引用回复 ").append(sender).append(originTag).append(" 的原文]\n")
        } else {
            sb.append("[引用回复原文").append(originTag).append("]\n")
        }
        if (quotedText.isNotEmpty()) {
            quotedText.replace("\r\n", "\n").split('\n').forEach { line ->
                sb.append("> ").append(line).append('\n')
            }
        }
        if (baseBody.isNotBlank()) {
            sb.append('\n').append(baseBody)
        }
        return sb.toString().trimEnd('\n')
    }

    /** Regenerate an interrupted / failed assistant reply from the nearest preceding user prompt. */
    fun retryBotReply(conversationId: String, bubbleId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val msgs = conv.activeMessages()
        val idx = msgs.indexOfFirst { it.id == bubbleId }
        if (idx < 0) return false
        val target = msgs[idx]
        if (target.isFromUser) return false
        if (target.deliveryStatus != BotDeliveryStatus.INTERRUPTED && target.deliveryStatus != BotDeliveryStatus.FAILED) return false
        var promptIdx = idx - 1
        while (promptIdx >= 0 && (!msgs[promptIdx].isFromUser || msgs[promptIdx].isContextResetMarker)) promptIdx--
        val prompt = msgs.getOrNull(promptIdx) ?: return false
        msgs.removeAt(idx)
        val cleanPromptText = com.nexusai.app.model.stripMiloRefContext(prompt.text)
        val isSteer = cleanPromptText.startsWith(STEER_PREFIX)
        val trimmed = cleanPromptText.removePrefix(STEER_PREFIX).trim()
        val attachSummary = prompt.attachments.joinToString("、") { "${it.kind.label}「${it.name}」" }
        if (MiloRemoteClient.isConnected) {
            if (conv.kind == BotConvKind.GROUP) {
                clearGroupSessionOverrides(conv)
            }
            cleanupOrphanedReplyingBubbles(msgs)
            val bBubbleId = nextUid("ba")
            val leadBot = botById(conv.botId)
            if (conv.kind != BotConvKind.GROUP) {
                msgs.add(
                    BotChatBubble(
                        id = bBubbleId,
                        isFromUser = false,
                        text = "",
                        timestamp = "刚刚",
                        speakerBotId = conv.botId,
                        engineBadge = conv.sessionModelOverride ?: leadBot?.model ?: "Claude 4.6 Opus",
                        deliveryStatus = BotDeliveryStatus.REPLYING,
                    ),
                )
            }
            conv.runState = BotRunState.RUNNING
            conv.liveStatusText = if (conv.kind == BotConvKind.GROUP) null else "已读"
            conv.liveEmoji = if (conv.kind == BotConvKind.GROUP) null else "👀"
            conv.liveAction = if (conv.kind == BotConvKind.GROUP) null else "perk_up"
            conv.liveEye = null
            conv.lastTime = "刚刚"
            conv.updatedAtMs = System.currentTimeMillis()
            conv.orderSeq = nextBotOrderSeq()
            val wireReadyAtts = prompt.attachments.map { toWireAttachment(it) }
            val wireConv = copyBotConversationWithWireAttachments(conv, prompt.id, null, wireReadyAtts)
            val targetTopicId = if (conv.kind == BotConvKind.GROUP) conv.activeTopicId else null
            val targetSideId = if (conv.kind != BotConvKind.GROUP) conv.activeSideChat()?.id else null
            val wirePromptText = if (remoteHostSupportsNativeBotQuoteContext()) {
                trimmed
            } else {
                buildLegacyRemoteRefContextEnvelope(
                    userText = trimmed,
                    conv = conv,
                    scopeMsgs = msgs,
                    excludeUserBubbleId = prompt.id,
                    excludeBotBubbleId = bBubbleId,
                    replyQuote = prompt.replyQuote,
                )
            }
            MiloRemoteClient.fireRPC(
                "bot.send",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("conversation", MiloWireCodec.encodeBotConversation(wireConv))
                    put("text", wirePromptText)
                    put("userBubbleId", prompt.id)
                    put("botBubbleId", bBubbleId)
                    targetTopicId?.takeIf { it.isNotBlank() }?.let { put("topicId", it) }
                    targetSideId?.takeIf { it.isNotBlank() }?.let { put("sideChatId", it) }
                    if (prompt.miniProgramTag != null) put("miniProgramTag", prompt.miniProgramTag)
                    put("asSteer", isSteer)
                    put("attachments", JSONArray().apply { wireReadyAtts.forEach { put(MiloWireCodec.encodeAttachment(it)) } })
                    prompt.replyQuote?.let { put("replyQuote", MiloWireCodec.encodeReplyQuote(it)) }
                },
            )
            notifyChanged()
            return true
        }
        appendBotReplies(
            conv = conv,
            trimmed = trimmed,
            effectivePrompt = trimmed.ifEmpty { attachSummary },
            attachSummary = attachSummary,
            attachments = prompt.attachments,
            miniProgramTag = prompt.miniProgramTag,
            asSteer = isSteer,
            replyQuote = prompt.replyQuote,
            activeMsgs = msgs,
        )
        conv.lastTime = "刚刚"
        conv.orderSeq = nextBotOrderSeq()
        notifyChanged()
        return true
    }

    fun renameBot(botId: String, newName: String): Boolean {
        val clean = newName.trim()
        if (clean.isEmpty()) return false
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        if (old.name == clean) return true
        bots[idx] = old.copy(
            name = clean,
            avatarGlyph = clean.first().toString(),
        )
        syncBotUpsertRpc(bots[idx])
        botConversations.forEach { conv ->
            if (conv.kind != BotConvKind.GROUP && conv.botId == botId && !conv.hasCustomTitle) {
                if (conv.title == old.name || conv.title.isBlank()) {
                    conv.title = clean
                    syncBotConvUpsertRpc(conv)
                } else if (conv.title.startsWith("${old.name} · ")) {
                    conv.title = clean + conv.title.removePrefix(old.name)
                    syncBotConvUpsertRpc(conv)
                }
            }
        }
        notifyChanged()
        return true
    }

    fun canDeleteBot(botId: String): Boolean =
        botId != "bot_chief" && bots.size > 1 && bots.any { it.id == botId }

    private fun idleOrWatchStateForBot(bot: BotContact?): BotRunState =
        if (!bot?.cronLabel.isNullOrBlank()) BotRunState.SCHEDULED_WATCH else BotRunState.IDLE

    private fun messagesBucketForSide(conv: BotConversation, sideChatId: String?): MutableList<BotChatBubble> =
        if (sideChatId != null) {
            conv.sideChats.firstOrNull { it.id == sideChatId }?.messages ?: conv.messages
        } else {
            conv.messages
        }

    private fun reconcileBotConversationRunState(conv: BotConversation) {
        val allBubbles = buildList {
            addAll(conv.messages)
            conv.sideChats.forEach { addAll(it.messages) }
            conv.topics.forEach { addAll(it.messages) }
        }
        val shouldReset = when (conv.runState) {
            BotRunState.APPROVAL_PAUSED ->
                allBubbles.none { it.approvalCard != null && it.approvalCard.decision == ApprovalDecision.PENDING }
            BotRunState.QUESTION_PENDING ->
                allBubbles.none { it.questionCard != null && it.questionCard.selectedOption == null }
            BotRunState.TAKEOVER_REQUIRED ->
                allBubbles.none { it.takeoverCard != null && !it.takeoverCard.isResolved }
            else -> false
        }
        if (shouldReset) {
            val fallbackState = if (conv.kind == BotConvKind.GROUP) BotRunState.IDLE else idleOrWatchStateForBot(botById(conv.botId))
            conv.runState = fallbackState
            if (conv.kind != BotConvKind.GROUP) {
                val bIdx = bots.indexOfFirst { it.id == conv.botId }
                if (bIdx >= 0) {
                    val b = bots[bIdx]
                    val busyElsewhere = botConversations.any { other ->
                        other.id != conv.id &&
                            other.botId == b.id &&
                            other.runState != BotRunState.IDLE &&
                            other.runState != BotRunState.SCHEDULED_WATCH
                    }
                    if (!busyElsewhere) {
                        bots[bIdx] = b.copy(
                            runState = fallbackState,
                            statusText = "${hostById(b.hostId)?.name ?: "宿主机"} · ${fallbackState.label}",
                        )
                    }
                }
            }
        }
    }

    fun deleteBot(botId: String): Boolean {
        if (!canDeleteBot(botId)) return false
        val prevTop = botNavStack.lastOrNull()
        bots.removeAll { it.id == botId }
        val removedDirectConvIds = botConversations.filter { it.kind != BotConvKind.GROUP && it.botId == botId }.map { it.id }
        botConversations.removeAll { it.kind != BotConvKind.GROUP && it.botId == botId }
        val removedGroupIds = mutableListOf<String>()
        val updatedGroups = mutableListOf<BotConversation>()
        val iterator = botConversations.listIterator()
        while (iterator.hasNext()) {
            val conv = iterator.next()
            if (conv.kind == BotConvKind.GROUP && botId in conv.memberBotIds) {
                val nextMembers = conv.memberBotIds.filter { it != botId }
                if (nextMembers.isEmpty()) {
                    removedGroupIds.add(conv.id)
                    iterator.remove()
                } else if (conv.botId == botId) {
                    val updated = conv.copy(botId = nextMembers.first(), memberBotIds = nextMembers)
                    iterator.set(updated)
                    updatedGroups.add(updated)
                } else {
                    conv.memberBotIds = nextMembers
                    updatedGroups.add(conv)
                }
            }
        }
        bots.forEach { peer ->
            if (peer.authorizedPeerIds.remove(botId)) {
                syncBotUpsertRpc(peer)
            }
        }
        syncBotDeleteRpc(botId)
        removedDirectConvIds.forEach { syncBotConvDeleteRpc(it) }
        removedGroupIds.forEach { syncBotConvDeleteRpc(it) }
        updatedGroups.forEach { syncBotConvUpsertRpc(it) }
        pruneInvalidBotNavStack()
        if (activeDockId == DOCK_CHIEF_ID && currentChiefConversationId() == null) {
            resolveChiefConversation()
        }
        if (prevTop != null && botNavStack.lastOrNull() != prevTop) {
            lastBotExitWasBack = true
        }
        notifyChanged()
        return true
    }

    fun renameBotConversation(conversationId: String, newTitle: String): Boolean {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return false
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        conv.title = clean
        conv.hasCustomTitle = true
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return true
    }

    fun toggleBotConversationUnread(conversationId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val nextUnread = if (conv.unreadCount > 0) 0 else 1
        conv.unreadCount = nextUnread
        if (nextUnread == 0) {
            conv.topics.forEach { it.hasUnread = false }
            conv.sideChats.forEach { it.hasUnread = false }
            recordBotConvReadWatermark(conv, clearAllScopes = true, pendingMarkRead = true)
            sendBotConvMarkReadRpc(conv.id, clearAllScopes = true)
        } else {
            conv.lastReadBubbleId = ""
            clearBotConvReadWatermark(conv.id)
            sendBotConvSetUnreadRpc(conv.id, nextUnread)
        }
        notifyChanged()
        return conv.unreadCount > 0
    }

    fun clearBotConversationMessages(conversationId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        conv.activeMessages().clear()
        if (!conv.isInSideChat && (conv.kind != BotConvKind.GROUP || conv.topics.isEmpty() || conv.topics.all { it.messages.isEmpty() })) {
            conv.messages.clear()
        }
        val activeSideId = conv.activeSideChat()?.id
        if (conv.kind == BotConvKind.GROUP) {
            conv.queuedPrompts.clear()
            conv.topics.firstOrNull { it.id == conv.activeTopicId }?.hasUnread = false
        } else if (activeSideId != null) {
            conv.queuedPrompts.removeAll { it.sideChatId == activeSideId }
            conv.activeSideChat()?.hasUnread = false
        } else {
            conv.queuedPrompts.removeAll { it.sideChatId == null }
        }
        reconcileBotConversationRunState(conv)
        if (conv.runState == BotRunState.RUNNING && conv.queuedPrompts.isEmpty()) {
            conv.runState = if (conv.kind == BotConvKind.GROUP) BotRunState.IDLE else idleOrWatchStateForBot(botById(conv.botId))
        }
        conv.unreadCount = 0
        conv.lastTime = "刚刚"
        conv.updatedAtMs = System.currentTimeMillis()
        if (!MiloRemoteClient.isConnected) {
            conv.messageSeq += 1L
        }
        recordBotConvReadWatermark(conv, clearAllScopes = true, pendingMarkRead = true)
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("botConv.upsert", MiloWireCodec.encodeBotConversation(conv))
        }
        sendBotConvMarkReadRpc(conv.id, clearAllScopes = true)
        notifyChanged()
        return true
    }

    fun clearBotChatHistory(botId: String): Boolean {
        val bot = botById(botId) ?: return false
        val fallbackState = idleOrWatchStateForBot(bot)
        botConversations.forEach { conv ->
            if (conv.kind != BotConvKind.GROUP && conv.botId == botId) {
                conv.messages.clear()
                conv.sideChats.forEach { side ->
                    side.messages.clear()
                    side.hasUnread = false
                }
                conv.queuedPrompts.clear()
                conv.runState = fallbackState
                conv.unreadCount = 0
                conv.lastTime = "刚刚"
                conv.updatedAtMs = System.currentTimeMillis()
                if (!MiloRemoteClient.isConnected) {
                    conv.messageSeq += 1L
                }
                recordBotConvReadWatermark(conv, clearAllScopes = true, pendingMarkRead = true)
                syncBotConvUpsertRpc(conv)
                sendBotConvMarkReadRpc(conv.id, clearAllScopes = true)
            }
        }
        val bIdx = bots.indexOfFirst { it.id == botId }
        if (bIdx >= 0 && bots[bIdx].runState != fallbackState) {
            bots[bIdx] = bots[bIdx].copy(
                runState = fallbackState,
                statusText = "${hostById(bots[bIdx].hostId)?.name ?: "宿主机"} · ${fallbackState.label}",
            )
            syncBotUpsertRpc(bots[bIdx])
        }
        notifyChanged()
        return true
    }

    fun clearGroupChatHistory(conversationId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind == BotConvKind.GROUP } ?: return false
        conv.messages.clear()
        conv.topics.forEach { topic ->
            topic.messages.clear()
            topic.hasUnread = false
        }
        conv.queuedPrompts.clear()
        conv.runState = BotRunState.IDLE
        conv.unreadCount = 0
        conv.lastTime = "刚刚"
        conv.updatedAtMs = System.currentTimeMillis()
        if (!MiloRemoteClient.isConnected) {
            conv.messageSeq += 1L
        }
        recordBotConvReadWatermark(conv, clearAllScopes = true, pendingMarkRead = true)
        syncBotConvUpsertRpc(conv)
        sendBotConvMarkReadRpc(conv.id, clearAllScopes = true)
        notifyChanged()
        return true
    }

    fun deleteBotConversation(conversationId: String): Boolean {
        val prevTop = botNavStack.lastOrNull()
        val removed = botConversations.removeAll { it.id == conversationId }
        if (!removed) return false
        clearBotConvReadWatermark(conversationId)
        syncBotConvDeleteRpc(conversationId)
        pruneInvalidBotNavStack()
        if (activeDockId == DOCK_CHIEF_ID && currentChiefConversationId() == null) {
            resolveChiefConversation()
        }
        if (prevTop != null && botNavStack.lastOrNull() != prevTop) {
            lastBotExitWasBack = true
        }
        notifyChanged()
        return true
    }

    /** "我" for the user, otherwise the speaking Bot (or the conversation's primary Bot). */
    fun botBubbleSenderName(conv: BotConversation, bubble: BotChatBubble): String {
        if (bubble.isFromUser) return "我"
        val bot = bubble.speakerBotId?.let { botById(it) } ?: botById(conv.botId)
        return bot?.name ?: "助手"
    }

    private val WHITESPACE_RUN_REGEX = Regex("""\s+""")

    /** Single-line plain text of a bubble for copy / forward previews (markdown markers stripped). */
    fun botBubblePlainText(bubble: BotChatBubble): String {
        bubble.forwardRecord?.let { return "[聊天记录] ${it.title}" }
        val cleanText = com.nexusai.app.ui.chat.ChatMarkdownRenderer.sanitizeRunawayMarkdownUrls(
            com.nexusai.app.model.stripMiloRefContext(bubble.text),
        )
        val plain = NotificationTextSanitizer.stripMarkdownForNotification(cleanText)
        if (plain.isNotEmpty()) return plain
        bubble.approvalCard?.let { return "[审批] ${it.title} · ${it.commandPreview}" }
        bubble.questionCard?.let { return "[待确认] ${it.question}" }
        bubble.takeoverCard?.let { return "[需接管] ${it.title} · ${it.detail}" }
        bubble.runDiffCard?.let { return "[代码变更] ${it.summary}" }
        return bubble.attachments.joinToString("、") { "[${it.kind.label}] ${it.name}" }.ifEmpty { "消息" }
    }

    fun botForwardRecordTitle(conv: BotConversation): String = when (conv.kind) {
        BotConvKind.GROUP -> "群聊「${conversationDisplayName(conv)}」的聊天记录"
        else -> "我和${conversationDisplayName(conv)}的聊天记录"
    }

    /**
     * WeChat-style forward. [merged] packs several bubbles into one "聊天记录" card; otherwise each bubble
     * is re-sent one by one. Forwarded content is delivered as the user's own messages and never wakes a Bot.
     * Returns the number of conversations that received the forward.
     */
    fun forwardBotBubbles(
        sourceConversationId: String,
        bubbleIds: List<String>,
        targetConversationIds: List<String>,
        merged: Boolean,
        leaveMessage: String = "",
    ): Int {
        val source = botConversations.firstOrNull { it.id == sourceConversationId } ?: return 0
        val idSet = bubbleIds.toSet()
        val picked = source.activeMessages().filter { it.id in idSet && !it.isContextResetMarker }
        if (picked.isEmpty()) return 0
        val targets = targetConversationIds.distinct().mapNotNull { id -> botConversations.firstOrNull { it.id == id } }
        if (targets.isEmpty()) return 0
        val note = leaveMessage.trim()
        val record = if (merged && picked.size > 1) {
            BotForwardRecord(
                title = botForwardRecordTitle(source),
                lines = picked.map { "${botBubbleSenderName(source, it)}：${botBubblePlainText(it)}" },
            )
        } else {
            null
        }
        targets.forEach { target ->
            val msgs = if (target.kind == BotConvKind.GROUP) target.activeMessages() else target.messages
            if (record != null) {
                msgs.add(
                    BotChatBubble(
                        id = nextUid("bu_fw"),
                        isFromUser = true,
                        text = "[聊天记录] ${record.title}",
                        timestamp = "刚刚",
                        forwardRecord = record,
                    ),
                )
            } else {
                picked.forEach { b ->
                    val resolvedText = if (b.text.isBlank() && b.attachments.isEmpty() && b.forwardRecord == null) {
                        botBubblePlainText(b)
                    } else {
                        b.text
                    }
                    msgs.add(
                        BotChatBubble(
                            id = nextUid("bu_fw"),
                            isFromUser = true,
                            text = resolvedText,
                            timestamp = "刚刚",
                            attachments = b.attachments.toList(),
                            forwardRecord = b.forwardRecord,
                        ),
                    )
                }
            }
            if (note.isNotEmpty()) {
                msgs.add(BotChatBubble(id = nextUid("bu"), isFromUser = true, text = note, timestamp = "刚刚"))
            }
            target.lastTime = "刚刚"
            target.orderSeq = nextBotOrderSeq()
            if (!MiloRemoteClient.isConnected) {
                target.messageSeq += 1L
            }
            syncBotConvUpsertRpc(target)
        }
        notifyChanged()
        return targets.size
    }

    /** Removes the given bubbles from the conversation's currently visible thread. */
    fun deleteBotBubbles(conversationId: String, bubbleIds: Collection<String>): Int {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return 0
        val idSet = bubbleIds.toSet()
        val msgs = conv.activeMessages()
        val before = msgs.size
        msgs.removeAll { it.id in idSet }
        val removed = before - msgs.size
        if (removed > 0) {
            conv.queuedPrompts.removeAll { it.bubbleId != null && it.bubbleId in idSet }
            if (!MiloRemoteClient.isConnected) {
                conv.messageSeq += 1L
            }
            reconcileBotConversationRunState(conv)
            syncBotConvUpsertRpc(conv)
            notifyChanged()
        }
        return removed
    }

    fun updateGroupMembers(conversationId: String, memberBotIds: List<String>): Boolean {
        val idx = botConversations.indexOfFirst { it.id == conversationId && it.kind == BotConvKind.GROUP }
        if (idx < 0) return false
        val valid = memberBotIds.filter { botById(it) != null }.distinct()
        if (valid.isEmpty()) return false
        val conv = botConversations[idx]
        if (conv.botId !in valid) {
            botConversations[idx] = conv.copy(botId = valid.first(), memberBotIds = valid)
        } else {
            conv.memberBotIds = valid
        }
        syncBotConvUpsertRpc(botConversations[idx])
        notifyChanged()
        return true
    }

    fun renameGroupTopic(conversationId: String, topicId: String, newTitle: String): Boolean {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return false
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind == BotConvKind.GROUP } ?: return false
        val topic = conv.topics.firstOrNull { it.id == topicId } ?: return false
        topic.title = clean
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return true
    }

    fun deleteGroupTopic(conversationId: String, topicId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId && it.kind == BotConvKind.GROUP } ?: return false
        if (conv.topics.size <= 1) return false
        val removed = conv.topics.removeAll { it.id == topicId }
        if (!removed) return false
        if (conv.activeTopicId == topicId) {
            conv.activeTopicId = conv.topics.firstOrNull()?.id
        }
        syncBotConvUpsertRpc(conv)
        notifyChanged()
        return true
    }

    private fun hasDirectApiKeyForBotConversation(ctx: android.content.Context, conv: BotConversation): Boolean {
        if (conv.kind == BotConvKind.GROUP) {
            val members = conv.memberBotIds.mapNotNull { botById(it) }
            return members.any { m ->
                val mModel = m.model.ifBlank { defaultModelName }
                val mProv = modelOptionFor(m.providerName.ifBlank { defaultProviderName }, mModel)?.provider
                    ?: m.providerName.ifBlank { defaultProviderName }
                MobileDirectApiClient.hasProviderKey(ctx, mProv)
            }
        }
        val resolvedCfg = currentBotConversationModelConfig(conv.id)
        return MobileDirectApiClient.hasProviderKey(ctx, resolvedCfg.providerName)
    }

    fun sendBotConversationMessage(
        conversationId: String,
        text: String,
        miniProgramTag: String? = null,
        asSteer: Boolean = false,
        attachments: List<ComposerAttachment> = emptyList(),
        replyQuote: BotReplyQuote? = null,
    ): Boolean {
        val trimmed = text.trim()
        val resolvedAttachments = resolveStagedAttachments(attachments)
        if (trimmed.isEmpty() && resolvedAttachments.isEmpty()) return false
        if (hasFailedAttachments(resolvedAttachments)) {
            lastToastMessage = "有附件上传失败，请点击重试或移除后再发送"
            notifyChanged()
            return false
        }
        if (hasUploadingAttachments(resolvedAttachments)) {
            lastToastMessage = "附件正在上传中，请等待上传完成后再发送"
            notifyChanged()
            return false
        }
        val cleanLocalAttachments = resolvedAttachments.map {
            it.copy(uploadStatus = AttachmentUploadStatus.IDLE, uploadProgress = 0f, uploadedBytes = 0L, uploadError = null, uploadId = null)
        }
        val wireReadyAttachments = resolvedAttachments.map { toWireAttachment(it) }
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        com.nexusai.app.runtime.LiveBrowserManager.clearManualExpandOverrides()

        if (cleanLocalAttachments.isEmpty() && trimmed.equals("/reset", ignoreCase = true)) {
            conv.updateCurrentDraft("")
            resetBotConversationContext(conversationId)
            return true
        }

        if (!MiloRemoteClient.isConnected) {
            val ctx = appContext
            val isRemoteBacked = loadedWorkspaceServerId != null || ctx != null || MiloRemoteClient.getSavedPairedHosts().isNotEmpty()
            val canUseDirect = ctx != null && conv.runState != BotRunState.RUNNING && hasDirectApiKeyForBotConversation(ctx, conv)
            if (isRemoteBacked && !canUseDirect) {
                lastToastMessage = L(
                    "未连接电脑，未发送，已保留内容和附件，请重新连接",
                    "Not connected; not sent — draft and attachments preserved",
                )
                notifyChanged(persistChat = false, persistBot = false)
                return false
            }
        }

        val originHostSid = loadedWorkspaceServerId
        val targetTopicId = if (conv.kind == BotConvKind.GROUP) conv.activeTopicId else null
        val targetSideId = if (conv.kind != BotConvKind.GROUP) conv.activeSideChat()?.id else null
        val activeMsgs = conv.activeMessages()
        conv.updateCurrentDraft("")
        val attachSummary = cleanLocalAttachments.joinToString("、") { "${it.kind.label}「${it.name}」" }
        val effectivePrompt = trimmed.ifEmpty { attachSummary }

        // If conversation is busy running and user did not choose Steer, queue the prompt safely
        if (conv.kind != BotConvKind.GROUP && conv.runState == BotRunState.RUNNING && !asSteer && miniProgramTag == null) {
            val qId = nextUid("qp")
            val qBubbleId = nextUid("bu_q")
            val activeSideId = targetSideId
            conv.queuedPrompts.add(
                BotQueuedPrompt(
                    id = qId,
                    text = effectivePrompt,
                    createdAt = "刚刚",
                    isLockedDispatched = false,
                    bubbleId = qBubbleId,
                    sideChatId = activeSideId,
                    attachments = cleanLocalAttachments,
                    replyQuote = replyQuote,
                ),
            )
            val pinReactions = if (conv.botId.isNotEmpty()) {
                listOf(BotBubbleReaction(emoji = "📌", actorId = conv.botId, isFromUser = false))
            } else {
                emptyList()
            }
            activeMsgs.add(
                BotChatBubble(
                    id = qBubbleId,
                    isFromUser = true,
                    text = trimmed,
                    timestamp = "刚刚",
                    deliveryStatus = BotDeliveryStatus.QUEUED,
                    reactions = pinReactions,
                    attachments = cleanLocalAttachments,
                    replyQuote = replyQuote,
                ),
            )
            conv.lastTime = "刚刚"
            conv.unreadCount = 0
            conv.orderSeq = nextBotOrderSeq()
            if (MiloRemoteClient.isConnected) {
                val dispatchQueuedBotRpc: (BotConversation, List<ComposerAttachment>) -> Unit = { wireConv, finalAtts ->
                    val queuedWireText = if (remoteHostSupportsNativeBotQuoteContext()) {
                        trimmed
                    } else {
                        val curScopeMsgs = resolveBotTargetBucket(wireConv, targetTopicId, activeSideId)
                        buildLegacyRemoteRefContextEnvelope(
                            userText = trimmed,
                            conv = wireConv,
                            scopeMsgs = curScopeMsgs,
                            excludeUserBubbleId = qBubbleId,
                            replyQuote = replyQuote,
                        )
                    }
                    MiloRemoteClient.fireRPC(
                        "bot.send",
                        JSONObject().apply {
                            put("conversationId", conversationId)
                            put("conversation", MiloWireCodec.encodeBotConversation(wireConv))
                            put("text", queuedWireText)
                            put("userBubbleId", qBubbleId)
                            wireConv.activeTopicId?.takeIf { it.isNotBlank() }?.let { put("topicId", it) }
                            activeSideId?.takeIf { it.isNotBlank() }?.let { put("sideChatId", it) }
                            put("attachments", JSONArray().apply { finalAtts.forEach { put(MiloWireCodec.encodeAttachment(it)) } })
                            replyQuote?.let { put("replyQuote", MiloWireCodec.encodeReplyQuote(it)) }
                        },
                    )
                }
                val ctx = appContext
                if (ctx != null && needsRemoteUpload(cleanLocalAttachments)) {
                    Thread {
                        val batch = uploadAttachmentsPreservingLocal(ctx, cleanLocalAttachments)
                        postToMain {
                            if (originHostSid != loadedWorkspaceServerId) return@postToMain
                            val cNow = botConversations.firstOrNull { it.id == conversationId } ?: return@postToMain
                            if (batch.failedNames.isNotEmpty()) {
                                cNow.queuedPrompts.removeAll { it.id == qId }
                                resolveBotTargetBucket(cNow, targetTopicId, activeSideId).removeAll { it.id == qBubbleId }
                                lastToastMessage = "附件上传失败：${batch.failedNames.joinToString("、")}"
                                notifyChanged()
                                return@postToMain
                            }
                            val qi = cNow.queuedPrompts.indexOfFirst { it.id == qId }
                            if (qi >= 0) {
                                cNow.queuedPrompts[qi] = cNow.queuedPrompts[qi].copy(attachments = batch.localAtts)
                            }
                            val bucket = resolveBotTargetBucket(cNow, targetTopicId, activeSideId)
                            val bi = bucket.indexOfFirst { it.id == qBubbleId }
                            if (bi >= 0) {
                                bucket[bi] = bucket[bi].copy(attachments = batch.localAtts)
                            }
                            notifyChanged()
                            val wireConv = copyBotConversationWithWireAttachments(cNow, qBubbleId, qId, batch.wireAtts)
                            dispatchQueuedBotRpc(wireConv, batch.wireAtts)
                        }
                    }.start()
                } else {
                    val wireConv = copyBotConversationWithWireAttachments(conv, qBubbleId, qId, wireReadyAttachments)
                    dispatchQueuedBotRpc(wireConv, wireReadyAttachments)
                }
            }
            notifyChanged()
            return true
        }

        val uBubbleId = nextUid("bu")
        if (MiloRemoteClient.isConnected) {
            cleanupOrphanedReplyingBubbles(activeMsgs)
        }
        activeMsgs.add(
            BotChatBubble(
                id = uBubbleId,
                isFromUser = true,
                text = if (asSteer && trimmed.isNotEmpty()) "[引导当前任务] $trimmed" else trimmed,
                timestamp = "刚刚",
                miniProgramTag = miniProgramTag,
                deliveryStatus = if (MiloRemoteClient.isConnected) BotDeliveryStatus.SENT else BotDeliveryStatus.REPLIED,
                attachments = cleanLocalAttachments,
                replyQuote = replyQuote,
            ),
        )
        if (MiloRemoteClient.isConnected) {
            if (conv.kind == BotConvKind.GROUP) {
                clearGroupSessionOverrides(conv)
            }
            val bBubbleId = nextUid("ba")
            val leadBot = botById(conv.botId)
            if (conv.kind != BotConvKind.GROUP) {
                activeMsgs.add(
                    BotChatBubble(
                        id = bBubbleId,
                        isFromUser = false,
                        text = "",
                        timestamp = "刚刚",
                        speakerBotId = conv.botId,
                        engineBadge = conv.sessionModelOverride ?: leadBot?.model ?: "Claude 4.6 Opus",
                        deliveryStatus = BotDeliveryStatus.REPLYING,
                    ),
                )
            }
            conv.runState = BotRunState.RUNNING
            conv.liveStatusText = if (conv.kind == BotConvKind.GROUP) null else "已读"
            conv.liveEmoji = if (conv.kind == BotConvKind.GROUP) null else "👀"
            conv.liveAction = if (conv.kind == BotConvKind.GROUP) null else "perk_up"
            conv.liveEye = null
            conv.lastTime = "刚刚"
            conv.updatedAtMs = System.currentTimeMillis()
            conv.unreadCount = 0
            conv.orderSeq = nextBotOrderSeq()
            recordBotConvReadWatermark(
                conv = conv,
                topicId = targetTopicId,
                sideChatId = targetSideId,
                pendingMarkRead = false,
            )
            val dispatchBotRpc: (BotConversation, List<ComposerAttachment>) -> Unit = { wireConv, finalAtts ->
                val wireSendText = if (remoteHostSupportsNativeBotQuoteContext()) {
                    trimmed
                } else {
                    val curScopeMsgs = resolveBotTargetBucket(wireConv, targetTopicId, targetSideId)
                    buildLegacyRemoteRefContextEnvelope(
                        userText = trimmed,
                        conv = wireConv,
                        scopeMsgs = curScopeMsgs,
                        excludeUserBubbleId = uBubbleId,
                        excludeBotBubbleId = bBubbleId,
                        replyQuote = replyQuote,
                    )
                }
                MiloRemoteClient.fireRPC(
                    "bot.send",
                    JSONObject().apply {
                        put("conversationId", conversationId)
                        put("conversation", MiloWireCodec.encodeBotConversation(wireConv))
                        put("text", wireSendText)
                        put("userBubbleId", uBubbleId)
                        put("botBubbleId", bBubbleId)
                        wireConv.activeTopicId?.takeIf { it.isNotBlank() }?.let { put("topicId", it) }
                        targetSideId?.takeIf { it.isNotBlank() }?.let { put("sideChatId", it) }
                        if (miniProgramTag != null) put("miniProgramTag", miniProgramTag)
                        put("asSteer", asSteer)
                        put("attachments", JSONArray().apply { finalAtts.forEach { put(MiloWireCodec.encodeAttachment(it)) } })
                        replyQuote?.let { put("replyQuote", MiloWireCodec.encodeReplyQuote(it)) }
                    },
                )
            }
            val ctx = appContext
            if (ctx != null && needsRemoteUpload(cleanLocalAttachments)) {
                Thread {
                    val batch = uploadAttachmentsPreservingLocal(ctx, cleanLocalAttachments)
                    postToMain {
                        if (originHostSid != loadedWorkspaceServerId) return@postToMain
                        val cNow = botConversations.firstOrNull { it.id == conversationId } ?: return@postToMain
                        val bucket = resolveBotTargetBucket(cNow, targetTopicId, targetSideId)
                        if (batch.failedNames.isNotEmpty()) {
                            val bi = bucket.indexOfFirst { it.id == bBubbleId }
                            if (bi >= 0) {
                                bucket[bi] = bucket[bi].copy(
                                    text = "⚠️ 附件上传失败（${batch.failedNames.joinToString("、")}），未发送到宿主机。",
                                    deliveryStatus = BotDeliveryStatus.REPLIED,
                                )
                            }
                            cNow.runState = BotRunState.IDLE
                            lastToastMessage = "附件上传失败：${batch.failedNames.joinToString("、")}"
                            notifyChanged()
                            return@postToMain
                        }
                        val ui = bucket.indexOfFirst { it.id == uBubbleId }
                        if (ui >= 0) {
                            bucket[ui] = bucket[ui].copy(attachments = batch.localAtts)
                            notifyChanged()
                        }
                        val wireConv = copyBotConversationWithWireAttachments(cNow, uBubbleId, null, batch.wireAtts)
                        dispatchBotRpc(wireConv, batch.wireAtts)
                    }
                }.start()
            } else {
                val wireConv = copyBotConversationWithWireAttachments(conv, uBubbleId, null, wireReadyAttachments)
                dispatchBotRpc(wireConv, wireReadyAttachments)
            }
            notifyChanged()
            return true
        }
        val realCtx = appContext
        if (realCtx != null) {
            if (conv.kind == BotConvKind.GROUP) {
                clearGroupSessionOverrides(conv)
                val members = conv.memberBotIds.mapNotNull { botById(it) }
                val mentionAll = effectivePrompt.contains("@全体成员") || effectivePrompt.contains("@全体")
                val mentioned = if (mentionAll) {
                    members
                } else {
                    members.filter { m ->
                        effectivePrompt.contains("@${m.name}") || effectivePrompt.contains(m.handle, ignoreCase = true)
                    }
                }
                val targets = when (conv.discussionMode) {
                    GroupDiscussionMode.MENTION_ONLY -> {
                        if (mentioned.isEmpty() && miniProgramTag == null) {
                            conv.lastTime = "刚刚"
                            conv.updatedAtMs = System.currentTimeMillis()
                            conv.unreadCount = 0
                            conv.orderSeq = nextBotOrderSeq()
                            notifyChanged()
                            return true
                        }
                        mentioned.ifEmpty { members.take(1) }
                    }
                    GroupDiscussionMode.PARALLEL -> mentioned.ifEmpty { members }
                    GroupDiscussionMode.ROUNDTABLE, GroupDiscussionMode.BLIND_REVIEW -> members
                }
                if (targets.isEmpty()) {
                    conv.lastTime = "刚刚"
                    conv.updatedAtMs = System.currentTimeMillis()
                    conv.unreadCount = 0
                    conv.orderSeq = nextBotOrderSeq()
                    notifyChanged()
                    return true
                }
                val historySnapshot = activeMsgs
                    .filter { !it.isContextResetMarker }
                    .mapNotNull { b ->
                        val formatted = formatBotBubbleForModelContext(b, activeMsgs, conv)
                        if (formatted.isBlank() && b.attachments.isEmpty()) {
                            null
                        } else {
                            (if (b.isFromUser) "user" else "assistant") to formatted
                        }
                    }
                val runnableTargets = mutableListOf<Triple<BotContact, String, String>>()
                targets.forEach { m ->
                    val mModel = m.model.ifBlank { defaultModelName }
                    val mProv = modelOptionFor(m.providerName.ifBlank { defaultProviderName }, mModel)?.provider
                        ?: m.providerName.ifBlank { defaultProviderName }
                    if (MobileDirectApiClient.hasProviderKey(realCtx, mProv)) {
                        runnableTargets.add(Triple(m, mProv, mModel))
                    } else {
                        activeMsgs.add(
                            BotChatBubble(
                                id = nextUid("ba"),
                                isFromUser = false,
                                text = "当前未连接到宿主机，且 ${m.name} 默认模型所属通道「$mProv」未配置移动端直连 API Key。请在「设置 → 主机」配对电脑，或在「设置 → 订阅与模型」填写 API Key。",
                                timestamp = "刚刚",
                                speakerBotId = m.id,
                                engineBadge = "未连接宿主机",
                                deliveryStatus = BotDeliveryStatus.REPLIED,
                            ),
                        )
                    }
                }
                conv.lastTime = "刚刚"
                conv.updatedAtMs = System.currentTimeMillis()
                conv.unreadCount = 0
                conv.orderSeq = nextBotOrderSeq()
                if (runnableTargets.isEmpty()) {
                    notifyChanged()
                    return true
                }
                conv.runState = BotRunState.RUNNING
                val planned = runnableTargets.map { (m, prov, mdl) ->
                    val bid = nextUid("ba")
                    activeMsgs.add(
                        BotChatBubble(
                            id = bid,
                            isFromUser = false,
                            text = "",
                            timestamp = "刚刚",
                            speakerBotId = m.id,
                            engineBadge = "$mdl · 移动端直连",
                            deliveryStatus = BotDeliveryStatus.REPLYING,
                        ),
                    )
                    Triple(Triple(m, prov, mdl), bid, buildString {
                        append(m.soulPrompt.ifBlank { "You are a helpful AI engineering teammate." })
                        if (m.memoryMarkdown.isNotBlank()) {
                            append("\n\n").append(m.memoryMarkdown)
                        }
                    })
                }
                val streamRun = beginDirectStream(conv.id, activeMsgs)
                notifyChanged()
                val directTopicId = conv.activeTopicId.orEmpty()
                val directSideId = conv.activeSideChatId.orEmpty()
                Thread {
                    for ((meta, bid, sys) in planned) {
                        if (streamRun.cancelled) break
                        val (_, mProv, mModel) = meta
                        val grpBatcher = DirectStreamBatcher(flushDelayMs = 28L) { thinkDelta, textDelta ->
                            if (streamRun.cancelled || originHostSid != loadedWorkspaceServerId) return@DirectStreamBatcher
                            val bi = if (activeMsgs.lastOrNull()?.id == bid) activeMsgs.lastIndex else activeMsgs.indexOfLast { it.id == bid }
                            if (bi >= 0) {
                                val cur = activeMsgs[bi]
                                val nextThink = if (thinkDelta.isNotEmpty()) {
                                    appendStreamingText("bt:${conv.id}:$bid", cur.thinkingText.orEmpty(), thinkDelta)
                                } else {
                                    cur.thinkingText
                                }
                                val nextText = if (textDelta.isNotEmpty()) {
                                    appendStreamingText("bm:${conv.id}:$bid", cur.text, textDelta)
                                } else {
                                    cur.text
                                }
                                activeMsgs[bi] = cur.copy(thinkingText = nextThink, text = nextText)
                                lastStreamingBotConvId = conv.id
                                lastStreamingBotBubbleId = bid
                                notifyStreamingChanged(chatDirty = false, botDirty = true)
                            }
                        }
                        val err = MobileDirectApiClient.streamChat(
                            context = realCtx,
                            provider = mProv,
                            model = mModel,
                            systemPrompt = sys,
                            messages = historySnapshot,
                            lastTurnAttachments = attachments,
                            streamRun = streamRun,
                            onModelConnected = {
                                postToMain {
                                    if (streamRun.cancelled || originHostSid != loadedWorkspaceServerId) return@postToMain
                                    dispatchTurnPhaseEvent(
                                        WireTurnPhaseEvent(
                                            targetType = "bot",
                                            phase = "connected",
                                            botConvId = conv.id,
                                            topicId = directTopicId,
                                            sideChatId = directSideId,
                                            bubbleId = bid,
                                        ),
                                    )
                                }
                            },
                            onThinkingDelta = { thinkChunk -> grpBatcher.appendThinking(thinkChunk) },
                            onChunk = { chunk -> grpBatcher.appendText(chunk) },
                        )
                        grpBatcher.flushNow()
                        postToMain {
                            clearStreamingTextBuffer("bt:${conv.id}:$bid")
                            clearStreamingTextBuffer("bm:${conv.id}:$bid")
                            if (streamRun.cancelled || originHostSid != loadedWorkspaceServerId) return@postToMain
                            val bi = activeMsgs.indexOfLast { it.id == bid }
                            if (bi >= 0) {
                                val cur = activeMsgs[bi]
                                val failed = err != null
                                activeMsgs[bi] = cur.copy(
                                    text = if (err != null) directFailureText(cur.text, err) else cur.text,
                                    deliveryStatus = if (failed) BotDeliveryStatus.FAILED else BotDeliveryStatus.REPLIED,
                                )
                            }
                            notifyChanged()
                        }
                    }
                    postToMain {
                        if (botStreams[conv.id] !== streamRun) return@postToMain
                        botStreams.remove(conv.id)
                        botStreamMessages.remove(conv.id)
                        if (originHostSid != loadedWorkspaceServerId) return@postToMain
                        conv.runState = BotRunState.IDLE
                        conv.lastTime = "刚刚"
                        conv.updatedAtMs = System.currentTimeMillis()
                        notifyChanged()
                    }
                }.start()
                return true
            }
            val leadBot = botById(conv.botId)
            val resolvedCfg = currentBotConversationModelConfig(conv.id)
            val targetProvider = resolvedCfg.providerName
            val targetModel = resolvedCfg.modelName
            if (MobileDirectApiClient.hasProviderKey(realCtx, targetProvider)) {
                val bBubbleId = nextUid("ba")
                val historySnapshot = activeMsgs
                    .filter { !it.isContextResetMarker }
                    .mapNotNull { b ->
                        val formatted = formatBotBubbleForModelContext(b, activeMsgs, conv)
                        if (formatted.isBlank() && b.attachments.isEmpty()) {
                            null
                        } else {
                            (if (b.isFromUser) "user" else "assistant") to formatted
                        }
                    }
                activeMsgs.add(
                    BotChatBubble(
                        id = bBubbleId,
                        isFromUser = false,
                        text = "",
                        timestamp = "刚刚",
                        speakerBotId = conv.botId,
                        engineBadge = "$targetModel · 移动端直连",
                        deliveryStatus = BotDeliveryStatus.REPLYING,
                    ),
                )
                conv.runState = BotRunState.RUNNING
                conv.lastTime = "刚刚"
                conv.updatedAtMs = System.currentTimeMillis()
                conv.unreadCount = 0
                conv.orderSeq = nextBotOrderSeq()
                val streamRun = beginDirectStream(conv.id, activeMsgs)
                notifyChanged()
                val directTopicId = conv.activeTopicId.orEmpty()
                val directSideId = conv.activeSideChatId.orEmpty()
                Thread {
                    val sys = buildString {
                        append(leadBot?.soulPrompt ?: "You are a helpful AI engineering teammate.")
                        if (!leadBot?.memoryMarkdown.isNullOrBlank()) {
                            append("\n\n").append(leadBot?.memoryMarkdown)
                        }
                    }
                    val directBatcher = DirectStreamBatcher(flushDelayMs = 28L) { thinkDelta, textDelta ->
                        if (streamRun.cancelled || originHostSid != loadedWorkspaceServerId) return@DirectStreamBatcher
                        val bi = if (activeMsgs.lastOrNull()?.id == bBubbleId) activeMsgs.lastIndex else activeMsgs.indexOfLast { it.id == bBubbleId }
                        if (bi >= 0) {
                            val cur = activeMsgs[bi]
                            val nextThink = if (thinkDelta.isNotEmpty()) {
                                appendStreamingText("bt:${conv.id}:$bBubbleId", cur.thinkingText.orEmpty(), thinkDelta)
                            } else {
                                cur.thinkingText
                            }
                            val nextText = if (textDelta.isNotEmpty()) {
                                appendStreamingText("bm:${conv.id}:$bBubbleId", cur.text, textDelta)
                            } else {
                                cur.text
                            }
                            activeMsgs[bi] = cur.copy(thinkingText = nextThink, text = nextText)
                            lastStreamingBotConvId = conv.id
                            lastStreamingBotBubbleId = bBubbleId
                            notifyStreamingChanged(chatDirty = false, botDirty = true)
                        }
                    }
                    val err = MobileDirectApiClient.streamChat(
                        context = realCtx,
                        provider = targetProvider,
                        model = targetModel,
                        systemPrompt = sys,
                        messages = historySnapshot,
                        lastTurnAttachments = attachments,
                        streamRun = streamRun,
                        onModelConnected = {
                            postToMain {
                                if (streamRun.cancelled || originHostSid != loadedWorkspaceServerId) return@postToMain
                                dispatchTurnPhaseEvent(
                                    WireTurnPhaseEvent(
                                        targetType = "bot",
                                        phase = "connected",
                                        botConvId = conv.id,
                                        topicId = directTopicId,
                                        sideChatId = directSideId,
                                        bubbleId = bBubbleId,
                                    ),
                                )
                            }
                        },
                        onThinkingDelta = { thinkChunk -> directBatcher.appendThinking(thinkChunk) },
                        onChunk = { chunk -> directBatcher.appendText(chunk) },
                    )
                    directBatcher.flushNow()
                    postToMain {
                        if (botStreams[conv.id] !== streamRun) return@postToMain
                        botStreams.remove(conv.id)
                        botStreamMessages.remove(conv.id)
                        clearStreamingTextBuffer("bt:${conv.id}:$bBubbleId")
                        clearStreamingTextBuffer("bm:${conv.id}:$bBubbleId")
                        if (originHostSid != loadedWorkspaceServerId) return@postToMain
                        val bi = activeMsgs.indexOfLast { it.id == bBubbleId }
                        if (bi >= 0) {
                            val cur = activeMsgs[bi]
                            val failed = err != null
                            activeMsgs[bi] = cur.copy(
                                text = if (err != null) directFailureText(cur.text, err) else cur.text,
                                deliveryStatus = if (failed) BotDeliveryStatus.FAILED else BotDeliveryStatus.REPLIED,
                            )
                        }
                        conv.runState = BotRunState.IDLE
                        conv.lastTime = "刚刚"
                        conv.updatedAtMs = System.currentTimeMillis()
                        notifyChanged()
                    }
                }.start()
            } else {
                activeMsgs.add(
                    BotChatBubble(
                        id = nextUid("ba"),
                        isFromUser = false,
                        text = "当前未连接到宿主机，且「$targetProvider」未配置移动端直连 API Key。请在「设置 → 主机」配对电脑，或在「设置 → 订阅与模型」填写 API Key。",
                        timestamp = "刚刚",
                        speakerBotId = conv.botId,
                        engineBadge = "未连接宿主机",
                        deliveryStatus = BotDeliveryStatus.REPLIED,
                    ),
                )
                conv.lastTime = "刚刚"
                conv.unreadCount = 0
                conv.orderSeq = nextBotOrderSeq()
                notifyChanged()
            }
            return true
        }
        appendBotReplies(
            conv = conv,
            trimmed = trimmed,
            effectivePrompt = effectivePrompt,
            attachSummary = attachSummary,
            attachments = attachments,
            miniProgramTag = miniProgramTag,
            asSteer = asSteer,
            replyQuote = replyQuote,
            activeMsgs = activeMsgs,
        )

        if (trimmed.isNotEmpty()) {
            when (conv.kind) {
                BotConvKind.DIRECT, BotConvKind.DISPATCHER -> {
                    if (!conv.isInSideChat) {
                        autoDistillToBotMemoryMd(conv.botId, trimmed)
                    }
                }
                BotConvKind.GROUP -> {
                    val members = conv.memberBotIds.mapNotNull { botById(it) }
                    val mentionAll = trimmed.contains("@全体成员") || trimmed.contains("@全体")
                    val mentioned = if (mentionAll) {
                        members
                    } else {
                        members.filter { m ->
                            trimmed.contains("@${m.name}") || trimmed.contains(m.handle, ignoreCase = true)
                        }
                    }
                    val targets = when {
                        mentioned.isNotEmpty() -> mentioned.map { it.id }
                        conv.discussionMode != GroupDiscussionMode.MENTION_ONLY -> listOf(conv.botId)
                        else -> emptyList()
                    }
                    targets.forEach { targetBotId -> autoDistillToBotMemoryMd(targetBotId, trimmed) }
                }
            }
        }

        conv.lastTime = "刚刚"
        conv.updatedAtMs = System.currentTimeMillis()
        conv.unreadCount = 0
        conv.orderSeq = nextBotOrderSeq()
        notifyChanged()
        return true
    }

    private fun appendBotReplies(
        conv: BotConversation,
        trimmed: String,
        effectivePrompt: String,
        attachSummary: String,
        attachments: List<ComposerAttachment>,
        miniProgramTag: String?,
        asSteer: Boolean,
        replyQuote: BotReplyQuote?,
        activeMsgs: MutableList<BotChatBubble>,
    ) {
        val bot = botById(conv.botId)
        val resolvedQuotedExcerpt = if (replyQuote != null) {
            val target = findBotBubbleInConversation(conv, replyQuote.bubbleId)
            val full = target?.let { formatBotBubbleBodyForModel(it).replace('\n', ' ').trim() }.orEmpty()
            (if (full.isNotEmpty()) full else replyQuote.excerpt).take(80)
        } else {
            ""
        }
        val quoteHint = if (replyQuote != null) {
            "关于你引用的「${replyQuote.senderName}：$resolvedQuotedExcerpt」，"
        } else {
            ""
        }

        when (conv.kind) {
            BotConvKind.GROUP -> {
                handleGroupMessageReply(conv, effectivePrompt, activeMsgs, miniProgramTag, quoteHint)
            }
            BotConvKind.DISPATCHER -> {
                val leadModel = conv.sessionModelOverride ?: bot?.model ?: "Claude 4.6 Opus"
                val t1 = BotTicketItem(nextUid("tk"), "拆解与方案核对：${effectivePrompt.take(12)}", "Claude Code", BotTicketStatus.DONE, "已完成上下文检索")
                val t2 = BotTicketItem(nextUid("tk"), "实施并运行静态验证", "Codex", BotTicketStatus.WAITING_ACCEPTANCE, "已产出可验收成果")
                conv.tickets.add(0, t2)
                conv.tickets.add(0, t1)
                activeMsgs.add(
                    BotChatBubble(
                        id = nextUid("ba"),
                        isFromUser = false,
                        text = """
                            ${quoteHint}已将目标 **「$effectivePrompt」** 拆解为新工单并委派本机 CLI：

                            - **工单 #1**（Claude Code）：已完成边界梳理
                            - **工单 #2**（Codex）：已产出候选方案
                        """.trimIndent(),
                        timestamp = "刚刚",
                        speakerBotId = conv.botId,
                        engineBadge = leadModel,
                        processSteps = listOf(
                            BotProcessStep(
                                title = "幕僚长工单拆解与派发",
                                command = "dispatcher split --engines claude,codex",
                                durationLabel = "0.9s",
                                outputLog = "Dispatched 2 tickets under ${bot?.workspacePath ?: "~/Workspace"}",
                            ),
                        ),
                    ),
                )
            }
            BotConvKind.DIRECT -> {
                val activeModel = conv.sessionModelOverride ?: bot?.model ?: "默认模型"
                val replyText = when {
                    miniProgramTag != null ->
                        "${quoteHint}已接收小程序「$miniProgramTag」回传结果，正在基于 **$activeModel** 延续当前上下文处理。"
                    asSteer ->
                        "${quoteHint}已按你的实时引导 **「$effectivePrompt」** 修正当前执行方向，继续在 `${hostById(conv.hostId)?.name ?: "宿主机"}` 推进。"
                    attachments.isNotEmpty() && trimmed.isEmpty() ->
                        "${quoteHint}已接收附件 $attachSummary，`${bot?.name ?: "Bot"}`（`$activeModel`）已纳入上下文等待下一步指令。"
                    else ->
                        "${quoteHint}收到：**$effectivePrompt**。`${bot?.name ?: "Bot"}` 已在 `${hostById(conv.hostId)?.name ?: "宿主机"}` 按 `${bot?.roleTag ?: "默认职责"}`（`$activeModel`）完成整理。"
                }
                activeMsgs.add(
                    BotChatBubble(
                        id = nextUid("ba"),
                        isFromUser = false,
                        text = replyText,
                        timestamp = "刚刚",
                        speakerBotId = conv.botId,
                        engineBadge = activeModel,
                        processSteps = listOf(
                            BotProcessStep(
                                title = "宿主机上下文执行",
                                command = "${bot?.providerName?.lowercase(Locale.ROOT) ?: "claude"} run --cwd ${bot?.workspacePath ?: "."}",
                                durationLabel = "0.7s",
                                outputLog = "Exit 0 · context synced cleanly",
                            ),
                        ),
                    ),
                )
            }
        }
    }

    private fun handleGroupMessageReply(
        conv: BotConversation,
        trimmed: String,
        activeMsgs: MutableList<BotChatBubble>,
        miniProgramTag: String?,
        quoteHint: String = "",
    ) {
        val members = conv.memberBotIds.mapNotNull { botById(it) }
        val mentionAll = trimmed.contains("@全体成员") || trimmed.contains("@全体")
        val mentioned = if (mentionAll) {
            members
        } else {
            members.filter { m ->
                trimmed.contains("@${m.name}") || trimmed.contains(m.handle, ignoreCase = true)
            }
        }
        when (conv.discussionMode) {
            GroupDiscussionMode.MENTION_ONLY -> {
                if (mentioned.isEmpty() && miniProgramTag == null) {
                    // Record message without consuming any model engine (TaroBird contract)
                    return
                }
                val targets = mentioned.ifEmpty { members.take(1) }
                targets.forEach { m ->
                    activeMsgs.add(
                        BotChatBubble(
                            id = nextUid("ba"),
                            isFromUser = false,
                            text = "${quoteHint}收到点名，针对 **$trimmed** 从 `${m.roleTag}` 视角补充建议如下。",
                            timestamp = "刚刚",
                            speakerBotId = m.id,
                            engineBadge = m.model,
                        ),
                    )
                }
            }
            GroupDiscussionMode.PARALLEL -> {
                val targets = if (mentioned.isNotEmpty()) mentioned else members
                targets.forEach { m ->
                    activeMsgs.add(
                        BotChatBubble(
                            id = nextUid("ba"),
                            isFromUser = false,
                            text = "**[${m.roleTag}]** ${quoteHint}独立结论：围绕 **$trimmed**，建议优先确保 `${m.skills.firstOrNull() ?: m.roleTag}` 边界稳定。",
                            timestamp = "刚刚",
                            speakerBotId = m.id,
                            engineBadge = m.model,
                        ),
                    )
                }
            }
            GroupDiscussionMode.ROUNDTABLE -> {
                members.forEachIndexed { idx, m ->
                    val prevName = if (idx > 0) members[idx - 1].name else null
                    val prefix = if (prevName != null) "承接 **@$prevName** 的意见，" else "首轮切入：$quoteHint"
                    activeMsgs.add(
                        BotChatBubble(
                            id = nextUid("ba"),
                            isFromUser = false,
                            text = "$prefix 针对 **$trimmed**，`${m.name}` 认为应落地 `${m.skills.firstOrNull() ?: m.roleTag}`。",
                            timestamp = "刚刚",
                            speakerBotId = m.id,
                            engineBadge = m.model,
                        ),
                    )
                }
                if (members.size >= 2) {
                    val lead = members.first()
                    activeMsgs.add(
                        BotChatBubble(
                            id = nextUid("ba_sum"),
                            isFromUser = false,
                            text = "**[圆桌共识收口]** 已串联 ${members.size} 位成员意见：先对齐核心数据边界，再推进交互与回归验证。",
                            timestamp = "刚刚",
                            speakerBotId = lead.id,
                            engineBadge = lead.model,
                        ),
                    )
                }
            }
            GroupDiscussionMode.BLIND_REVIEW -> {
                members.forEach { m ->
                    activeMsgs.add(
                        BotChatBubble(
                            id = nextUid("ba"),
                            isFromUser = false,
                            text = "**[独立盲评 · 首轮]** ${quoteHint}未参考其他成员输出，对 **$trimmed** 给出独立评估：边界清晰，可执行。",
                            timestamp = "刚刚",
                            speakerBotId = m.id,
                            engineBadge = m.model,
                        ),
                    )
                }
                if (members.size >= 2) {
                    val lead = members.first()
                    activeMsgs.add(
                        BotChatBubble(
                            id = nextUid("ba_sum"),
                            isFromUser = false,
                            text = "**[盲评交叉汇总]** ${members.size} 份独立审阅结论一致通过，无阻塞性分歧。",
                            timestamp = "刚刚",
                            speakerBotId = lead.id,
                            engineBadge = lead.model,
                        ),
                    )
                }
            }
        }
    }

    fun toggleProcessExpanded(conversationId: String, bubbleId: String) {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return
        val bucket = conv.activeMessages()
        val idx = bucket.indexOfFirst { it.id == bubbleId }
        if (idx < 0) return
        val msg = bucket[idx]
        bucket[idx] = msg.copy(isProcessExpanded = !msg.isProcessExpanded)
        notifyChanged()
    }

    /** Answers a pending chat approval card; the daemon pushes the decided card back via session sync. */
    fun resolveChatApproval(cardId: String, approve: Boolean): Boolean {
        if (cardId.isBlank() || !MiloRemoteClient.isConnected) return false
        MiloRemoteClient.fireRPC(
            "chat.resolveApproval",
            JSONObject().apply {
                put("cardId", cardId)
                put("approve", approve)
            },
        )
        return true
    }

    fun resolveBotApproval(conversationId: String, bubbleId: String, approve: Boolean): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val msg = conv.activeMessages().firstOrNull { it.id == bubbleId } ?: return false
        val card = msg.approvalCard ?: return false
        if (card.decision != ApprovalDecision.PENDING) return false
        val hasPairedHost = MiloRemoteClient.getSavedPairedHosts().isNotEmpty() || !MiloRemoteClient.currentServerId.isNullOrBlank()
        if (!MiloRemoteClient.isConnected && hasPairedHost) {
            lastToastMessage = "当前未连接电脑，请恢复连接后再确认执行"
            notifyChanged()
            return false
        }
        card.decision = if (approve) ApprovalDecision.APPROVED else ApprovalDecision.REJECTED
        if (MiloRemoteClient.isConnected) {
            conv.runState = if (approve) BotRunState.RUNNING else BotRunState.IDLE
            conv.lastTime = "刚刚"
            conv.unreadCount = 0
            conv.orderSeq = nextBotOrderSeq()
            MiloRemoteClient.fireRPC(
                "bot.resolveApproval",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("bubbleId", bubbleId)
                    put("approve", approve)
                },
            )
            notifyChanged()
            return true
        }
        conv.runState = BotRunState.IDLE
        botById(conv.botId)?.let { b ->
            val bIdx = bots.indexOfFirst { it.id == b.id }
            if (bIdx >= 0) {
                bots[bIdx] = b.copy(
                    runState = BotRunState.IDLE,
                    statusText = "${hostById(b.hostId)?.name ?: "Mac"} · 在线",
                )
            }
        }
        val bot = botById(conv.botId)
        conv.activeMessages().add(
            BotChatBubble(
                id = nextUid("ba_appr"),
                isFromUser = false,
                text = if (approve) {
                    "已通过审批「${card.title}」，命令已在 `${card.hostName}` 上执行完成（退出码 `0`）。"
                } else {
                    "已驳回审批「${card.title}」，任务安全中止，工作区未作更改。"
                },
                timestamp = "刚刚",
                speakerBotId = conv.botId,
                engineBadge = bot?.model ?: "Claude 4.6 Opus",
            ),
        )
        conv.lastTime = "刚刚"
        conv.orderSeq = nextBotOrderSeq()
        notifyChanged()
        return true
    }

    fun answerBotQuestion(conversationId: String, bubbleId: String, option: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val msg = conv.activeMessages().firstOrNull { it.id == bubbleId } ?: return false
        val qCard = msg.questionCard ?: return false
        qCard.selectedOption = option
        if (MiloRemoteClient.isConnected) {
            if (remoteHostSupportsNativeBotQuoteContext()) {
                conv.lastTime = "刚刚"
                conv.unreadCount = 0
                conv.orderSeq = nextBotOrderSeq()
                MiloRemoteClient.fireRPC(
                    "bot.answerQuestion",
                    JSONObject().apply {
                        put("conversationId", conversationId)
                        put("bubbleId", bubbleId)
                        put("option", option)
                    },
                )
                notifyChanged()
                return true
            }
            // Legacy remote milod (< 2.35.14): lock the QuestionCard via botConv.upsert and
            // send a full quote-bound message so the remote Bot receives the card's original text.
            if (conv.runState == BotRunState.QUESTION_PENDING) {
                conv.runState = BotRunState.IDLE
            }
            if (!MiloRemoteClient.isConnected) {
                conv.messageSeq += 1L
            }
            syncBotConvUpsertRpc(conv)
            val cleanOpt = option.trim()
            if (cleanOpt.isNotEmpty()) {
                val speakerName = botBubbleSenderName(conv, msg)
                val excerpt = botBubblePlainText(msg).take(56)
                val replyText = if (isProactiveNegativeReplyOption(cleanOpt)) {
                    "我选择：「$cleanOpt」。"
                } else {
                    "我确认选择：「$cleanOpt」，请按此方案继续推进。"
                }
                val wasBusy = conv.kind != BotConvKind.GROUP && conv.runState == BotRunState.RUNNING
                sendBotConversationMessage(
                    conversationId = conversationId,
                    text = replyText,
                    asSteer = wasBusy,
                    replyQuote = BotReplyQuote(
                        bubbleId = msg.id,
                        senderName = speakerName,
                        excerpt = excerpt,
                    ),
                )
            } else {
                notifyChanged()
            }
            return true
        }
        if (conv.runState == BotRunState.QUESTION_PENDING) {
            conv.runState = BotRunState.IDLE
            botById(conv.botId)?.let { b ->
                val bIdx = bots.indexOfFirst { it.id == b.id }
                if (bIdx >= 0) {
                    bots[bIdx] = b.copy(runState = BotRunState.IDLE, statusText = "${hostById(b.hostId)?.name ?: "Mac"} · 在线")
                }
            }
        }
        conv.activeMessages().add(
            BotChatBubble(
                id = nextUid("ba_q"),
                isFromUser = false,
                text = "已确认选择：**$option**，已同步写入该 Bot 偏好并应用到当前管线。",
                timestamp = "刚刚",
                speakerBotId = conv.botId,
                engineBadge = botById(conv.botId)?.model ?: "Claude 4.6 Opus",
            ),
        )
        if (!conv.isInSideChat) {
            autoDistillToBotMemoryMd(conv.botId, "确认偏好：$option")
        }
        conv.lastTime = "刚刚"
        conv.orderSeq = nextBotOrderSeq()
        notifyChanged()
        return true
    }

    fun resolveBotTakeover(conversationId: String, bubbleId: String, handoffValue: String = ""): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val msg = conv.activeMessages().firstOrNull { it.id == bubbleId } ?: return false
        val card = msg.takeoverCard ?: return false
        if (card.isResolved) return false
        card.isResolved = true
        val cleanHandoff = handoffValue.trim()
        if (MiloRemoteClient.isConnected) {
            conv.lastTime = "刚刚"
            conv.unreadCount = 0
            conv.orderSeq = nextBotOrderSeq()
            MiloRemoteClient.fireRPC(
                "bot.resolveTakeover",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("bubbleId", bubbleId)
                    if (cleanHandoff.isNotEmpty()) put("handoffValue", cleanHandoff)
                },
            )
            notifyChanged()
            return true
        }
        conv.runState = BotRunState.IDLE
        botById(conv.botId)?.let { b ->
            val bIdx = bots.indexOfFirst { it.id == b.id }
            if (bIdx >= 0) {
                bots[bIdx] = b.copy(runState = BotRunState.IDLE, statusText = "${hostById(b.hostId)?.name ?: "NAS"} · 恢复巡检")
            }
        }
        conv.activeMessages().add(
            BotChatBubble(
                id = nextUid("ba_tk"),
                isFromUser = false,
                text = "人工接管完成，已交还控制权给 **${botById(conv.botId)?.name ?: "Bot"}**，`${card.hostName}` 巡检链路恢复绿灯。",
                timestamp = "刚刚",
                speakerBotId = conv.botId,
                engineBadge = botById(conv.botId)?.model ?: "Gemini 3.1 Pro",
            ),
        )
        conv.lastTime = "刚刚"
        conv.orderSeq = nextBotOrderSeq()
        notifyChanged()
        return true
    }

    fun dismissBotTakeover(conversationId: String, bubbleId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val msg = conv.activeMessages().firstOrNull { it.id == bubbleId } ?: return false
        val card = msg.takeoverCard ?: return false
        if (card.isResolved) return false
        card.isResolved = true
        if (conv.runState == BotRunState.TAKEOVER_REQUIRED) {
            conv.runState = BotRunState.IDLE
        }
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "bot.dismissTakeover",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("bubbleId", bubbleId)
                },
            )
        }
        notifyChanged()
        return true
    }

    fun acceptDispatcherTicket(conversationId: String, ticketId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val ticket = conv.tickets.firstOrNull { it.id == ticketId } ?: return false
        if (ticket.status == BotTicketStatus.DONE) return false
        ticket.status = BotTicketStatus.DONE
        if (conv.tickets.none { it.status == BotTicketStatus.RUNNING || it.status == BotTicketStatus.WAITING_ACCEPTANCE }) {
            conv.runState = BotRunState.IDLE
        }
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "bot.acceptTicket",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("ticketId", ticketId)
                },
            )
        }
        notifyChanged()
        return true
    }

    fun moveQueuedPrompt(conversationId: String, promptId: String, delta: Int): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val idx = conv.queuedPrompts.indexOfFirst { it.id == promptId }
        if (idx < 0 || conv.queuedPrompts[idx].isLockedDispatched) return false
        val target = (idx + delta).coerceIn(0, conv.queuedPrompts.lastIndex)
        if (target == idx || conv.queuedPrompts[target].isLockedDispatched) return false
        val item = conv.queuedPrompts.removeAt(idx)
        conv.queuedPrompts.add(target, item)
        if (shouldSyncToRemote() || remoteRpcObserverForTest != null) {
            dispatchRemoteRpc(
                "bot.queueReorder",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("queueId", promptId)
                    put("direction", delta)
                },
            )
        }
        notifyChanged()
        return true
    }

    fun editQueuedPrompt(conversationId: String, promptId: String, newText: String): Boolean {
        val clean = newText.trim()
        if (clean.isEmpty()) return false
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val item = conv.queuedPrompts.firstOrNull { it.id == promptId } ?: return false
        if (item.isLockedDispatched) return false
        item.text = clean
        item.bubbleId?.let { bid ->
            val bucket = messagesBucketForSide(conv, item.sideChatId)
            val bIdx = bucket.indexOfFirst { it.id == bid }
            if (bIdx >= 0) {
                bucket[bIdx] = bucket[bIdx].copy(text = clean)
            }
        }
        if (shouldSyncToRemote() || remoteRpcObserverForTest != null) {
            dispatchRemoteRpc(
                "bot.queueEdit",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("queueId", promptId)
                    put("newText", clean)
                },
            )
        }
        notifyChanged()
        return true
    }

    fun cancelQueuedPrompt(conversationId: String, promptId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val idx = conv.queuedPrompts.indexOfFirst { it.id == promptId }
        if (idx < 0 || conv.queuedPrompts[idx].isLockedDispatched) return false
        val removed = conv.queuedPrompts.removeAt(idx)
        removed.bubbleId?.let { bid ->
            messagesBucketForSide(conv, removed.sideChatId).removeAll { it.id == bid }
        }
        if (shouldSyncToRemote() || remoteRpcObserverForTest != null) {
            dispatchRemoteRpc(
                "bot.queueCancel",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("queueId", promptId)
                },
            )
        }
        notifyChanged()
        return true
    }

    fun dispatchNextQueuedPrompt(conversationId: String): Boolean {
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val currentSideId = conv.activeSideChat()?.id
        val nextItem = conv.queuedPrompts.firstOrNull { !it.isLockedDispatched && it.sideChatId == currentSideId }
            ?: conv.queuedPrompts.firstOrNull { !it.isLockedDispatched }
            ?: return false
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "bot.dispatchQueued",
                JSONObject().apply { put("conversationId", conversationId) },
            )
            return true
        }
        conv.queuedPrompts.remove(nextItem)
        val prevRunState = conv.runState
        val targetSide = nextItem.sideChatId?.let { sid -> conv.sideChats.firstOrNull { it.id == sid } }
        val isSideChat = targetSide != null
        val targetBucket = targetSide?.messages ?: conv.messages

        nextItem.bubbleId?.let { bid ->
            targetBucket.removeAll { it.id == bid }
        }

        val trimmed = nextItem.text.trim()
        val attachSummary = nextItem.attachments.joinToString("、") { "${it.kind.label}「${it.name}」" }
        val effectivePrompt = trimmed.ifEmpty { attachSummary }

        targetBucket.add(
            BotChatBubble(
                id = nextItem.bubbleId ?: nextUid("bu"),
                isFromUser = true,
                text = trimmed,
                timestamp = "刚刚",
                deliveryStatus = BotDeliveryStatus.REPLIED,
                attachments = nextItem.attachments.toList(),
                replyQuote = nextItem.replyQuote,
            ),
        )
        appendBotReplies(
            conv = conv,
            trimmed = trimmed,
            effectivePrompt = effectivePrompt,
            attachSummary = attachSummary,
            attachments = nextItem.attachments,
            miniProgramTag = null,
            asSteer = false,
            replyQuote = nextItem.replyQuote,
            activeMsgs = targetBucket,
        )
        if (!isSideChat && trimmed.isNotEmpty()) {
            autoDistillToBotMemoryMd(conv.botId, trimmed)
        }
        if (isSideChat && conv.activeSideChatId != targetSide!!.id) {
            targetSide.hasUnread = true
        }
        conv.runState = if (conv.queuedPrompts.any { !it.isLockedDispatched }) {
            prevRunState
        } else {
            idleOrWatchStateForBot(botById(conv.botId))
        }
        conv.lastTime = "刚刚"
        conv.orderSeq = nextBotOrderSeq()
        notifyChanged()
        return true
    }

    fun updateBotProfileConfig(
        botId: String,
        hostId: String? = null,
        model: String? = null,
        fallbackModel: String? = null,
        effort: ReasoningEffort? = null,
        permission: ModelPermission? = null,
        cronLabel: String? = null,
        providerName: String? = null,
        fastMode: Boolean? = null,
    ): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        val nextHost = hostId ?: old.hostId
        val nextModel = model ?: old.model
        val matchedOpt = modelOptionFor(providerName ?: old.providerName, nextModel)
        val nextProvider = matchedOpt?.provider ?: providerName ?: old.providerName
        val nextEffort = coerceEffortForModel(nextProvider, nextModel, effort ?: old.effort)
        val nextFast = (fastMode ?: old.fastMode) && (matchedOpt?.supportsFastMode == true)
        val rawFallback = fallbackModel ?: old.fallbackModel
        val nextFallback = if (rawFallback == nextModel) {
            availableModels.firstOrNull { it != nextModel } ?: rawFallback
        } else {
            rawFallback
        }
        val nextCron = if (cronLabel != null) cronLabel.trim().takeIf { it.isNotEmpty() } else old.cronLabel
        val nextRunState = if (old.runState == BotRunState.IDLE || old.runState == BotRunState.SCHEDULED_WATCH) {
            if (!nextCron.isNullOrBlank()) BotRunState.SCHEDULED_WATCH else BotRunState.IDLE
        } else {
            old.runState
        }
        bots[idx] = old.copy(
            hostId = nextHost,
            model = nextModel,
            providerName = nextProvider,
            fallbackModel = nextFallback,
            effort = nextEffort,
            permission = permission ?: old.permission,
            fastMode = nextFast,
            cronLabel = nextCron,
            runState = nextRunState,
            statusText = "${hostById(nextHost)?.name ?: "宿主机"} · ${nextRunState.label}",
        )
        syncBotUpsertRpc(bots[idx])
        val permissionChanged = permission != null && permission != old.permission
        if (cronLabel != null || permissionChanged) {
            botConversations.forEach { conv ->
                if (conv.kind != BotConvKind.GROUP && conv.botId == botId) {
                    var convMutated = false
                    if (permissionChanged && conv.sessionPermissionOverride != null) {
                        conv.sessionPermissionOverride = null
                        convMutated = true
                    }
                    if (cronLabel != null && (conv.runState == BotRunState.IDLE || conv.runState == BotRunState.SCHEDULED_WATCH)) {
                        conv.runState = nextRunState
                        convMutated = true
                    }
                    if (convMutated) {
                        syncBotConvUpsertRpc(conv)
                    }
                }
            }
        }
        notifyChanged()
        return true
    }

    fun updateBotProactiveConfig(
        botId: String,
        mode: BotProactiveMode? = null,
        dailyLimit: Int? = null,
        scoutProvider: String? = null,
        scoutModel: String? = null,
        scoutEffort: ReasoningEffort? = null,
        scoutPermission: ModelPermission? = null,
        scoutFastMode: Boolean? = null,
        quietHours: String? = null,
        focus: String? = null,
    ): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        val nextMode = mode ?: old.proactiveMode
        val nextLimit = (dailyLimit ?: old.proactiveDailyLimit).coerceIn(1, 12)
        val nextModel = if (scoutModel != null) scoutModel.trim() else old.proactiveScoutModel
        val nextProvider = when {
            scoutModel != null && nextModel.isEmpty() -> ""
            scoutProvider != null -> scoutProvider.trim()
            else -> old.proactiveScoutProvider
        }
        val nextEffort = scoutEffort ?: old.proactiveScoutEffort
        val nextPermission = scoutPermission ?: old.proactiveScoutPermission
        val nextFastMode = scoutFastMode ?: old.proactiveScoutFastMode
        val nextQuiet = if (quietHours != null) quietHours.trim().ifEmpty { "22:30-08:30" } else old.proactiveQuietHours
        val nextFocus = if (focus != null) focus.trim() else old.proactiveFocus
        val oldStatus = old.proactiveLastStatus.trim()
        val staleStatus = oldStatus.startsWith("跳过：") ||
            oldStatus.startsWith("静默：") ||
            oldStatus.contains("休眠") ||
            oldStatus.startsWith("侦察阶段失败") ||
            oldStatus.startsWith("成稿失败")
        val nextStatus = if (nextMode != BotProactiveMode.OFF && staleStatus) {
            "已就绪 · 等待下次检查"
        } else {
            old.proactiveLastStatus
        }
        bots[idx] = old.copy(
            proactiveMode = nextMode,
            proactiveDailyLimit = nextLimit,
            proactiveScoutProvider = nextProvider,
            proactiveScoutModel = nextModel,
            proactiveScoutEffort = nextEffort,
            proactiveScoutPermission = nextPermission,
            proactiveScoutFastMode = nextFastMode,
            proactiveQuietHours = nextQuiet,
            proactiveFocus = nextFocus,
            proactiveLastStatus = nextStatus,
        )
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun triggerBotProactivePulse(botId: String) {
        if (isRemoteConnected) {
            MiloRemoteClient.fireRPC(
                "bot.proactive.trigger",
                JSONObject().apply {
                    put("botId", botId)
                    put("force", true)
                },
            )
        }
        lastToastMessage = L("正在生成试发消息，稍后推送到对话", "Generating preview message…")
        notifyChanged()
    }

    private fun extractMemoryBullets(markdown: String): List<String> =
        markdown.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("- ") || it.startsWith("* ") }
            .map { it.drop(2).trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

    fun updateBotMemoryMarkdown(botId: String, markdown: String): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        val cleanMd = markdown.replace("\r\n", "\n").trim()
        val parsedBullets = extractMemoryBullets(cleanMd)
        bots[idx] = old.copy(
            memoryMarkdown = cleanMd,
            memories = parsedBullets.toMutableList(),
            memoryUpdatedAt = "刚刚手动保存",
        )
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun setBotAutoUpdateMemory(botId: String, enabled: Boolean): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        if (old.autoUpdateMemory == enabled) return false
        bots[idx] = old.copy(
            autoUpdateMemory = enabled,
            memoryUpdatedAt = if (enabled) "对话自动同步" else "仅手动维护",
        )
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun setBotReplyRhythm(botId: String, rhythm: BotReplyRhythm): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        if (old.replyRhythm == rhythm) return false
        bots[idx] = old.copy(replyRhythm = rhythm)
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun toggleBotBubbleReaction(conversationId: String, bubbleId: String, emoji: String): Boolean {
        val cleanEmoji = emoji.trim()
        if (cleanEmoji.isEmpty()) return false
        val conv = botConversations.firstOrNull { it.id == conversationId } ?: return false
        val activeTopicId = if (conv.kind == BotConvKind.GROUP) conv.activeTopicId else null
        val activeSideId = if (conv.kind != BotConvKind.GROUP) conv.activeSideChatId else null
        val bucket = conv.activeMessages()
        val bi = bucket.indexOfLast { it.id == bubbleId }
        if (bi < 0) return false
        val old = bucket[bi]
        val existingIdx = old.reactions.indexOfFirst { it.isFromUser && it.emoji == cleanEmoji }
        val updatedReactions = old.reactions.toMutableList()
        val added: Boolean
        if (existingIdx >= 0) {
            updatedReactions.removeAt(existingIdx)
            added = false
        } else {
            updatedReactions.add(
                BotBubbleReaction(
                    emoji = cleanEmoji,
                    actorId = "user",
                    isFromUser = true,
                ),
            )
            added = true
        }
        bucket[bi] = old.copy(reactions = updatedReactions)

        // Offline local preference learning into MEMORY.md (main chat only, never side chats)
        if (added && !old.isFromUser && activeSideId == null && !MiloRemoteClient.isConnected) {
            val botId = old.speakerBotId ?: conv.botId
            val botIdx = bots.indexOfFirst { it.id == botId }
            val excerpt = old.text.replace('\n', ' ').trim().take(64)
            if (botIdx >= 0 && bots[botIdx].autoUpdateMemory && excerpt.isNotEmpty()) {
                val cue = when (cleanEmoji) {
                    "👍", "❤️", "🔥", "🎉", "✅" -> "用户对这类回复给出了正向反馈（$cleanEmoji）：$excerpt"
                    "🤔", "👎", "😕" -> "用户对这类回复表达了疑问/待改进（$cleanEmoji）：$excerpt"
                    else -> null
                }
                if (cue != null && !bots[botIdx].memories.contains(cue)) {
                    val bot = bots[botIdx]
                    val nextMems = (listOf(cue) + bot.memories).take(24).toMutableList()
                    val nextMd = if (bot.memoryMarkdown.contains(cue)) {
                        bot.memoryMarkdown
                    } else {
                        bot.memoryMarkdown.trimEnd('\n') + "\n- $cue\n"
                    }
                    bots[botIdx] = bot.copy(
                        memories = nextMems,
                        memoryMarkdown = nextMd,
                        memoryUpdatedAt = "刚刚",
                    )
                }
            }
        }

        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC(
                "bot.react",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("bubbleId", bubbleId)
                    put("emoji", cleanEmoji)
                    activeTopicId?.takeIf { it.isNotBlank() }?.let { put("topicId", it) }
                    activeSideId?.takeIf { it.isNotBlank() }?.let { put("sideChatId", it) }
                },
            )
        }
        notifyChanged()
        return true
    }

    private fun mergeBulletIntoMemoryMd(existingMd: String, bulletText: String): String? {
        val normalized = existingMd.replace("\r\n", "\n").trim()
        val bulletLine = "- $bulletText"
        val existingLines = if (normalized.isEmpty()) emptyList() else normalized.lines()
        if (existingLines.any { it.trim() == bulletLine }) return null

        val header = "## 近期自动沉淀"
        val headerIdx = existingLines.indexOfFirst { it.trim() == header }
        if (headerIdx < 0) {
            return buildString {
                if (normalized.isEmpty()) {
                    appendLine("# MEMORY.md")
                    appendLine()
                } else {
                    appendLine(normalized)
                    appendLine()
                }
                appendLine(header)
                append(bulletLine)
            }
        }

        val afterHeader = existingLines.drop(headerIdx + 1)
        val nextHeadingOffset = afterHeader.indexOfFirst { it.trim().startsWith("## ") }
        val sectionLines = if (nextHeadingOffset < 0) afterHeader else afterHeader.take(nextHeadingOffset)
        val tailLines = if (nextHeadingOffset < 0) emptyList() else afterHeader.drop(nextHeadingOffset)
        val keptItems = (listOf(bulletLine) + sectionLines.map { it.trim() }.filter { it.isNotEmpty() })
            .distinct()
            .take(6)

        return buildList {
            addAll(existingLines.take(headerIdx + 1))
            addAll(keptItems)
            if (tailLines.isNotEmpty()) {
                add("")
                addAll(tailLines)
            }
        }.joinToString("\n").trim()
    }

    private fun autoDistillToBotMemoryMd(botId: String, rawText: String): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        if (!old.autoUpdateMemory) return false

        val stripped = rawText
            .removePrefix("[引导当前任务]")
            .replace('\n', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (stripped.length < 2 || stripped.startsWith("/")) return false
        val insight = if (stripped.length > 68) stripped.take(68) + "…" else stripped
        val updatedMd = mergeBulletIntoMemoryMd(old.memoryMarkdown, insight) ?: return false

        bots[idx] = old.copy(
            memoryMarkdown = updatedMd,
            memories = extractMemoryBullets(updatedMd).toMutableList(),
            memoryUpdatedAt = "刚刚自动更新",
        )
        return true
    }

    fun distillSideChatBubbleToMemory(botId: String, rawText: String): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        val stripped = rawText
            .removePrefix("[引导当前任务]")
            .replace("**", "")
            .replace("`", "")
            .replace('\n', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (stripped.length < 2) return false
        val insight = if (stripped.length > 80) stripped.take(80) + "…" else stripped
        val updatedMd = mergeBulletIntoMemoryMd(old.memoryMarkdown, insight) ?: return false
        bots[idx] = old.copy(
            memoryMarkdown = updatedMd,
            memories = extractMemoryBullets(updatedMd).toMutableList(),
            memoryUpdatedAt = "刚刚从旁聊提炼",
        )
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun toggleBotStarred(botId: String): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val next = !bots[idx].isStarred
        bots[idx] = bots[idx].copy(isStarred = next)
        syncBotUpsertRpc(bots[idx])
        reconcileUnconfiguredDefaultAndBlankSessions()
        notifyChanged()
        return next
    }

    fun updateBotWorkspacePath(botId: String, workspacePath: String): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val clean = workspacePath.trim().ifEmpty { "~/Workspace/new-app-ai" }
        bots[idx] = bots[idx].copy(workspacePath = clean)
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun addBotMemory(botId: String, memory: String): Boolean {
        val clean = memory.trim()
        if (clean.isEmpty()) return false
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        old.memories.add(0, clean)
        val updatedMd = mergeBulletIntoMemoryMd(old.memoryMarkdown, clean) ?: old.memoryMarkdown
        bots[idx] = old.copy(
            memoryMarkdown = updatedMd,
            memoryUpdatedAt = "刚刚手动保存",
        )
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun removeBotMemory(botId: String, index: Int): Boolean {
        val idx = bots.indexOfFirst { it.id == botId }
        if (idx < 0) return false
        val old = bots[idx]
        if (index !in old.memories.indices) return false
        val removed = old.memories.removeAt(index)
        val cleanedMd = old.memoryMarkdown.lines()
            .filterNot { it.trim() == "- $removed" || it.trim() == "* $removed" }
            .joinToString("\n")
            .trim()
        bots[idx] = old.copy(
            memoryMarkdown = cleanedMd,
            memoryUpdatedAt = "刚刚手动保存",
        )
        syncBotUpsertRpc(bots[idx])
        notifyChanged()
        return true
    }

    fun toggleBotSkill(botId: String, skill: String): Boolean {
        val bot = botById(botId) ?: return false
        if (skill in bot.skills) {
            bot.skills.remove(skill)
        } else {
            bot.skills.add(skill)
        }
        syncBotUpsertRpc(bot)
        notifyChanged()
        return skill in bot.skills
    }

    fun toggleBotPeerAuth(botId: String, peerId: String): Boolean {
        val bot = botById(botId) ?: return false
        if (peerId in bot.authorizedPeerIds) {
            bot.authorizedPeerIds.remove(peerId)
        } else {
            bot.authorizedPeerIds.add(peerId)
        }
        syncBotUpsertRpc(bot)
        notifyChanged()
        return peerId in bot.authorizedPeerIds
    }

    fun pinTileToDock(tile: PinnableTile, insertIndex: Int): Boolean {
        val dockKind = if (tile.kind == PinnableKind.PROJECT) {
            DockItemKind.PINNED_PROJECT
        } else {
            DockItemKind.PINNED_FEATURE
        }
        val dockId = "dock_${tile.targetId}"
        val existingIdx = dockItems.indexOfFirst { it.id == dockId }
        if (existingIdx >= 0) {
            val item = dockItems.removeAt(existingIdx)
            val safeIdx = insertIndex.coerceIn(0, dockItems.size)
            dockItems.add(safeIdx, item)
            notifyChanged()
            return true
        }
        if (dockItems.size >= MAX_DOCK_ITEMS) {
            return false
        }
        val newItem = DockBarItem(
            id = dockId,
            title = tile.title,
            icon = tile.icon,
            kind = dockKind,
            accentColor = tile.accentColor,
            targetId = tile.targetId,
        )
        val safeIdx = insertIndex.coerceIn(0, dockItems.size)
        dockItems.add(safeIdx, newItem)
        notifyChanged()
        return true
    }

    fun isTilePinned(tile: PinnableTile): Boolean =
        dockItems.any { it.id == "dock_${tile.targetId}" }

    fun unpinDockItem(dockId: String): Boolean {
        val idx = dockItems.indexOfFirst { it.id == dockId }
        if (idx < 0 || dockItems[idx].isCore) return false
        val removed = dockItems.removeAt(idx)
        if (activeDockId == dockId) {
            clearPanelFeaturePreview(wasBack = false)
            activeDockId = CORE_PANEL_ID
            if (removed.kind == DockItemKind.PINNED_PROJECT || dockId == "dock_feat_projects") {
                chatSubPage = ChatSubPage.CHAT
                settingsRoute = SettingsRoute.ROOT
                currentViewingProjectId = null
                returnToProjectsHubOnBack = false
                val cur = activeSession()
                if (cur.projectId != null || cur.parentSessionId != null) {
                    activeSessionId = rootStandaloneSession().id
                }
            }
        }
        notifyChanged()
        return true
    }

    fun boundSessionForTask(task: ScheduledTaskItem): ChatSession? =
        sessions.firstOrNull { it.id == task.sessionId && !it.isArchived }

    fun archivedSessionForTask(task: ScheduledTaskItem): ChatSession? =
        sessions.firstOrNull { it.id == task.sessionId && it.isArchived }

    fun scheduledTasksForSession(sessionId: String): List<ScheduledTaskItem> =
        scheduledTasks.filter { it.sessionId == sessionId }

    private fun nextRunLabelFor(cadence: TaskRepeatCadence, timeLabel: String): String = when (cadence) {
        TaskRepeatCadence.DAILY -> L("明天 $timeLabel", "Tomorrow $timeLabel")
        TaskRepeatCadence.WEEKDAYS -> L("下个工作日 $timeLabel", "Next weekday $timeLabel")
        TaskRepeatCadence.WEEKLY -> L("下周一 $timeLabel", "Next Mon $timeLabel")
        TaskRepeatCadence.FOUR_HOURS -> L("4 小时后", "In 4h")
        TaskRepeatCadence.ONCE -> L("定时 $timeLabel", "Scheduled $timeLabel")
    }

    private fun createDedicatedTaskSessionRecord(title: String): ChatSession {
        val dedicated = ChatSession(
            id = nextUid("sess"),
            title = title,
            projectId = null,
            groupLabel = "今天",
            modelName = defaultModelName,
            updatedAt = "刚刚",
            updatedAtMs = System.currentTimeMillis(),
            messages = mutableListOf(),
            providerName = defaultProviderName,
            reasoningEffort = defaultReasoningEffort,
            permission = defaultModelPermission,
            fastMode = defaultFastMode,
            planMode = defaultPlanMode,
            multiAgentMode = defaultMultiAgentMode,
            hasCustomTitle = true,
        )
        sessions.add(0, dedicated)
        return dedicated
    }

    fun createScheduledTask(
        title: String,
        prompt: String,
        cadence: TaskRepeatCadence,
        timeLabel: String,
        targetSessionId: String? = null,
    ): ScheduledTaskItem {
        val cleanPrompt = prompt.trim().ifEmpty { "梳理当前工作区今日进展与待办事项。" }
        val cleanTitle = title.trim().ifEmpty {
            if (cleanPrompt.length > 14) cleanPrompt.take(14) + "…" else cleanPrompt
        }
        val cleanTime = timeLabel.trim().ifEmpty { "08:30" }
        val resolvedSession = targetSessionId?.let { id ->
            sessions.firstOrNull { it.id == id && !it.isArchived && it.parentSessionId == null }
        } ?: createDedicatedTaskSessionRecord(cleanTitle)
        val item = ScheduledTaskItem(
            id = nextUid("task"),
            sessionId = resolvedSession.id,
            title = cleanTitle,
            prompt = cleanPrompt,
            cadence = cadence,
            timeLabel = cleanTime,
            modelName = resolvedSession.modelName,
            isEnabled = true,
            nextRunLabel = nextRunLabelFor(cadence, cleanTime),
            lastRunLabel = null,
        )
        scheduledTasks.add(0, item)
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("session.upsert", MiloWireCodec.encodeSession(resolvedSession))
            MiloRemoteClient.fireRPC("schedule.upsert", MiloWireCodec.encodeScheduledTask(item))
        }
        notifyChanged()
        return item
    }

    fun updateScheduledTask(
        taskId: String,
        title: String,
        prompt: String,
        cadence: TaskRepeatCadence,
        timeLabel: String,
        targetSessionId: String? = null,
    ): Boolean {
        val idx = scheduledTasks.indexOfFirst { it.id == taskId }
        if (idx < 0) return false
        val old = scheduledTasks[idx]
        val cleanTitle = title.trim().ifEmpty { old.title }
        val cleanPrompt = prompt.trim().ifEmpty { old.prompt }
        val cleanTime = timeLabel.trim().ifEmpty { old.timeLabel }
        val resolvedSession = when {
            targetSessionId == "__new__" -> createDedicatedTaskSessionRecord(cleanTitle)
            targetSessionId != null -> sessions.firstOrNull { it.id == targetSessionId && !it.isArchived && it.parentSessionId == null }
            else -> null
        }
        val finalSessionId = resolvedSession?.id ?: old.sessionId
        val finalModel = resolvedSession?.modelName ?: old.modelName
        scheduledTasks[idx] = old.copy(
            sessionId = finalSessionId,
            title = cleanTitle,
            prompt = cleanPrompt,
            cadence = cadence,
            timeLabel = cleanTime,
            modelName = finalModel,
            nextRunLabel = if (old.isEnabled) nextRunLabelFor(cadence, cleanTime) else "已暂停",
        )
        if (MiloRemoteClient.isConnected) {
            if (targetSessionId == "__new__" && resolvedSession != null) {
                MiloRemoteClient.fireRPC("session.upsert", MiloWireCodec.encodeSession(resolvedSession))
            }
            MiloRemoteClient.fireRPC("schedule.upsert", MiloWireCodec.encodeScheduledTask(scheduledTasks[idx]))
        }
        notifyChanged()
        return true
    }

    fun toggleScheduledTask(taskId: String): Boolean {
        val idx = scheduledTasks.indexOfFirst { it.id == taskId }
        if (idx < 0) return false
        val old = scheduledTasks[idx]
        val nextEnabled = !old.isEnabled
        var boundId = old.sessionId
        var newlyCreatedSession: ChatSession? = null
        if (nextEnabled && sessions.none { it.id == boundId }) {
            newlyCreatedSession = createDedicatedTaskSessionRecord(old.title)
            boundId = newlyCreatedSession.id
        }
        scheduledTasks[idx] = old.copy(
            sessionId = boundId,
            isEnabled = nextEnabled,
            nextRunLabel = if (nextEnabled) nextRunLabelFor(old.cadence, old.timeLabel) else "已暂停",
        )
        if (MiloRemoteClient.isConnected) {
            if (newlyCreatedSession != null) {
                MiloRemoteClient.fireRPC("session.upsert", MiloWireCodec.encodeSession(newlyCreatedSession))
            }
            MiloRemoteClient.fireRPC("schedule.upsert", MiloWireCodec.encodeScheduledTask(scheduledTasks[idx]))
        }
        notifyChanged()
        return nextEnabled
    }

    fun deleteScheduledTask(taskId: String): Boolean {
        val idx = scheduledTasks.indexOfFirst { it.id == taskId }
        if (idx < 0) return false
        scheduledTasks.removeAt(idx)
        if (MiloRemoteClient.isConnected) {
            MiloRemoteClient.fireRPC("schedule.delete", JSONObject().apply { put("taskId", taskId) })
        }
        notifyChanged()
        return true
    }

    fun runScheduledTaskNow(taskId: String): ChatSession? {
        val idx = scheduledTasks.indexOfFirst { it.id == taskId }
        if (idx < 0) return null
        val task = scheduledTasks[idx]
        val archivedMatch = sessions.indexOfFirst { it.id == task.sessionId && it.isArchived }
        if (archivedMatch >= 0) {
            sessions[archivedMatch] = sessions[archivedMatch].copy(isArchived = false)
        }
        val existingSess = sessions.firstOrNull { it.id == task.sessionId && !it.isArchived }
        val isOnce = task.cadence == TaskRepeatCadence.ONCE
        val targetSess = if (existingSess != null) {
            val preservedTitle = existingSess.title
            activeSessionId = existingSess.id
            if (existingSess.projectId == null && existingSess.parentSessionId == null) {
                lastStandaloneSessionId = existingSess.id
                returnToProjectsHubOnBack = false
            }
            lastExitWasBack = false
            currentViewingProjectId = null
            chatSubPage = ChatSubPage.CHAT
            activeDockId = CORE_CHAT_ID
            clearBotOverlayState()
            scheduledTasks[idx] = task.copy(
                isEnabled = if (isOnce) false else task.isEnabled,
                nextRunLabel = when {
                    isOnce -> "单次已完成"
                    task.isEnabled -> nextRunLabelFor(task.cadence, task.timeLabel)
                    else -> "已暂停"
                },
                lastRunLabel = "刚刚 · 已执行",
            )
            sendChatMessage("⏱ [定时任务：${task.title}] ${task.prompt}", overrideModelName = task.modelName)
            val sIdx = sessions.indexOfFirst { it.id == existingSess.id }
            if (sIdx >= 0 && preservedTitle.isNotBlank()) {
                sessions[sIdx] = sessions[sIdx].copy(title = preservedTitle, hasCustomTitle = true)
            }
            if (MiloRemoteClient.isConnected) {
                MiloRemoteClient.fireRPC("schedule.upsert", MiloWireCodec.encodeScheduledTask(scheduledTasks[idx]))
            }
            sessions.firstOrNull { it.id == existingSess.id }
        } else {
            val fresh = createSession(projectId = null, title = task.title)
            scheduledTasks[idx] = task.copy(
                sessionId = fresh.id,
                isEnabled = !isOnce && task.isEnabled,
                nextRunLabel = when {
                    isOnce -> "单次已完成"
                    task.isEnabled -> nextRunLabelFor(task.cadence, task.timeLabel)
                    else -> "已暂停"
                },
                lastRunLabel = "刚刚 · 已重建会话并执行",
            )
            if (MiloRemoteClient.isConnected) {
                MiloRemoteClient.fireRPC("session.upsert", MiloWireCodec.encodeSession(fresh))
                MiloRemoteClient.fireRPC("schedule.upsert", MiloWireCodec.encodeScheduledTask(scheduledTasks[idx]))
            }
            sendChatMessage("⏱ [定时任务：${task.title}] ${task.prompt}", overrideModelName = task.modelName)
            val sIdx = sessions.indexOfFirst { it.id == fresh.id }
            if (sIdx >= 0) {
                sessions[sIdx] = sessions[sIdx].copy(title = task.title, hasCustomTitle = true)
            }
            sessions.firstOrNull { it.id == fresh.id }
        }
        notifyChanged()
        return targetSess
    }

    val studioArtworks: MutableList<StudioArtwork> = mutableListOf()

    val recentSearches: MutableList<String> = mutableListOf()

    var pendingDrawingPrompt: String? = null
        private set

    private const val PREF_RECENT_SEARCHES = "milo_recent_searches_v1"
    private const val MAX_RECENT_SEARCHES = 8
    private val SEARCH_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp", "tiff", "tif")
    private val DEDICATED_TAB_FEATURE_TARGETS = setOf(
        "feat_projects",
        "feat_chief",
        "feat_scheduled_tasks",
        "feat_miniprograms",
    )

    private fun loadRecentSearchesFromPrefs(prefs: android.content.SharedPreferences) {
        val raw = prefs.getString(PREF_RECENT_SEARCHES, null) ?: return
        runCatching {
            val arr = org.json.JSONArray(raw)
            recentSearches.clear()
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "").trim()
                if (item.isNotEmpty() && recentSearches.none { it.equals(item, ignoreCase = true) }) {
                    recentSearches.add(item)
                }
                if (recentSearches.size >= MAX_RECENT_SEARCHES) break
            }
        }
    }

    private fun persistRecentSearches() {
        val ctx = appContext ?: return
        runCatching {
            val arr = org.json.JSONArray()
            recentSearches.take(MAX_RECENT_SEARCHES).forEach { arr.put(it) }
            ctx.getSharedPreferences("milo_app_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_RECENT_SEARCHES, arr.toString())
                .apply()
        }
    }

    fun recordRecentSearch(raw: String) {
        val q = raw.trim()
        if (q.isEmpty()) return
        recentSearches.removeAll { it.equals(q, ignoreCase = true) }
        recentSearches.add(0, q)
        while (recentSearches.size > MAX_RECENT_SEARCHES) {
            recentSearches.removeAt(recentSearches.lastIndex)
        }
        persistRecentSearches()
    }

    fun removeRecentSearch(raw: String) {
        val q = raw.trim()
        if (recentSearches.removeAll { it.equals(q, ignoreCase = true) }) {
            persistRecentSearches()
            notifyChanged()
        }
    }

    fun clearRecentSearches() {
        if (recentSearches.isEmpty()) return
        recentSearches.clear()
        persistRecentSearches()
        notifyChanged()
    }

    fun recordStudioArtworkLocal(artwork: StudioArtwork) {
        studioArtworks.removeAll {
            it.id == artwork.id ||
                (artwork.downloadPath.isNotBlank() && it.downloadPath == artwork.downloadPath)
        }
        studioArtworks.add(0, artwork)
        while (studioArtworks.size > 200) {
            studioArtworks.removeAt(studioArtworks.lastIndex)
        }
        notifyChanged()
    }

    fun openDrawingStudioWithPrompt(prompt: String = "") {
        val clean = prompt.trim()
        if (clean.isNotEmpty()) {
            pendingDrawingPrompt = clean
        }
        val tile = pinnableTiles.firstOrNull { it.targetId == "feat_drawing" } ?: return
        if (isTilePinned(tile)) {
            selectDockItem("dock_${tile.targetId}")
        } else {
            openPanelFeaturePreview(tile)
        }
    }

    fun consumePendingDrawingPrompt(): String? {
        val v = pendingDrawingPrompt
        pendingDrawingPrompt = null
        return v
    }

    private val SEARCH_WHITESPACE_REGEX = Regex("""\s+""")

    /** Lightweight shallow snapshot of searchable workspace collections safe to scan on a background thread. */
    internal data class SearchCorpusSnapshot(
        val projects: List<ProjectItem>,
        val scheduledTasks: List<ScheduledTaskItem>,
        val sessions: List<ChatSession>,
        val sessionMessages: Map<String, List<ChatMessage>>,
        val bots: List<BotContact>,
        val botsById: Map<String, BotContact>,
        val botConversations: List<BotConversation>,
        val botConvMainBubbles: Map<String, List<BotChatBubble>>,
        val botConvTopics: Map<String, List<Triple<String, String, List<BotChatBubble>>>>,
        val botConvSideChats: Map<String, List<Triple<String, String, List<BotChatBubble>>>>,
        val studioArtworks: List<StudioArtwork>,
        val miniPrograms: List<MiniProgramItem>,
        val pinnableTiles: List<PinnableTile>,
        val plugins: List<PluginExtension>,
        val recentSearches: List<String>,
        val curHostId: String,
        val showOtherDevices: Boolean,
    )

    internal fun captureSearchCorpusSnapshot(): SearchCorpusSnapshot {
        val projectsSnap = projects.toList()
        val tasksSnap = scheduledTasks.toList()
        val sessionsSnap = sessions.toList()
        val sessionMsgsMap = HashMap<String, List<ChatMessage>>(sessionsSnap.size)
        for (s in sessionsSnap) {
            sessionMsgsMap[s.id] = s.messages.toList()
        }
        val botsSnap = bots.toList()
        val botsMap = HashMap<String, BotContact>(botsSnap.size)
        for (b in botsSnap) botsMap[b.id] = b
        val convsSnap = botConversations.toList()
        val mainBubbles = HashMap<String, List<BotChatBubble>>(convsSnap.size)
        val topicsMap = HashMap<String, List<Triple<String, String, List<BotChatBubble>>>>(convsSnap.size)
        val sidesMap = HashMap<String, List<Triple<String, String, List<BotChatBubble>>>>(convsSnap.size)
        for (c in convsSnap) {
            mainBubbles[c.id] = c.messages.toList()
            if (c.topics.isNotEmpty()) {
                topicsMap[c.id] = c.topics.map { Triple(it.id, it.title, it.messages.toList()) }
            }
            if (c.sideChats.isNotEmpty()) {
                sidesMap[c.id] = c.sideChats.map { Triple(it.id, it.title, it.messages.toList()) }
            }
        }
        return SearchCorpusSnapshot(
            projects = projectsSnap,
            scheduledTasks = tasksSnap,
            sessions = sessionsSnap,
            sessionMessages = sessionMsgsMap,
            bots = botsSnap,
            botsById = botsMap,
            botConversations = convsSnap,
            botConvMainBubbles = mainBubbles,
            botConvTopics = topicsMap,
            botConvSideChats = sidesMap,
            studioArtworks = studioArtworks.toList(),
            miniPrograms = miniPrograms.toList(),
            pinnableTiles = pinnableTiles.toList(),
            plugins = plugins.toList(),
            recentSearches = recentSearches.toList(),
            curHostId = currentHostId(),
            showOtherDevices = showOtherDevices,
        )
    }

    private fun bodyContainsQuery(text: String, query: String, tokens: List<String>): Boolean {
        if (text.isEmpty()) return false
        if (text.contains(query, ignoreCase = true)) return true
        return tokens.size > 1 && tokens.all { tok -> text.contains(tok, ignoreCase = true) }
    }

    private fun matchesSearchField(
        candidate: String,
        query: String,
        tokens: List<String>,
        allowPinyin: Boolean = true,
        queryUpper: String = query.uppercase(Locale.ROOT),
        isAlphaNumQuery: Boolean = query.all { it.isLetterOrDigit() },
    ): Boolean {
        if (candidate.isEmpty()) return false
        if (query.isEmpty()) return true
        if (candidate.contains(query, ignoreCase = true)) return true
        if (tokens.size > 1 && tokens.all { tok -> candidate.contains(tok, ignoreCase = true) }) return true
        // Skip expensive fuzzy scoring & Pinyin indexing on multi-KB bodies; keep them for titles/names/short snippets.
        if (candidate.length > PinyinIndexer.MAX_PINYIN_INDEX_CHARS) return false
        if (NativePhysicsEngine.fuzzyScore(query, candidate) > 0) return true
        if (allowPinyin && isAlphaNumQuery) {
            val initials = PinyinIndexer.initialsKey(candidate)
            if (initials.isNotEmpty() && initials.contains(queryUpper)) {
                return true
            }
        }
        return false
    }

    private fun extractMatchSnippet(text: String, query: String, tokens: List<String>, maxLen: Int = 84): String {
        if (text.isBlank()) return ""
        // Fast pre-slice around first match for very long bodies so we don't normalize/regex-replace multi-KB text.
        val window = if (text.length > 512 && query.isNotEmpty()) {
            val hit = text.indexOf(query, ignoreCase = true).let { d ->
                if (d >= 0) d else tokens.firstNotNullOfOrNull { tok -> text.indexOf(tok, ignoreCase = true).takeIf { it >= 0 } } ?: 0
            }
            val ws = (hit - 80).coerceAtLeast(0)
            val we = (ws + 320).coerceAtMost(text.length)
            text.substring(ws, we)
        } else if (text.length > 512) {
            text.substring(0, 320)
        } else {
            text
        }
        val clean = window
            .replace("**", "")
            .replace("`", "")
            .replace('\n', ' ')
            .replace(SEARCH_WHITESPACE_REGEX, " ")
            .trim()
        if (clean.isEmpty()) return ""
        if (query.isEmpty() || clean.length <= maxLen) return clean
        val idx = clean.indexOf(query, ignoreCase = true).let { direct ->
            if (direct >= 0) {
                direct
            } else {
                tokens.firstNotNullOfOrNull { tok ->
                    clean.indexOf(tok, ignoreCase = true).takeIf { it >= 0 }
                } ?: 0
            }
        }
        val start = (idx - 22).coerceAtLeast(0)
        val end = (start + maxLen).coerceAtMost(clean.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < clean.length) "…" else ""
        return prefix + clean.substring(start, end).trim() + suffix
    }

    private fun searchBotConversationTitle(conv: BotConversation, botsById: Map<String, BotContact>? = null): String {
        val raw = conv.title.trim()
        if (raw.isNotEmpty()) return MiloL10n.localize(raw)
        val bot = botsById?.get(conv.botId) ?: botById(conv.botId)
        return if (bot != null) MiloL10n.localize(bot.name) else L("助手对话", "Bot Chat")
    }

    private fun isImageAttachmentForSearch(att: ComposerAttachment): Boolean {
        if (att.kind == AttachmentKind.IMAGE || att.kind == AttachmentKind.CAMERA_PHOTO) return true
        if (att.kind == AttachmentKind.VIDEO) return false
        if (att.mimeType?.lowercase(Locale.US)?.startsWith("image/") == true) return true
        return att.inferredExtension().lowercase(Locale.US) in SEARCH_IMAGE_EXTS
    }

    private fun attachmentDedupKey(att: ComposerAttachment): String =
        att.remotePath?.trim()?.takeIf { it.isNotEmpty() }
            ?: att.uriString?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${att.name}:${att.id}"

    internal fun recentMediaAndFiles(
        limit: Int = 10,
        corpus: SearchCorpusSnapshot = captureSearchCorpusSnapshot(),
    ): List<RecentMediaCardItem> {
        val res = searchWorkspace(
            query = "",
            category = SearchCategory.ALL,
            filters = SearchFilterOptions(includeArchivedChats = true),
            corpus = corpus,
            onlyMediaAndDocs = true,
        )
        val imgs = res.images.take(limit).map { RecentMediaCardItem.ImageCard(it) }
        val docs = res.documents.asSequence().filter { it.attachment != null }.take(limit).map { RecentMediaCardItem.DocumentCard(it) }.toList()
        return (imgs + docs)
            .sortedByDescending { it.createdAtMs }
            .take(limit)
    }

    fun searchWorkspace(
        query: String,
        category: SearchCategory = SearchCategory.ALL,
        filters: SearchFilterOptions = SearchFilterOptions(),
    ): WorkspaceSearchResult = searchWorkspace(
        query = query,
        category = category,
        filters = filters,
        corpus = captureSearchCorpusSnapshot(),
        onlyMediaAndDocs = false,
    )

    internal fun searchWorkspace(
        query: String,
        category: SearchCategory = SearchCategory.ALL,
        filters: SearchFilterOptions = SearchFilterOptions(),
        corpus: SearchCorpusSnapshot,
        onlyMediaAndDocs: Boolean = false,
    ): WorkspaceSearchResult {
        val q = query.trim()
        val tokens = if (q.isEmpty()) emptyList() else q.split(SEARCH_WHITESPACE_REGEX).filter { it.isNotEmpty() }
        val qUpper = q.uppercase(Locale.ROOT)
        val isAlphaNumQ = q.isNotEmpty() && q.all { it.isLetterOrDigit() }

        val wantProjects = !onlyMediaAndDocs && (category == SearchCategory.ALL || category == SearchCategory.PROJECTS)
        val wantTasks = !onlyMediaAndDocs && (category == SearchCategory.ALL || category == SearchCategory.TASKS)
        val wantChats = !onlyMediaAndDocs && (category == SearchCategory.ALL || category == SearchCategory.CHATS)
        val wantBots = !onlyMediaAndDocs && (category == SearchCategory.ALL || category == SearchCategory.BOTS) &&
            filters.botScope != SearchBotScopeFilter.MESSAGES_ONLY
        val wantBotMsgs = !onlyMediaAndDocs && (category == SearchCategory.ALL || category == SearchCategory.BOTS) &&
            filters.botScope != SearchBotScopeFilter.CONTACTS_ONLY
        val wantImages = onlyMediaAndDocs || category == SearchCategory.ALL || category == SearchCategory.IMAGES
        val wantDocs = onlyMediaAndDocs || category == SearchCategory.ALL || category == SearchCategory.DOCUMENTS
        val wantMiniPrograms = !onlyMediaAndDocs && (category == SearchCategory.ALL || category == SearchCategory.MINI_PROGRAMS)
        val wantTools = !onlyMediaAndDocs && (category == SearchCategory.ALL || category == SearchCategory.TOOLS)

        val matchedProjects = if (wantProjects) {
            corpus.projects
                .filter { proj ->
                    q.isEmpty() ||
                        matchesSearchField(proj.name, q, tokens, true, qUpper, isAlphaNumQ) ||
                        matchesSearchField(proj.subtitle, q, tokens, true, qUpper, isAlphaNumQ) ||
                        matchesSearchField(proj.branch, q, tokens, false, qUpper, isAlphaNumQ) ||
                        matchesSearchField(proj.workspacePath, q, tokens, false, qUpper, isAlphaNumQ)
                }
                .sortedWith(
                    compareByDescending<ProjectItem> { if (q.isNotEmpty() && it.name.contains(q, ignoreCase = true)) 1 else 0 }
                        .thenByDescending { it.isPinned },
                )
        } else {
            emptyList()
        }

        val matchedTasks = if (wantTasks) {
            corpus.scheduledTasks.filter { task ->
                q.isEmpty() ||
                    matchesSearchField(task.title, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(task.prompt, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(task.cadence.label, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(task.timeLabel, q, tokens, false, qUpper, isAlphaNumQ) ||
                    matchesSearchField(task.modelName, q, tokens, false, qUpper, isAlphaNumQ)
            }
        } else {
            emptyList()
        }

        val imageHits = if (wantImages) mutableListOf<SearchImageHit>() else null
        val seenImageKeys = if (wantImages) LinkedHashSet<String>() else null
        val docHits = if (wantDocs) mutableListOf<SearchDocumentHit>() else null
        val seenDocKeys = if (wantDocs) LinkedHashSet<String>() else null

        if (wantImages && filters.imageScope != SearchImageScopeFilter.CONVERSATION_ONLY) {
            corpus.studioArtworks.forEach { art ->
                val dedupKey = art.downloadPath.trim().ifEmpty { art.localPath?.trim().orEmpty().ifEmpty { art.id } }
                val matched = q.isEmpty() ||
                    matchesSearchField(art.prompt, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(art.style, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(art.ratio, q, tokens, false, qUpper, isAlphaNumQ) ||
                    matchesSearchField(art.fileName, q, tokens, false, qUpper, isAlphaNumQ) ||
                    matchesSearchField(art.providerUsed.orEmpty(), q, tokens, false, qUpper, isAlphaNumQ)
                if (matched && seenImageKeys!!.add(dedupKey)) {
                    val att = ComposerAttachment(
                        id = "art_${art.id}",
                        kind = AttachmentKind.IMAGE,
                        name = art.fileName.ifBlank { "${art.id}.png" },
                        uriString = art.localPath?.takeIf { it.isNotBlank() }?.let {
                            if (it.startsWith("file://") || it.startsWith("content://")) it else "file://$it"
                        } ?: art.downloadPath.takeIf { it.isNotBlank() },
                        remotePath = art.downloadPath.takeIf { it.isNotBlank() },
                        mimeType = "image/png",
                    )
                    val title = art.prompt.ifBlank { art.fileName.ifBlank { L("AI 绘画作品", "AI Artwork") } }
                    val styleText = listOfNotNull(
                        art.style.takeIf { it.isNotBlank() }?.let { MiloL10n.localize(it) },
                        art.ratio.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    imageHits!!.add(
                        SearchImageHit(
                            id = "img_art_${art.id}",
                            title = title,
                            subtitle = styleText.ifBlank { L("AI 绘画", "AI Drawing") },
                            source = SearchImageSource.STUDIO_ARTWORK,
                            attachment = att,
                            artwork = art,
                            createdAtMs = art.createdAtMs,
                        ),
                    )
                }
            }
        }

        // Single pass over sessions: simultaneously matches chats, chat image attachments, and chat documents/diffs!
        val sessionSnippets = linkedMapOf<String, String>()
        val scoredSessions = if (wantChats && q.isNotEmpty()) ArrayList<Pair<ChatSession, Int>>() else null
        val emptyQuerySessions = if (wantChats && q.isEmpty()) ArrayList<ChatSession>() else null
        val wantSessionImages = wantImages && filters.imageScope != SearchImageScopeFilter.STUDIO_ONLY
        if (wantChats || wantSessionImages || wantDocs) {
            val taskSessionIds = if (wantChats) corpus.scheduledTasks.map { it.sessionId }.toHashSet() else emptySet()
            corpus.sessions.forEach { sess ->
                if (sess.parentSessionId != null) return@forEach
                val msgs = corpus.sessionMessages[sess.id].orEmpty()
                val baseTs = sess.updatedAtMs
                val sessTitleMatched = q.isEmpty() || matchesSearchField(sess.title, q, tokens, true, qUpper, isAlphaNumQ)

                // Collect chat images & docs/diffs in this same session pass.
                if (wantSessionImages || wantDocs) {
                    msgs.forEachIndexed { msgIdx, msg ->
                        val ts = if (baseTs > 0L) baseTs + msgIdx else msgIdx.toLong()
                        var msgBodyHitCached: Boolean? = null
                        fun msgBodyHit(): Boolean {
                            msgBodyHitCached?.let { return it }
                            val res = bodyContainsQuery(msg.text, q, tokens)
                            msgBodyHitCached = res
                            return res
                        }
                        if (msg.attachments.isNotEmpty()) {
                            msg.attachments.forEach { att ->
                                val isImg = isImageAttachmentForSearch(att)
                                if (isImg && wantSessionImages) {
                                    val dedupKey = attachmentDedupKey(att)
                                    val matched = q.isEmpty() ||
                                        sessTitleMatched ||
                                        matchesSearchField(att.name, q, tokens, true, qUpper, isAlphaNumQ) ||
                                        msgBodyHit()
                                    if (matched && seenImageKeys!!.add(dedupKey)) {
                                        imageHits!!.add(
                                            SearchImageHit(
                                                id = "img_chat_${sess.id}_${msg.id}_${att.id}",
                                                title = att.name.ifBlank { sess.title },
                                                subtitle = sess.title.ifBlank { L("聊天", "Chat") },
                                                source = SearchImageSource.CHAT_ATTACHMENT,
                                                attachment = att,
                                                sessionId = sess.id,
                                                createdAtMs = ts,
                                            ),
                                        )
                                    }
                                } else if (!isImg && wantDocs) {
                                    val dedupKey = attachmentDedupKey(att)
                                    val ext = att.inferredExtension()
                                    val matched = q.isEmpty() ||
                                        sessTitleMatched ||
                                        matchesSearchField(att.name, q, tokens, true, qUpper, isAlphaNumQ) ||
                                        matchesSearchField(ext, q, tokens, false, qUpper, isAlphaNumQ) ||
                                        msgBodyHit()
                                    if (matched && seenDocKeys!!.add(dedupKey)) {
                                        val sizePart = att.formattedSizeLabel()?.let { " · $it" }.orEmpty()
                                        docHits!!.add(
                                            SearchDocumentHit(
                                                id = "doc_chat_${sess.id}_${msg.id}_${att.id}",
                                                title = att.name.ifBlank { ext },
                                                subtitle = "${sess.title.ifBlank { L("聊天", "Chat") }}$sizePart",
                                                extensionBadge = ext,
                                                attachment = att,
                                                sessionId = sess.id,
                                                createdAtMs = ts,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                        if (wantDocs) {
                            msg.runDiffCard?.files?.forEach { df ->
                                val fileName = df.path.substringAfterLast('/')
                                val ext = fileName.substringAfterLast('.', "DIFF").uppercase(Locale.US).take(6)
                                val dedupKey = "diff_${sess.id}_${msg.id}_${df.path}"
                                val matched = q.isEmpty() ||
                                    sessTitleMatched ||
                                    matchesSearchField(df.path, q, tokens, false, qUpper, isAlphaNumQ)
                                if (matched && seenDocKeys!!.add(dedupKey)) {
                                    docHits!!.add(
                                        SearchDocumentHit(
                                            id = dedupKey,
                                            title = fileName.ifBlank { df.path },
                                            subtitle = "${sess.title} · +${df.additions} / -${df.deletions}",
                                            extensionBadge = ext,
                                            diffPath = df.path,
                                            sessionId = sess.id,
                                            createdAtMs = ts,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }

                if (wantChats) {
                    val eligible = (filters.includeArchivedChats || !sess.isArchived) &&
                        (msgs.isNotEmpty() ||
                            sess.draftText.isNotBlank() ||
                            (sess.title != "新对话" && sess.title != "New Chat" && !sess.title.startsWith("独立会话 #") && sess.id !in taskSessionIds))
                    if (eligible) {
                        if (q.isEmpty()) {
                            emptyQuerySessions!!.add(sess)
                        } else {
                            val titleExact = sess.title.contains(q, ignoreCase = true)
                            val titleStarts = sess.title.startsWith(q, ignoreCase = true)
                            val titleFuzzy = NativePhysicsEngine.fuzzyScore(q, sess.title)
                            val draftHit = bodyContainsQuery(sess.draftText, q, tokens)
                            var matchedMsg: ChatMessage? = null
                            var matchedMsgTextHit = false
                            var matchedMsgCodeHit = false
                            var matchedAttName: String? = null
                            for (i in msgs.lastIndex downTo 0) {
                                val msg = msgs[i]
                                val tHit = bodyContainsQuery(msg.text, q, tokens)
                                val cHit = !tHit && msg.codeSnippet != null && bodyContainsQuery(msg.codeSnippet, q, tokens)
                                val aHit = if (!tHit && !cHit) msg.attachments.firstOrNull { bodyContainsQuery(it.name, q, tokens) }?.name else null
                                if (tHit || cHit || aHit != null) {
                                    matchedMsg = msg
                                    matchedMsgTextHit = tHit
                                    matchedMsgCodeHit = cHit
                                    matchedAttName = aHit
                                    break
                                }
                            }
                            val score = when {
                                titleStarts -> 5000 + titleFuzzy.coerceAtLeast(0)
                                titleExact -> 4000 + titleFuzzy.coerceAtLeast(0)
                                titleFuzzy > 0 -> 1500 + titleFuzzy
                                sessTitleMatched -> 1200
                                draftHit -> 900
                                matchedMsg != null -> 500
                                else -> 0
                            }
                            if (score > 0) {
                                val excerptSource = when {
                                    matchedMsg != null && matchedMsgTextHit -> matchedMsg.text
                                    matchedMsg != null && matchedMsgCodeHit -> matchedMsg.codeSnippet.orEmpty()
                                    matchedAttName != null -> matchedAttName
                                    draftHit -> sess.draftText
                                    else -> msgs.lastOrNull { it.text.isNotBlank() }?.text.orEmpty()
                                }
                                if (excerptSource.isNotBlank()) {
                                    sessionSnippets[sess.id] = extractMatchSnippet(excerptSource, q, tokens)
                                }
                                val archivePenalty = if (sess.isArchived) -200 else 0
                                scoredSessions!!.add(sess to (score + (if (sess.isPinned) 150 else 0) + archivePenalty))
                            }
                        }
                    }
                }
            }
        }

        val matchedSessions = if (!wantChats) {
            emptyList()
        } else if (q.isEmpty()) {
            emptyQuerySessions!!
                .sortedWith(
                    compareByDescending<ChatSession> { !it.isArchived }
                        .thenByDescending { it.isPinned }
                        .thenByDescending { it.updatedAtMs },
                )
                .also { list ->
                    list.forEach { s ->
                        val preview = s.draftText.trim().takeIf { it.isNotEmpty() }
                            ?: corpus.sessionMessages[s.id]?.lastOrNull { it.text.isNotBlank() }?.text.orEmpty()
                        if (preview.isNotEmpty()) {
                            sessionSnippets[s.id] = extractMatchSnippet(preview, "", emptyList())
                        }
                    }
                }
        } else {
            scoredSessions!!
                .sortedWith(
                    compareByDescending<Pair<ChatSession, Int>> { it.second }
                        .thenByDescending { it.first.isPinned }
                        .thenByDescending { it.first.updatedAtMs },
                )
                .map { it.first }
        }

        val curHost = corpus.curHostId
        val matchedBots = if (wantBots) {
            corpus.bots
                .filter { bot ->
                    (corpus.showOtherDevices || bot.hostId == curHost || bot.hostId.isBlank()) && (
                        q.isEmpty() ||
                            matchesSearchField(bot.name, q, tokens, true, qUpper, isAlphaNumQ) ||
                            matchesSearchField(bot.handle, q, tokens, false, qUpper, isAlphaNumQ) ||
                            matchesSearchField(bot.roleTag, q, tokens, true, qUpper, isAlphaNumQ) ||
                            matchesSearchField(bot.category, q, tokens, true, qUpper, isAlphaNumQ) ||
                            matchesSearchField(bot.model, q, tokens, false, qUpper, isAlphaNumQ) ||
                            bot.skills.any { matchesSearchField(it, q, tokens, true, qUpper, isAlphaNumQ) } ||
                            bot.memories.any { bodyContainsQuery(it, q, tokens) } ||
                            bodyContainsQuery(bot.memoryMarkdown, q, tokens) ||
                            bodyContainsQuery(bot.soulPrompt, q, tokens)
                        )
                }
                .sortedWith(
                    compareByDescending<BotContact> { if (q.isNotEmpty() && it.name.contains(q, ignoreCase = true)) 1 else 0 }
                        .thenByDescending { it.roleKind == BotRoleKind.DISPATCHER }
                        .thenByDescending { it.isStarred },
                )
        } else {
            emptyList()
        }

        // Single pass over botConversations: simultaneously collects botMessages, bot images, and bot documents/diffs!
        val botMsgHits = if (wantBotMsgs) mutableListOf<SearchBotMessageHit>() else null
        if (wantBotMsgs || wantSessionImages || wantDocs) {
            corpus.botConversations.forEach { conv ->
                val convVisibleForBotMsg = corpus.showOtherDevices || conv.hostId.isBlank() || conv.hostId == curHost
                val convTitle = searchBotConversationTitle(conv, corpus.botsById)
                val convTitleHit = q.isEmpty() || matchesSearchField(convTitle, q, tokens, true, qUpper, isAlphaNumQ)
                val isGroup = conv.kind == BotConvKind.GROUP

                fun scanBucket(
                    bubbles: List<BotChatBubble>,
                    topicId: String?,
                    topicTitle: String?,
                    sideChatId: String?,
                    sideChatTitle: String?,
                ) {
                    val scopeLabel = topicTitle ?: sideChatTitle
                    val scopeHit = scopeLabel != null && matchesSearchField(scopeLabel, q, tokens, true, qUpper, isAlphaNumQ)
                    bubbles.forEach { bubble ->
                        if (bubble.isContextResetMarker) return@forEach
                        var bodyTextHitCached: Boolean? = null
                        fun bubbleBodyHit(): Boolean {
                            bodyTextHitCached?.let { return it }
                            val res = bodyContainsQuery(bubble.text, q, tokens)
                            bodyTextHitCached = res
                            return res
                        }

                        if (wantBotMsgs && convVisibleForBotMsg) {
                            val forwardText = bubble.forwardRecord?.let { "${it.title} ${it.lines.joinToString(" ")}" }.orEmpty()
                            val attNames = if (bubble.attachments.isNotEmpty()) bubble.attachments.joinToString(" ") { it.name } else ""
                            val bodyHit = q.isEmpty() ||
                                convTitleHit ||
                                scopeHit ||
                                bubbleBodyHit() ||
                                (forwardText.isNotEmpty() && bodyContainsQuery(forwardText, q, tokens)) ||
                                (attNames.isNotEmpty() && bodyContainsQuery(attNames, q, tokens))
                            if (bodyHit) {
                                val rawText = bubble.text.ifBlank {
                                    bubble.forwardRecord?.title
                                        ?: bubble.attachments.firstOrNull()?.let { "[${it.kind.label}] ${it.name}" }
                                        ?: ""
                                }
                                if (rawText.isNotBlank()) {
                                    val speaker = if (bubble.isFromUser) null else (bubble.speakerBotId?.let { corpus.botsById[it] } ?: corpus.botsById[conv.botId])
                                    val senderName = if (bubble.isFromUser) L("我", "Me") else (speaker?.name ?: L("助手", "Bot"))
                                    botMsgHits!!.add(
                                        SearchBotMessageHit(
                                            id = "bmsg_${conv.id}_${topicId ?: sideChatId ?: "main"}_${bubble.id}",
                                            conversationId = conv.id,
                                            conversationTitle = convTitle,
                                            isGroup = isGroup,
                                            topicId = topicId,
                                            topicTitle = topicTitle,
                                            sideChatId = sideChatId,
                                            sideChatTitle = sideChatTitle,
                                            bubbleId = bubble.id,
                                            senderName = senderName,
                                            speakerBot = speaker,
                                            snippet = extractMatchSnippet(rawText, q, tokens),
                                            timestamp = bubble.timestamp,
                                            createdAtMs = bubble.createdAtMs,
                                        ),
                                    )
                                }
                            }
                        }

                        if ((wantSessionImages || wantDocs) && bubble.attachments.isNotEmpty()) {
                            val effectiveScopeId = topicId ?: sideChatId
                            bubble.attachments.forEach { att ->
                                val isImg = isImageAttachmentForSearch(att)
                                if (isImg && wantSessionImages) {
                                    val dedupKey = attachmentDedupKey(att)
                                    val matched = q.isEmpty() ||
                                        convTitleHit ||
                                        scopeHit ||
                                        matchesSearchField(att.name, q, tokens, true, qUpper, isAlphaNumQ) ||
                                        bubbleBodyHit()
                                    if (matched && seenImageKeys!!.add(dedupKey)) {
                                        imageHits!!.add(
                                            SearchImageHit(
                                                id = "img_bot_${conv.id}_${bubble.id}_${att.id}",
                                                title = att.name.ifBlank { convTitle },
                                                subtitle = if (scopeLabel != null) "$convTitle · #$scopeLabel" else convTitle,
                                                source = SearchImageSource.BOT_ATTACHMENT,
                                                attachment = att,
                                                botConversationId = conv.id,
                                                botTopicId = effectiveScopeId,
                                                botBubbleId = bubble.id,
                                                createdAtMs = bubble.createdAtMs,
                                            ),
                                        )
                                    }
                                } else if (!isImg && wantDocs) {
                                    val dedupKey = attachmentDedupKey(att)
                                    val ext = att.inferredExtension()
                                    val matched = q.isEmpty() ||
                                        convTitleHit ||
                                        scopeHit ||
                                        matchesSearchField(att.name, q, tokens, true, qUpper, isAlphaNumQ) ||
                                        matchesSearchField(ext, q, tokens, false, qUpper, isAlphaNumQ) ||
                                        bubbleBodyHit()
                                    if (matched && seenDocKeys!!.add(dedupKey)) {
                                        val sizePart = att.formattedSizeLabel()?.let { " · $it" }.orEmpty()
                                        val loc = if (scopeLabel != null) "$convTitle · #$scopeLabel" else convTitle
                                        docHits!!.add(
                                            SearchDocumentHit(
                                                id = "doc_bot_${conv.id}_${bubble.id}_${att.id}",
                                                title = att.name.ifBlank { ext },
                                                subtitle = "$loc$sizePart",
                                                extensionBadge = ext,
                                                attachment = att,
                                                botConversationId = conv.id,
                                                botTopicId = effectiveScopeId,
                                                botBubbleId = bubble.id,
                                                createdAtMs = bubble.createdAtMs,
                                            ),
                                        )
                                    }
                                }
                            }
                        }

                        if (wantDocs) {
                            val effectiveScopeId = topicId ?: sideChatId
                            bubble.runDiffCard?.files?.forEach { df ->
                                val fileName = df.path.substringAfterLast('/')
                                val ext = fileName.substringAfterLast('.', "DIFF").uppercase(Locale.US).take(6)
                                val dedupKey = "diff_bot_${conv.id}_${bubble.id}_${df.path}"
                                val matched = q.isEmpty() ||
                                    convTitleHit ||
                                    matchesSearchField(df.path, q, tokens, false, qUpper, isAlphaNumQ)
                                if (matched && seenDocKeys!!.add(dedupKey)) {
                                    docHits!!.add(
                                        SearchDocumentHit(
                                            id = dedupKey,
                                            title = fileName.ifBlank { df.path },
                                            subtitle = "$convTitle · +${df.additions} / -${df.deletions}",
                                            extensionBadge = ext,
                                            diffPath = df.path,
                                            botConversationId = conv.id,
                                            botTopicId = effectiveScopeId,
                                            botBubbleId = bubble.id,
                                            createdAtMs = bubble.createdAtMs,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }

                scanBucket(corpus.botConvMainBubbles[conv.id].orEmpty(), null, null, null, null)
                corpus.botConvTopics[conv.id]?.forEach { (tid, tTitle, tMsgs) ->
                    scanBucket(tMsgs, tid, tTitle, null, null)
                }
                corpus.botConvSideChats[conv.id]?.forEach { (scId, scTitle, scMsgs) ->
                    scanBucket(scMsgs, null, null, scId, scTitle)
                }
            }
        }

        val matchedBotMessages = botMsgHits?.sortedByDescending { it.createdAtMs }?.take(60) ?: emptyList()
        val matchedImages = imageHits?.sortedByDescending { it.createdAtMs } ?: emptyList()
        val matchedDocuments = docHits?.sortedByDescending { it.createdAtMs } ?: emptyList()

        val matchedMiniPrograms = if (wantMiniPrograms) {
            corpus.miniPrograms.filter { mp ->
                val locName = MiloL10n.localize(mp.name)
                val locCat = MiloL10n.localize(mp.category)
                val locSummary = MiloL10n.localize(mp.summary)
                q.isEmpty() ||
                    matchesSearchField(mp.name, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(locName, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(mp.category, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(locCat, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(mp.summary, q, tokens, true, qUpper, isAlphaNumQ) ||
                    matchesSearchField(locSummary, q, tokens, true, qUpper, isAlphaNumQ)
            }
        } else {
            emptyList()
        }

        val matchedTools = if (wantTools) {
            buildList {
                if (filters.toolScope != SearchToolScopeFilter.ENABLED_PLUGINS_ONLY) {
                    corpus.pinnableTiles
                        .filter { it.kind == PinnableKind.FEATURE && it.targetId !in DEDICATED_TAB_FEATURE_TARGETS }
                        .forEach { tile ->
                            val locTitle = MiloL10n.localize(tile.title)
                            val locSub = MiloL10n.localize(tile.subtitle)
                            if (q.isEmpty() ||
                                matchesSearchField(tile.title, q, tokens, true, qUpper, isAlphaNumQ) ||
                                matchesSearchField(locTitle, q, tokens, true, qUpper, isAlphaNumQ) ||
                                matchesSearchField(tile.subtitle, q, tokens, true, qUpper, isAlphaNumQ) ||
                                matchesSearchField(locSub, q, tokens, true, qUpper, isAlphaNumQ)
                            ) {
                                add(
                                    SearchToolHit(
                                        id = "tool_studio_${tile.targetId}",
                                        kind = SearchToolKind.STUDIO,
                                        title = locTitle,
                                        subtitle = locSub,
                                        badge = L("工作台", "Studio"),
                                        icon = tile.icon,
                                        accentColor = tile.accentColor,
                                        tile = tile,
                                    ),
                                )
                            }
                        }
                }
                if (filters.toolScope != SearchToolScopeFilter.STUDIOS_ONLY) {
                    corpus.plugins
                        .filter { filters.toolScope != SearchToolScopeFilter.ENABLED_PLUGINS_ONLY || it.isEnabled }
                        .forEach { plugin ->
                            val locName = MiloL10n.localize(plugin.name)
                            val locDesc = MiloL10n.localize(plugin.description)
                            val locCat = MiloL10n.localize(plugin.category)
                            if (q.isEmpty() ||
                                matchesSearchField(plugin.name, q, tokens, true, qUpper, isAlphaNumQ) ||
                                matchesSearchField(locName, q, tokens, true, qUpper, isAlphaNumQ) ||
                                matchesSearchField(plugin.description, q, tokens, true, qUpper, isAlphaNumQ) ||
                                matchesSearchField(locDesc, q, tokens, true, qUpper, isAlphaNumQ) ||
                                matchesSearchField(plugin.category, q, tokens, true, qUpper, isAlphaNumQ) ||
                                matchesSearchField(locCat, q, tokens, true, qUpper, isAlphaNumQ)
                            ) {
                                add(
                                    SearchToolHit(
                                        id = "tool_plugin_${plugin.id}",
                                        kind = SearchToolKind.PLUGIN,
                                        title = locName,
                                        subtitle = locDesc,
                                        badge = if (plugin.isEnabled) L("已启用", "Enabled") else L("插件", "Plugin"),
                                        icon = AppIcon.PLUGIN,
                                        accentColor = plugin.accentColor,
                                        plugin = plugin,
                                    ),
                                )
                            }
                        }
                }
            }
        } else {
            emptyList()
        }

        return WorkspaceSearchResult(
            projects = matchedProjects,
            scheduledTasks = matchedTasks,
            sessions = matchedSessions,
            sessionSnippets = sessionSnippets,
            bots = matchedBots,
            botMessages = matchedBotMessages,
            images = matchedImages,
            documents = matchedDocuments,
            miniPrograms = matchedMiniPrograms,
            tools = matchedTools,
        )
    }

    internal fun restorePersistedChatState(snap: ChatPersistence.Snapshot) {
        projects.clear()
        projects.addAll(snap.projects)

        pinnableTiles.removeAll { it.kind == PinnableKind.PROJECT }
        snap.projects.forEach { proj ->
            pinnableTiles.add(
                PinnableTile(
                    id = "tile_${proj.id}",
                    title = proj.name,
                    subtitle = proj.subtitle.ifEmpty { "项目快捷入口 · ${proj.branch}" },
                    badge = "项目",
                    icon = AppIcon.FOLDER,
                    accentColor = proj.accentColor,
                    kind = PinnableKind.PROJECT,
                    targetId = proj.id,
                ),
            )
        }

        sessions.clear()
        snap.sessions.forEach { s ->
            sessions.add(sanitizeSessionReplayDuplicates(s))
        }

        scheduledTasks.clear()
        scheduledTasks.addAll(snap.scheduledTasks)

        themeMode = snap.themeMode
        themeOverrideSystemIsDark = snap.themeOverrideSystemIsDark
        themeReclaimedDuringRestore = reconcileRestoredThemeWithSystem()
        appLanguage = snap.appLanguage
        MiloL10n.setCurrent(effectiveLanguage)
        chatFontScale = snap.chatFontScale
        userBubblePreset = snap.userBubblePreset
        customUserBubbleColor = snap.customUserBubbleColor
        codeWordWrap = snap.codeWordWrap
        defaultWorkspaceIsolation = snap.defaultWorkspaceIsolation
        defaultProjectsRootPath = snap.defaultProjectsRootPath
        worktreeLocationMode = snap.worktreeLocationMode
        defaultBranchPrefix = snap.defaultBranchPrefix
        autoInitGitOnCreate = snap.autoInitGitOnCreate
        autoPullBeforeWorktree = snap.autoPullBeforeWorktree
        hapticsEnabled = snap.hapticsEnabled
        hapticConnectStyle = snap.hapticConnectStyle
        HapticsEngine.isEnabled = snap.hapticsEnabled
        HapticsEngine.connectStyle = snap.hapticConnectStyle
        notifyOnApprovalRequired = snap.notifyOnApprovalRequired
        notifyOnTaskComplete = snap.notifyOnTaskComplete
        keepBackgroundStreamAlive = snap.keepBackgroundStreamAlive
        defaultProviderName = snap.defaultProviderName
        defaultModelName = snap.defaultModelName
        defaultReasoningEffort = snap.defaultReasoningEffort
        defaultModelPermission = snap.defaultModelPermission
        defaultFastMode = snap.defaultFastMode
        midTurnSendMode = snap.midTurnSendMode
        hasUserExplicitDefaultModel = snap.hasUserExplicitDefaultModel
        hasUserExplicitDefaultPermission = snap.hasUserExplicitDefaultPermission

        // Restore persisted dock pins/order, mini-program scheme, plugin toggles, and showOtherDevices.
        miniProgramScheme = snap.miniProgramScheme
        showOtherDevices = snap.showOtherDevices
        if (snap.pluginEnabledStates.isNotEmpty()) {
            plugins.forEach { plugin ->
                snap.pluginEnabledStates[plugin.id]?.let { enabled ->
                    plugin.isEnabled = enabled
                }
            }
        }
        if (snap.dockItems.isNotEmpty()) {
            val validDock = snap.dockItems.filter { item ->
                when (item.kind) {
                    DockItemKind.CORE_CHAT, DockItemKind.CORE_BOT, DockItemKind.CORE_PANEL -> true
                    DockItemKind.PINNED_PROJECT -> projects.any { it.id == item.targetId }
                    DockItemKind.PINNED_FEATURE -> pinnableTiles.any { it.kind == PinnableKind.FEATURE && it.targetId == item.targetId }
                }
            }.distinctBy { it.id }.toMutableList()
            // Ensure the 3 core tabs always exist.
            val coreDefaults = listOf(
                DockBarItem(CORE_CHAT_ID, "会话", AppIcon.CHAT, DockItemKind.CORE_CHAT, 0xFF1A56DB.toInt(), CORE_CHAT_ID),
                DockBarItem(CORE_BOT_ID, "Bot", AppIcon.BOT, DockItemKind.CORE_BOT, 0xFF1F6F58.toInt(), CORE_BOT_ID),
                DockBarItem(CORE_PANEL_ID, "面板", AppIcon.PANEL, DockItemKind.CORE_PANEL, 0xFF475569.toInt(), CORE_PANEL_ID),
            )
            coreDefaults.forEach { core ->
                if (validDock.none { it.id == core.id }) validDock.add(core)
            }
            dockItems.clear()
            dockItems.addAll(validDock.take(MAX_DOCK_ITEMS))
            if (dockItems.none { it.id == activeDockId }) {
                activeDockId = CORE_CHAT_ID
            }
        }

        lastStandaloneSessionId = snap.lastStandaloneSessionId
        val validRoot = rootStandaloneSession()
        activeSessionId = if (sessions.any { it.id == snap.activeSessionId && !it.isArchived }) {
            snap.activeSessionId
        } else {
            validRoot.id
        }
        if (isSessionActivelyViewed(activeSessionId)) {
            markSessionReadInPlace(activeSessionId)
        }
    }

    fun consumeLastToastMessage(): String? {
        val t = lastToastMessage
        lastToastMessage = null
        return t
    }

    fun consumePendingNotificationBanner(): PendingNotificationBanner? {
        val b = pendingNotificationBanner
        pendingNotificationBanner = null
        return b
    }

    internal fun buildEnrichedAlertSpec(event: WireNotifyEvent): MiloStreamService.AlertSpec {
        val base = MiloStreamService.buildAlertSpecFromWire(event)
        val matchedConv = event.targetId.takeIf { it.isNotBlank() }?.let { tid ->
            botConversations.firstOrNull { it.id == tid }
        }
        val matchedSess = if (matchedConv == null) {
            event.targetId.takeIf { it.isNotBlank() }?.let { tid ->
                sessions.firstOrNull { it.id == tid }
            }
        } else {
            null
        }
        val resolvedType = when {
            base.targetType.isNotBlank() -> base.targetType
            matchedConv != null -> "bot"
            matchedSess != null -> "session"
            event.kind == "deviceApprovalRequired" -> "device"
            else -> ""
        }
        if (resolvedType == "bot") {
            val isGroup = base.isGroup || matchedConv?.kind == BotConvKind.GROUP
            val speakerBot = when {
                event.senderId.isNotBlank() -> botById(event.senderId)
                !isGroup && matchedConv != null -> botById(matchedConv.botId)
                else -> null
            }
            val convName = when {
                base.conversationName.isNotBlank() -> base.conversationName
                matchedConv != null && isGroup -> matchedConv.title.ifBlank { conversationDisplayName(matchedConv) }
                matchedConv != null -> conversationDisplayName(matchedConv)
                speakerBot != null -> speakerBot.name
                else -> ""
            }
            val senderName = base.senderName.ifBlank { speakerBot?.name ?: convName }
            val avatarStyle = speakerBot?.avatarStyle ?: base.senderAvatarStyle
            val avatarColor = speakerBot?.avatarColor ?: base.senderAvatarColor ?: avatarStyle?.defaultColor
            return base.copy(
                targetType = "bot",
                senderId = base.senderId.ifBlank { speakerBot?.id.orEmpty() },
                senderName = senderName,
                senderAvatarStyle = avatarStyle,
                senderAvatarColor = avatarColor,
                conversationName = convName,
                isGroup = isGroup,
            )
        }
        if (resolvedType == "session") {
            val sessTitle = base.conversationName.ifBlank {
                matchedSess?.title?.takeIf { it.isNotBlank() } ?: base.senderName
            }
            return base.copy(
                targetType = "session",
                senderId = base.senderId.ifBlank { event.targetId },
                senderName = base.senderName.ifBlank { sessTitle },
                conversationName = sessTitle,
            )
        }
        return base.copy(targetType = resolvedType)
    }

    private fun BotConversation.matchesBotNotification(senderId: String, kind: String): Boolean {
        if (this.kind == BotConvKind.GROUP) {
            return kind != "proactive_spark" && kind != "proactive_status" && kind != "routine_alert"
        }
        return senderId.isBlank() || senderId == botId
    }

    private fun readyBotNotificationTarget(id: String): BotConversation? =
        botConversations.firstOrNull { it.id == id && (it.kind == BotConvKind.GROUP || botById(it.botId) != null) }

    internal fun handleIncomingNotify(event: WireNotifyEvent) {
        val spec = buildEnrichedAlertSpec(event)
        val targetBotConv = if (spec.targetType == "bot" && spec.targetId.isNotBlank()) {
            botConversations.firstOrNull { it.id == spec.targetId }
        } else {
            null
        }
        val isImmediateSystemAlert = spec.kind == "deviceApprovalRequired" || spec.kind == "proactive_status"
        if (!isImmediateSystemAlert && targetBotConv != null && (targetBotConv.isMuted || !targetBotConv.matchesBotNotification(spec.senderId, spec.kind))) return
        val viewingTarget = spec.targetId.isNotBlank() && when (spec.targetType) {
            "bot" -> isBotConversationScopeActivelyViewed(spec.targetId, spec.topicId, spec.sideChatId)
            "session" -> isSessionActivelyViewed(spec.targetId)
            else -> isBotConversationScopeActivelyViewed(spec.targetId, spec.topicId, spec.sideChatId) ||
                isSessionActivelyViewed(spec.targetId)
        }
        if (viewingTarget && spec.kind != "deviceApprovalRequired" && spec.kind != "proactive_status") return
        val enabled = when (spec.kind) {
            "deviceApprovalRequired", "proactive_status" -> true
            "approval_required" -> notifyOnApprovalRequired
            "task_complete", "routine_alert", "proactive_spark", "subagent_complete" -> notifyOnTaskComplete
            else -> false
        }
        if (!enabled) return

        val presentation = MiloStreamService.resolvePresentation(spec)
        val navTarget = MiloStreamService.NotificationTarget(
            targetType = presentation.targetType,
            targetId = spec.targetId,
            topicId = spec.topicId,
            sideChatId = spec.sideChatId,
            bubbleId = spec.bubbleId,
            senderId = spec.senderId,
            kind = spec.kind,
        )
        if (isAppInForeground) {
            val bannerTitle = if (presentation.isGroupConversation && presentation.conversationTitle.isNotBlank()) {
                "${presentation.conversationTitle} · ${presentation.senderName}"
            } else {
                presentation.contentTitle
            }
            pendingNotificationBanner = PendingNotificationBanner(
                title = bannerTitle,
                body = presentation.messageBody,
                avatarStyle = spec.senderAvatarStyle,
                avatarColor = spec.senderAvatarColor,
                fallbackGlyph = presentation.senderName.ifBlank { presentation.contentTitle },
                target = navTarget,
            )
            notifyChanged(persistChat = false, persistBot = false)
        } else {
            appContext?.let { ctx -> MiloStreamService.postAlert(ctx, spec) }
        }
    }

    fun openNotificationTarget(target: MiloStreamService.NotificationTarget): Boolean {
        if (!target.isNavigable) return false
        val resolvedType = when {
            target.targetType.isNotBlank() -> target.targetType.lowercase()
            target.kind == "deviceApprovalRequired" -> "device"
            botConversations.any { it.id == target.targetId } -> "bot"
            sessions.any { it.id == target.targetId } -> "session"
            else -> MiloStreamService.inferTargetType(target.targetType, target.kind, target.targetId)
        }
        if (resolvedType == "device") {
            pendingNotificationTarget = null
            activeMiniProgram = null
            openSettings(SettingsRoute.HOSTS)
            appContext?.let { ctx ->
                MiloStreamService.cancelAlertForTarget(
                    ctx,
                    targetType = "device",
                    targetId = target.targetId,
                    cancelAllScopesForTarget = true,
                )
            }
            return true
        }
        if (resolvedType == "bot") {
            val conv = readyBotNotificationTarget(target.targetId)
            if (conv == null) {
                pendingNotificationTarget = target.copy(targetType = "bot")
                pendingNotificationTargetAtMs = System.currentTimeMillis()
                return false
            }
            pendingNotificationTarget = null
            if (!conv.matchesBotNotification(target.senderId, target.kind)) return false
            activeMiniProgram = null
            clearPanelFeaturePreview()
            if (chatSubPage == ChatSubPage.SETTINGS) {
                chatSubPage = ChatSubPage.CHAT
                settingsRoute = SettingsRoute.ROOT
            }
            val highlightBubble = target.bubbleId.takeIf { it.isNotBlank() }
            val wantedTopic = target.topicId.takeIf { it.isNotBlank() }
            val wantedSide = target.sideChatId.takeIf { it.isNotBlank() }
            val hasChiefDock = dockItems.any { it.id == DOCK_CHIEF_ID }
            if (hasChiefDock && conv.kind != BotConvKind.GROUP && conv.id == currentChiefConversationId()) {
                markBotConversationReadInPlace(
                    conv = conv,
                    targetSideChatId = wantedSide,
                    highlightBubbleId = highlightBubble,
                    forceScope = true,
                )
                pendingBotJumpConvId = if (highlightBubble != null) conv.id else null
                pendingBotJumpBubbleId = highlightBubble
                activeDockId = DOCK_CHIEF_ID
                botNavStack.clear()
                lastBotExitWasBack = false
                appContext?.let { ctx ->
                    MiloStreamService.cancelAlertForTarget(
                        ctx,
                        targetType = "bot",
                        targetId = conv.id,
                        sideChatId = conv.activeSideChatId.orEmpty(),
                    )
                }
                notifyChanged()
                return true
            }
            openBotConversation(
                conversationId = conv.id,
                fromProfile = false,
                targetTopicId = wantedTopic,
                highlightBubbleId = highlightBubble,
                preserveActiveDock = false,
                targetSideChatId = wantedSide,
                forceScope = true,
            )
            return true
        }
        if (resolvedType == "session") {
            val sess = sessions.firstOrNull { it.id == target.targetId }
            if (sess == null) {
                pendingNotificationTarget = target.copy(targetType = "session")
                pendingNotificationTargetAtMs = System.currentTimeMillis()
                return false
            }
            pendingNotificationTarget = null
            selectSession(sess.id, allowArchived = true, forceChatDock = true)
            return true
        }
        // Fallback when targetType couldn't be determined before sync completed
        pendingNotificationTarget = target
        pendingNotificationTargetAtMs = System.currentTimeMillis()
        return false
    }

    private fun tryFulfillPendingNotificationTarget() {
        val pending = pendingNotificationTarget ?: return
        if (System.currentTimeMillis() - pendingNotificationTargetAtMs > 15_000L) {
            pendingNotificationTarget = null
            return
        }
        val exists = when (pending.targetType) {
            "bot" -> readyBotNotificationTarget(pending.targetId) != null
            "session" -> sessions.any { it.id == pending.targetId }
            "device" -> true
            else -> botConversations.any { it.id == pending.targetId } || sessions.any { it.id == pending.targetId }
        }
        if (exists) {
            openNotificationTarget(pending)
        }
    }

    fun evalLiveSandboxBlocking(language: String, code: String): JSONObject? {
        if (!MiloRemoteClient.isConnected) return null
        val res = MiloRemoteClient.callRPCBlocking(
            "sandbox.eval",
            JSONObject().apply {
                put("language", language)
                put("code", code)
            },
            10000L,
        ) ?: return null
        return res.optJSONObject("result")
    }

    private fun applyLiveModelCatalog(incoming: List<ModelOption>) {
        if (incoming.isEmpty()) return
        val mergedCatalog = incoming.map { it.sanitized() }.toMutableList()
        providerConfigs.values.forEach { cfg ->
            cfg.customModels.forEach { customName ->
                val cleanName = customName.trim()
                if (cleanName.isNotEmpty() && mergedCatalog.none { it.provider == cfg.provider && it.name == cleanName }) {
                    mergedCatalog.add(
                        ModelOption(
                            provider = cfg.provider,
                            name = cleanName,
                            tag = "自定义",
                            contextWindowTokens = 128_000,
                        ),
                    )
                }
            }
        }
        modelCatalog = mergedCatalog
        val enabledProviders = providerSubscriptions.filter { it.isEnabled }.map { it.provider }.toSet()
        val quick = mergedCatalog
            .filter { enabledProviders.isEmpty() || it.provider in enabledProviders }
            .distinctBy { it.provider }
            .map { it.name }
            .ifEmpty { mergedCatalog.distinctBy { it.provider }.map { it.name } }
        availableModels = quick

        val fallbackOpt = mergedCatalog.firstOrNull { enabledProviders.isEmpty() || it.provider in enabledProviders }
            ?: mergedCatalog.firstOrNull()
            ?: return

        val (normDefModel, hintedDefEffort) = normalizeLegacyModelName(defaultProviderName, defaultModelName)
        defaultModelName = normDefModel
        if (hintedDefEffort != null) {
            defaultReasoningEffort = hintedDefEffort
        }
        val defProviderEnabled = enabledProviders.isEmpty() || defaultProviderName in enabledProviders
        val defValid = mergedCatalog.any { it.provider == defaultProviderName && it.name == defaultModelName } &&
            defProviderEnabled
        if (!defValid) {
            val provModels = mergedCatalog.filter { it.provider == defaultProviderName }
            if (hasUserExplicitDefaultModel && defProviderEnabled && provModels.isEmpty()) {
                defaultReasoningEffort = coerceEffortForModel(defaultProviderName, defaultModelName, defaultReasoningEffort)
            } else {
                val provFirst = provModels.firstOrNull { enabledProviders.isEmpty() || it.provider in enabledProviders }
                val chosen = if (hasUserExplicitDefaultModel && defProviderEnabled) {
                    provFirst
                } else {
                    provFirst ?: fallbackOpt
                }
                if (chosen != null) {
                    defaultProviderName = chosen.provider
                    defaultModelName = chosen.name
                    defaultReasoningEffort = resolveEffortForModelSwitch(chosen.provider, chosen.name)
                    defaultFastMode = defaultFastMode && chosen.supportsFastMode
                }
            }
        } else {
            defaultReasoningEffort = coerceEffortForModel(defaultProviderName, defaultModelName, defaultReasoningEffort)
        }

        for (idx in sessions.indices) {
            val rawS = sessions[idx]
            val (normName, hintedEff) = normalizeLegacyModelName(rawS.providerName, rawS.modelName)
            val s = if (normName != rawS.modelName || hintedEff != null) {
                rawS.copy(
                    modelName = normName,
                    reasoningEffort = hintedEff ?: rawS.reasoningEffort,
                )
            } else {
                rawS
            }
            val sProviderEnabled = enabledProviders.isEmpty() || s.providerName in enabledProviders
            val valid = mergedCatalog.any { it.provider == s.providerName && it.name == s.modelName } && sProviderEnabled
            if (!valid) {
                val provModels = mergedCatalog.filter { it.provider == s.providerName }
                val preserveUserChoice = hasUserExplicitDefaultModel &&
                    s.providerName == defaultProviderName &&
                    sProviderEnabled &&
                    provModels.isEmpty()
                if (!preserveUserChoice) {
                    val provFirst = provModels.firstOrNull { enabledProviders.isEmpty() || it.provider in enabledProviders }
                    val chosen = provFirst ?: fallbackOpt
                    sessions[idx] = s.copy(
                        providerName = chosen.provider,
                        modelName = chosen.name,
                        reasoningEffort = resolveEffortForModelSwitch(chosen.provider, chosen.name),
                        fastMode = s.fastMode && chosen.supportsFastMode,
                    )
                }
            } else {
                val coercedEffort = coerceEffortForModel(s.providerName, s.modelName, s.reasoningEffort)
                val matched = modelOptionFor(s.providerName, s.modelName)
                val nextFast = s.fastMode && (matched?.supportsFastMode == true)
                if (coercedEffort != s.reasoningEffort || nextFast != s.fastMode || s !== rawS) {
                    sessions[idx] = s.copy(reasoningEffort = coercedEffort, fastMode = nextFast)
                }
            }
        }

        for (idx in bots.indices) {
            val rawB = bots[idx]
            val (normName, hintedEff) = normalizeLegacyModelName(rawB.providerName, rawB.model)
            val b = if (normName != rawB.model || hintedEff != null) {
                rawB.copy(
                    model = normName,
                    effort = hintedEff ?: rawB.effort,
                )
            } else {
                rawB
            }
            val valid = mergedCatalog.any { it.provider == b.providerName && it.name == b.model } &&
                (enabledProviders.isEmpty() || b.providerName in enabledProviders)
            if (!valid) {
                val provFirst = mergedCatalog.firstOrNull {
                    it.provider == b.providerName && (enabledProviders.isEmpty() || it.provider in enabledProviders)
                }
                val chosen = provFirst ?: fallbackOpt
                bots[idx] = b.copy(
                    providerName = chosen.provider,
                    model = chosen.name,
                    effort = resolveEffortForModelSwitch(chosen.provider, chosen.name),
                    fastMode = b.fastMode && chosen.supportsFastMode,
                )
            } else {
                val coercedEffort = coerceEffortForModel(b.providerName, b.model, b.effort)
                val matched = modelOptionFor(b.providerName, b.model)
                val nextFast = b.fastMode && (matched?.supportsFastMode == true)
                if (coercedEffort != b.effort || nextFast != b.fastMode || b !== rawB) {
                    bots[idx] = b.copy(effort = coercedEffort, fastMode = nextFast)
                }
            }
        }

        for (conv in botConversations) {
            if (conv.kind == BotConvKind.GROUP) {
                clearGroupSessionOverrides(conv)
                continue
            }
            val bot = botById(conv.botId)
            val rawOverrideModel = conv.sessionModelOverride
            if (rawOverrideModel != null) {
                val baseProv = conv.sessionProviderOverride ?: bot?.providerName ?: defaultProviderName
                val (normModel, hintedEff) = normalizeLegacyModelName(baseProv, rawOverrideModel)
                conv.sessionModelOverride = normModel
                if (hintedEff != null && conv.sessionEffortOverride == null) {
                    conv.sessionEffortOverride = hintedEff
                }
            }
            val curEffortOverride = conv.sessionEffortOverride
            if (curEffortOverride != null) {
                val effModel = conv.sessionModelOverride ?: bot?.model ?: defaultModelName
                val effProv = conv.sessionProviderOverride
                    ?: modelOptionFor(bot?.providerName ?: defaultProviderName, effModel)?.provider
                    ?: bot?.providerName
                    ?: defaultProviderName
                conv.sessionEffortOverride = coerceEffortForModel(effProv, effModel, curEffortOverride)
            }
        }
    }

    fun mergeSubagentWorktree(subagentId: String, onDone: (Boolean, String) -> Unit) {
        if (!MiloRemoteClient.isConnected) {
            onDone(false, "未连接宿主机")
            return
        }
        Thread {
            val res = MiloRemoteClient.mergeSubagentBlocking(subagentId)
            postToMain { onDone(res.first, res.second) }
        }.start()
    }

    fun fetchGitStatusAsync(projectId: String, onDone: (GitStatusSummary?) -> Unit) {
        Thread {
            val res = MiloRemoteClient.fetchGitStatusBlocking(projectId)
            postToMain { onDone(res) }
        }.start()
    }

    fun checkoutGitBranchAsync(projectId: String, branch: String, create: Boolean, onDone: (Boolean, String) -> Unit) {
        Thread {
            val res = MiloRemoteClient.checkoutGitBranchBlocking(projectId, branch, create)
            postToMain { onDone(res.first, res.second) }
        }.start()
    }

    fun commitGitChangesAsync(projectId: String, message: String, push: Boolean, onDone: (Boolean, String) -> Unit) {
        Thread {
            val res = MiloRemoteClient.commitGitChangesBlocking(projectId, message, push)
            postToMain { onDone(res.first, res.second) }
        }.start()
    }

    fun createPullRequestAsync(projectId: String, title: String, body: String, base: String, onDone: (Boolean, String) -> Unit) {
        Thread {
            val res = MiloRemoteClient.createPullRequestBlocking(projectId, title, body, base)
            postToMain { onDone(res.first, res.second) }
        }.start()
    }

    fun listWorkspaceScriptsAsync(projectId: String, onDone: (List<WorkspaceScript>) -> Unit) {
        Thread {
            val res = MiloRemoteClient.listWorkspaceScriptsBlocking(projectId)
            postToMain { onDone(res) }
        }.start()
    }

    fun startWorkspaceScriptAsync(projectId: String, scriptId: String, onDone: (Boolean, String) -> Unit) {
        Thread {
            val res = MiloRemoteClient.startWorkspaceScriptBlocking(projectId, scriptId)
            postToMain { onDone(res.first, res.second) }
        }.start()
    }

    fun stopWorkspaceScriptAsync(projectId: String, scriptId: String, onDone: (Boolean) -> Unit) {
        Thread {
            val res = MiloRemoteClient.stopWorkspaceScriptBlocking(projectId, scriptId)
            postToMain { onDone(res) }
        }.start()
    }

    fun execHostTerminalAsync(projectId: String?, command: String, onDone: (Triple<String, Long, String>?) -> Unit) {
        Thread {
            val res = MiloRemoteClient.execTerminalBlocking(projectId, activeSessionId, command)
            postToMain { onDone(res) }
        }.start()
    }

    fun generateStudioImageAsync(
        prompt: String,
        style: String,
        ratio: String,
        providerName: String = "",
        onDone: (Triple<String, String, String>?) -> Unit,
    ) {
        val originHostSid = loadedWorkspaceServerId
        Thread {
            val res = MiloRemoteClient.generateStudioImageBlocking(prompt, style, ratio, providerName)
            postToMain {
                if (originHostSid != loadedWorkspaceServerId) {
                    onDone(null)
                    return@postToMain
                }
                if (res != null && res.second.isNotBlank()) {
                    val dl = res.second
                    val fname = dl.substringAfterLast('/').ifBlank { "studio_${System.currentTimeMillis()}.png" }
                    recordStudioArtworkLocal(
                        StudioArtwork(
                            id = "art_local_${System.currentTimeMillis()}",
                            prompt = prompt.trim(),
                            style = style.trim(),
                            ratio = ratio.trim(),
                            fileName = fname,
                            downloadPath = dl,
                            localPath = res.first.takeIf { it.isNotBlank() },
                            providerUsed = res.third.takeIf { it.isNotBlank() },
                            createdAtMs = System.currentTimeMillis(),
                        ),
                    )
                }
                onDone(res)
            }
        }.start()
    }

    fun runQuickLLMAsync(
        task: String,
        input: String,
        targetLang: String = "",
        providerName: String = defaultProviderName,
        modelName: String = defaultModelName,
        onDone: (Triple<Boolean, String, String>) -> Unit,
    ) {
        Thread {
            val res = if (MiloRemoteClient.isConnected) {
                MiloRemoteClient.runQuickLLMBlocking(task, input, targetLang, providerName, modelName)
            } else {
                val ctx = appContext
                if (ctx != null && MobileDirectApiClient.hasProviderKey(ctx, providerName)) {
                    val out = StringBuilder()
                    val sys = when (task) {
                        "translate" -> "Translate the text accurately and naturally${if (targetLang.isNotBlank()) " into $targetLang" else ""}. Output only the translated result."
                        "prompt" -> "Refine and optimize the user's prompt into a structured, production-ready system/task prompt."
                        "research" -> "Provide a thorough, structured technical research report with sections and clear actionable takeaways."
                        else -> "Respond concisely and accurately."
                    }
                    val err = MobileDirectApiClient.streamChat(
                        context = ctx,
                        provider = providerName,
                        model = modelName,
                        systemPrompt = sys,
                        messages = listOf("user" to input),
                        onChunk = { out.append(it) },
                    )
                    if (err == null) Triple(true, out.toString(), modelName) else Triple(false, err, modelName)
                } else {
                    Triple(false, "未连接宿主机，且「$providerName」未配置移动端直连 API Key。", modelName)
                }
            }
            postToMain { onDone(res) }
        }.start()
    }

    fun executeHTTPProxyAsync(method: String, urlStr: String, body: String, onDone: (Triple<Int, String, Long>) -> Unit) {
        Thread {
            val res = MiloRemoteClient.executeHTTPProxyBlocking(method, urlStr, body)
            postToMain { onDone(res) }
        }.start()
    }

    private fun isRunLocalStepUid(uid: String): Boolean {
        val u = uid.trim()
        if (u.isEmpty() || u == "agy_thought_usage" || u == "agy_plan") return true
        for (prefix in arrayOf("call_", "item_", "step_", "fc_", "toolu_")) {
            if (u.startsWith(prefix)) {
                val rest = u.substring(prefix.length)
                if (rest.isNotEmpty() && rest.all { it in '0'..'9' }) return true
            }
        }
        return false
    }

    private fun runLocalStepSig(st: BotProcessStep): String =
        "${st.uid.trim()}\u0000${st.title.trim()}\u0000${st.command.trim()}"

    /**
     * Extracts the exact first 40 Unicode code points of `raw.trim()` in O(1) time without
     * scanning or copying the remainder of large (50 KB - 200 KB) thinking strings.
     * Returns `null` if `raw.trim()` has fewer than 40 code points.
     */
    private fun trimmedLeading40CodePoints(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val len = raw.length
        var start = 0
        while (start < len && raw[start].isWhitespace()) start++
        if (len - start < 40) return null
        var end = len
        while (end > start && raw[end - 1].isWhitespace()) end--
        if (end - start < 40) return null
        var idx = start
        var count = 0
        while (idx < end && count < 40) {
            val cp = raw.codePointAt(idx)
            idx += Character.charCount(cp)
            count++
        }
        return if (count == 40 && idx <= end) raw.substring(start, idx) else null
    }

    /**
     * Sound and complete O(M + S) zero-false-negative pre-check: returns `false` (skipping all list
     * copies, string trims, and step-signature allocations) when no assistant message shares either
     * a >= 40 code-point thinking prefix or a non-run-local tool step UID with an earlier turn.
     */
    private fun hasSessionReplayCandidateFast(messages: List<ChatMessage>): Boolean {
        var seenThinkPrefixes: HashSet<String>? = null
        var seenGlobalUids: HashSet<String>? = null
        for (i in messages.indices) {
            val m = messages[i]
            if (m.isUser) continue
            val p40 = trimmedLeading40CodePoints(m.thinkingText)
            if (p40 != null) {
                val set = seenThinkPrefixes ?: HashSet<String>(messages.size).also { seenThinkPrefixes = it }
                if (!set.add(p40)) return true
            }
            val steps = m.processSteps
            if (steps.isNotEmpty()) {
                for (si in steps.indices) {
                    val uid = steps[si].uid.trim()
                    if (uid.isEmpty() || isRunLocalStepUid(uid)) continue
                    val set = seenGlobalUids ?: HashSet<String>(32).also { seenGlobalUids = it }
                    if (!set.add(uid)) return true
                }
            }
        }
        return false
    }

    internal fun sanitizeSessionReplayDuplicates(session: ChatSession): ChatSession {
        var working = session
        var hasRunaway = false
        for (m in working.messages) {
            if (!m.isUser && m.text.length > 2_048 && m.text.contains("://")) {
                hasRunaway = true
                break
            }
        }
        if (hasRunaway) {
            var changedUrls = false
            val cleanedMsgs = ArrayList<ChatMessage>(working.messages.size)
            for (m in working.messages) {
                if (!m.isUser && m.text.length > 2_048) {
                    val clean = com.nexusai.app.ui.chat.ChatMarkdownRenderer.sanitizeRunawayMarkdownUrls(m.text)
                    if (clean !== m.text && clean != m.text) {
                        cleanedMsgs.add(m.copy(text = clean))
                        changedUrls = true
                        continue
                    }
                }
                cleanedMsgs.add(m)
            }
            if (changedUrls) {
                working = working.copy(messages = cleanedMsgs)
            }
        }
        if (working.messages.size < 2 || !hasSessionReplayCandidateFast(working.messages)) {
            return working
        }
        val msgs = working.messages.toMutableList()
        var anyChanged = false
        for (pass in 0 until 16) {
            var passChanged = false
            for (j in msgs.size - 1 downTo 1) {
                if (msgs[j].isUser) continue
                var thinkingReplayed = false
                var curThinkTrim = msgs[j].thinkingText?.trim().orEmpty()
                if (curThinkTrim.isNotEmpty()) {
                    var strippedThink = true
                    while (strippedThink && curThinkTrim.isNotEmpty()) {
                        strippedThink = false
                        for (k in j - 1 downTo 0) {
                            if (msgs[k].isUser) continue
                            val prevThinkTrim = msgs[k].thinkingText?.trim().orEmpty()
                            if (prevThinkTrim.isNotEmpty() &&
                                prevThinkTrim.codePointCount(0, prevThinkTrim.length) >= 40 &&
                                curThinkTrim.startsWith(prevThinkTrim)
                            ) {
                                curThinkTrim = curThinkTrim.substring(prevThinkTrim.length).trim()
                                msgs[j] = msgs[j].copy(thinkingText = curThinkTrim.ifEmpty { null })
                                thinkingReplayed = true
                                passChanged = true
                                strippedThink = true
                                break
                            }
                        }
                    }
                }
                var stepsReplayed = false
                if (msgs[j].processSteps.isNotEmpty()) {
                    val seenUniqueUids = HashSet<String>()
                    val seenLocalSigs = HashSet<String>()
                    for (k in 0 until j) {
                        if (msgs[k].isUser) continue
                        for (st in msgs[k].processSteps) {
                            val uid = st.uid.trim()
                            if (uid.isEmpty() || uid == "agy_thought_usage") continue
                            if (isRunLocalStepUid(uid)) {
                                seenLocalSigs.add(runLocalStepSig(st))
                            } else {
                                seenUniqueUids.add(uid)
                            }
                        }
                    }
                    val hasUniqueOverlap = msgs[j].processSteps.any { st ->
                        val uid = st.uid.trim()
                        uid.isNotEmpty() && !isRunLocalStepUid(uid) && seenUniqueUids.contains(uid)
                    }
                    if (hasUniqueOverlap || thinkingReplayed) {
                        val filtered = msgs[j].processSteps.filter { st ->
                            val uid = st.uid.trim()
                            when {
                                uid.isEmpty() || uid == "agy_thought_usage" -> true
                                isRunLocalStepUid(uid) -> !(thinkingReplayed && seenLocalSigs.contains(runLocalStepSig(st)))
                                else -> !seenUniqueUids.contains(uid)
                            }
                        }
                        if (filtered.size != msgs[j].processSteps.size) {
                            msgs[j] = msgs[j].copy(processSteps = filtered)
                            stepsReplayed = true
                            passChanged = true
                        }
                    }
                }
                var curTrim = msgs[j].text.trim()
                val hasReplayEvidence = thinkingReplayed || stepsReplayed
                if (curTrim.isNotEmpty() && hasReplayEvidence) {
                    var strippedText = true
                    while (strippedText && curTrim.isNotEmpty()) {
                        strippedText = false
                        for (k in j - 1 downTo 0) {
                            if (msgs[k].isUser) continue
                            val prevTrim = msgs[k].text.trim()
                            val prevLen = prevTrim.codePointCount(0, prevTrim.length)
                            if (prevLen >= 40 && curTrim.startsWith(prevTrim)) {
                                val rem = curTrim.substring(prevTrim.length).trim()
                                if (rem.isNotEmpty()) {
                                    curTrim = rem
                                    msgs[j] = msgs[j].copy(text = rem)
                                    passChanged = true
                                    strippedText = true
                                    break
                                }
                            }
                        }
                    }
                }
            }
            if (!passChanged) break
            anyChanged = true
        }
        return if (anyChanged) working.copy(messages = msgs) else working
    }

    private fun reconcileIncomingSession(
        incoming: ChatSession,
        prev: ChatSession?,
        nowMs: Long,
        syncReadBackToRemote: Boolean,
    ): ChatSession {
        var next = sanitizeSessionReplayDuplicates(incoming)
        val existingAttsById = HashMap<String, ComposerAttachment>()
        if (prev != null) {
            prev.messages.forEach { m -> m.attachments.forEach { existingAttsById[it.id] = it } }
            prev.stagedAttachments.forEach { existingAttsById[it.id] = it }
            prev.queuedPrompts.forEach { qp -> qp.attachments.forEach { existingAttsById[it.id] = it } }
        }
        val mergedMessages = next.messages.map { m ->
            if (m.attachments.isEmpty()) m else m.copy(attachments = mergePreservedAttachments(m.attachments, existingAttsById))
        }.toMutableList()
        val mergedQueued = next.queuedPrompts.map { qp ->
            if (qp.attachments.isEmpty()) qp else qp.copy(attachments = mergePreservedAttachments(qp.attachments, existingAttsById))
        }
        next = next.copy(messages = mergedMessages, queuedPrompts = mergedQueued)
        // Composer drafts are strictly local per-device state; remote snapshots/deltas must never resurrect deleted drafts.
        val mergedDraft = prev?.draftText.orEmpty()
        val mergedAtts = if (prev != null && next.stagedAttachments.isEmpty() && prev.stagedAttachments.isNotEmpty()) {
            prev.stagedAttachments
        } else {
            mergePreservedAttachments(next.stagedAttachments, existingAttsById)
        }
        if (mergedDraft != next.draftText || mergedAtts != next.stagedAttachments) {
            next = next.copy(draftText = mergedDraft, stagedAttachments = mergedAtts)
        }
        val stateAdvanced = prev != null && (
            prev.messages.size != next.messages.size ||
                prev.isRunning != next.isRunning ||
                (next.messages.lastOrNull()?.text?.length ?: 0) != (prev.messages.lastOrNull()?.text?.length ?: 0)
            )
        val embeddedMs = if (next.updatedAtMs <= 0L) SessionTimeFormatter.resolveSessionUpdatedAtMs(next, nowMs) else 0L
        val resolvedMs = when {
            next.updatedAtMs > 0L -> next.updatedAtMs
            embeddedMs > 0L -> embeddedMs
            stateAdvanced -> nowMs
            prev != null && prev.updatedAtMs > 0L -> prev.updatedAtMs
            else -> 0L
        }
        val cleanUpdatedAt = if (!next.isRunning && next.subagentStatus != SubAgentStatus.RUNNING && next.updatedAt == "进行中") {
            "刚刚"
        } else {
            next.updatedAt
        }
        val activelyViewed = isSessionActivelyViewed(next.id)
        val parentActivelyViewed = next.parentSessionId?.let { isSessionActivelyViewed(it) } == true
        val clearReview = activelyViewed && next.id == activeSessionId && next.parentSessionId != null && next.subagentStatus == SubAgentStatus.NEEDS_REVIEW
        val clearUnread = next.hasUnreadCompletion && (
            activelyViewed ||
                (parentActivelyViewed && next.subagentStatus == SubAgentStatus.FAILED)
            )
        if ((clearUnread || clearReview) && syncReadBackToRemote) {
            sendSessionMarkReadRpcIfNeeded(next.id)
        }
        return next.copy(
            updatedAt = cleanUpdatedAt,
            updatedAtMs = resolvedMs,
            hasUnreadCompletion = if (clearUnread) false else next.hasUnreadCompletion,
            subagentStatus = if (clearReview) SubAgentStatus.COMPLETED else next.subagentStatus,
        )
    }

    private fun applyRemoteSettings(st: WireExecutionSettings) {
        defaultWorkspaceIsolation = st.defaultWorkspaceIsolation
        if (st.defaultProjectsRootPath.isNotBlank()) defaultProjectsRootPath = st.defaultProjectsRootPath
        worktreeLocationMode = st.worktreeLocationMode
        if (st.defaultBranchPrefix.isNotBlank()) defaultBranchPrefix = st.defaultBranchPrefix
        autoInitGitOnCreate = st.autoInitGitOnCreate
        autoPullBeforeWorktree = st.autoPullBeforeWorktree
        midTurnSendMode = st.midTurnSendMode
        val remoteProv = st.defaultProviderName?.trim().orEmpty()
        val remoteModel = st.defaultModelName?.trim().orEmpty()
        if (remoteProv.isNotEmpty() && remoteModel.isNotEmpty()) {
            defaultProviderName = remoteProv
            defaultModelName = remoteModel
            hasUserExplicitDefaultModel = true
        }
        st.defaultReasoningEffort?.let { eff ->
            defaultReasoningEffort = coerceEffortForModel(defaultProviderName, defaultModelName, eff)
        }
        st.defaultModelPermission?.let { perm ->
            defaultModelPermission = perm
            hasUserExplicitDefaultPermission = true
        }
        st.defaultFastMode?.let { fast ->
            defaultFastMode = fast
        }
    }

    private fun syncProjectTileAndDock(proj: ProjectItem) {
        val tile = PinnableTile(
            id = "tile_${proj.id}",
            title = proj.name,
            subtitle = proj.subtitle.ifEmpty { "项目快捷入口 · ${proj.branch}" },
            badge = "项目",
            icon = AppIcon.FOLDER,
            accentColor = proj.accentColor,
            kind = PinnableKind.PROJECT,
            targetId = proj.id,
        )
        val tIdx = pinnableTiles.indexOfFirst { it.kind == PinnableKind.PROJECT && it.targetId == proj.id }
        if (tIdx >= 0) {
            pinnableTiles[tIdx] = tile
        } else {
            pinnableTiles.add(tile)
        }
        for (di in dockItems.indices) {
            val d = dockItems[di]
            if (d.kind == DockItemKind.PINNED_PROJECT && d.targetId == proj.id) {
                dockItems[di] = d.copy(title = proj.name, accentColor = proj.accentColor)
            }
        }
    }

    private fun preservingBotConvLocalState(
        incoming: BotConversation,
        old: BotConversation?,
        fromRemote: Boolean = true,
    ): BotConversation {
        // Composer drafts are strictly local per-device state. On remote snapshots/deltas, always keep
        // this device's local draft (including empty string after send/delete) and ignore stale remote drafts.
        val mergedDraft = if (fromRemote) old?.draftText.orEmpty() else incoming.draftText
        fun mergeLiveBubbleLocalState(
            incomingList: MutableList<BotChatBubble>,
            oldList: List<BotChatBubble>?,
        ): MutableList<BotChatBubble> {
            if (oldList.isNullOrEmpty() || incomingList.isEmpty()) return incomingList
            val oldById = oldList.associateBy { it.id }
            return incomingList.map { b ->
                val prev = oldById[b.id] ?: return@map b
                val keepCreatedAt = (
                    !b.isFromUser &&
                        b.deliveryStatus == BotDeliveryStatus.REPLYING &&
                        prev.deliveryStatus == BotDeliveryStatus.REPLYING &&
                        prev.createdAtMs > 0L
                    ) || (b.createdAtMs <= 0L && prev.createdAtMs > 0L)
                val nextCreatedAt = if (keepCreatedAt) prev.createdAtMs else b.createdAtMs
                // Process-trace expansion is strictly local UI state per device; keep it stable across remote updates.
                val nextExpanded = if (fromRemote) prev.isProcessExpanded else b.isProcessExpanded
                if (nextCreatedAt != b.createdAtMs || nextExpanded != b.isProcessExpanded) {
                    b.copy(createdAtMs = nextCreatedAt, isProcessExpanded = nextExpanded)
                } else {
                    b
                }
            }.toMutableList()
        }
        val mergedMessages = mergeLiveBubbleLocalState(incoming.messages, old?.messages)
        val mergedSideChats = incoming.sideChats.map { sc ->
            val oldSc = old?.sideChats?.firstOrNull { it.id == sc.id }
            val scMsgs = mergeLiveBubbleLocalState(sc.messages, oldSc?.messages)
            val scDraft = if (fromRemote) oldSc?.draftText.orEmpty() else sc.draftText
            sc.copy(draftText = scDraft, messages = scMsgs)
        }.toMutableList()
        val mergedTopics = incoming.topics.map { tp ->
            val oldTp = old?.topics?.firstOrNull { it.id == tp.id }
            val tpMsgs = mergeLiveBubbleLocalState(tp.messages, oldTp?.messages)
            val tpDraft = if (fromRemote) oldTp?.draftText.orEmpty() else tp.draftText
            tp.copy(draftText = tpDraft, messages = tpMsgs)
        }.toMutableList()
        val baseCopy = incoming.copy(
            messages = mergedMessages,
            draftText = mergedDraft,
            sideChats = mergedSideChats,
            topics = mergedTopics,
        )
        val embeddedMs = SessionTimeFormatter.resolveBotConversationUpdatedAtMs(baseCopy)
        val resolvedUpdatedAtMs = when {
            baseCopy.updatedAtMs > 0L && baseCopy.updatedAtMs >= embeddedMs -> baseCopy.updatedAtMs
            embeddedMs > 0L -> embeddedMs
            old != null && old.updatedAtMs > 0L && baseCopy.lastTime != "就绪" -> old.updatedAtMs
            else -> baseCopy.updatedAtMs
        }
        return preservingBotConvAttachments(
            if (resolvedUpdatedAtMs != baseCopy.updatedAtMs) {
                baseCopy.copy(updatedAtMs = resolvedUpdatedAtMs)
            } else {
                baseCopy
            },
            old,
        )
    }

    internal fun applyRemoteSnapshot(snap: WireSnapshotPayload) {
        isRemoteConnected = true
        cancelDisconnectNoticeTimer()
        hasNotifiedConnectionFailure = false
        suppressDisconnectToastUntilConnected = false
        val incomingSid = snap.serverId.trim()
        val sameWorkspace = loadedWorkspaceServerId == null ||
            incomingSid.isEmpty() ||
            loadedWorkspaceServerId == incomingSid
        if (incomingSid.isNotEmpty()) {
            loadedWorkspaceServerId = incomingSid
        }
        if (snap.rev > 0L) {
            loadedWorkspaceRev = snap.rev
        }
        activeHostTunnelUrl = snap.tunnelUrl
        activeRemoteHostVersion = snap.hostVersion.trim()
        activeHostTailscaleEndpoints = snap.tailscaleEndpoints
        if (snap.relayUrl.isNotBlank()) activeRelayUrl = snap.relayUrl
        if (MiloRemoteClient.activeSafetyCode.isNotBlank()) activeSafetyCode = MiloRemoteClient.activeSafetyCode
        if (MiloRemoteClient.activeE2EEProtocol.isNotBlank()) activeE2EEProtocol = MiloRemoteClient.activeE2EEProtocol
        activeTransportLabel = MiloRemoteClient.activeTransportKind.label
        snap.hostEndpoints.forEach { (id, ep) -> hostEndpoints[id] = ep }

        projects.clear()
        projects.addAll(snap.projects)
        pinnableTiles.removeAll { it.kind == PinnableKind.PROJECT }
        val validProjectIds = snap.projects.map { it.id }.toSet()
        dockItems.removeAll { it.kind == DockItemKind.PINNED_PROJECT && it.targetId !in validProjectIds }
        if (dockItems.none { it.id == activeDockId }) activeDockId = CORE_CHAT_ID
        snap.projects.forEach { proj -> syncProjectTileAndDock(proj) }
        if (snap.sessions.isNotEmpty() || snap.rev > 0L) {
            val prevMap = if (sameWorkspace) sessions.associateBy { it.id } else emptyMap()
            val nowMs = System.currentTimeMillis()
            sessions.clear()
            snap.sessions.forEach { ws ->
                sessions.add(reconcileIncomingSession(ws, prevMap[ws.id], nowMs, syncReadBackToRemote = true))
            }
            reconcileExplicitlyViewingArchivedSession()
            if (!isActiveSessionValidInList()) {
                val activeParentId = sessions.firstOrNull { it.id == activeSessionId }?.parentSessionId
                val fallback = activeParentId?.let { pid -> sessions.firstOrNull { it.id == pid && !it.isArchived } }
                    ?: sessions.firstOrNull { !it.isArchived && it.parentSessionId == null }
                    ?: sessions.firstOrNull { !it.isArchived }
                    ?: sessions.firstOrNull()
                fallback?.let { activeSessionId = it.id }
                explicitlyViewingArchivedSessionId = null
            }
            if (isSessionActivelyViewed(activeSessionId)) {
                markSessionReadInPlace(activeSessionId)
            }
            val activeSubParent = sessions.firstOrNull { it.id == activeSessionId }?.parentSessionId
            if (activeSubParent != null && isSessionActivelyViewed(activeSubParent)) {
                val pIdx = sessions.indexOfFirst { it.id == activeSubParent && it.hasUnreadCompletion }
                if (pIdx >= 0) {
                    sessions[pIdx] = sessions[pIdx].copy(hasUnreadCompletion = false)
                    sendSessionMarkReadRpcIfNeeded(activeSubParent)
                }
            }
        }
        if (snap.bots.isNotEmpty() || snap.rev > 0L) {
            bots.clear()
            bots.addAll(snap.bots)
        }
        if (snap.botConversations.isNotEmpty() || snap.rev > 0L) {
            val prevConvs = if (sameWorkspace) botConversations.associateBy { it.id } else emptyMap()
            botConversations.clear()
            snap.botConversations.forEach { wc ->
                botConversations.add(reconcileIncomingBotConversation(wc, prevConvs[wc.id], syncReadBackToRemote = true))
            }
        }
        pruneInvalidBotNavStack()
        scheduledTasks.clear()
        scheduledTasks.addAll(snap.scheduledTasks)

        snap.plugins?.let { list ->
            if (list.isNotEmpty()) {
                plugins.clear()
                plugins.addAll(list)
            }
        }
        if (snap.studioArtworks != null) {
            studioArtworks.clear()
            studioArtworks.addAll(snap.studioArtworks)
        } else if (!sameWorkspace) {
            studioArtworks.clear()
        }
        if (!sameWorkspace) {
            providerConfigs = snap.providerConfigs.toMap()
        } else if (snap.providerConfigs.isNotEmpty()) {
            providerConfigs = providerConfigs.toMutableMap().apply { putAll(snap.providerConfigs) }
        }
        if (snap.providerSubscriptions.isNotEmpty()) {
            providerSubscriptions.clear()
            providerSubscriptions.addAll(snap.providerSubscriptions)
        }
        snap.settings?.let { applyRemoteSettings(it) }
        if (snap.modelCatalog.isNotEmpty()) {
            applyLiveModelCatalog(snap.modelCatalog)
        }
        reconcileUnconfiguredDefaultAndBlankSessions()
        syncUntouchedBlankSessionsToDefaults(pushRpc = false)
        snap.quota?.let { quota = it }
        if (snap.connectedHosts.isNotEmpty()) {
            val activeSid = snap.serverId.trim().ifBlank { MiloRemoteClient.currentServerId.orEmpty() }
            val merged = mergeRemoteConnectedHostsWithSaved(snap.connectedHosts, activeSid)
            connectedDevices.clear()
            connectedDevices.addAll(merged)
        }
        val cacheSid = snap.serverId.trim().ifBlank { MiloRemoteClient.currentServerId.orEmpty() }
        if (cacheSid.isNotBlank()) {
            cacheCurrentHostWorkspace(cacheSid)
        }
        completeHostSwitchOnSnapshot(cacheSid.ifBlank { null })
        if (snap.settings != null &&
            snap.settings.defaultModelName.isNullOrBlank() &&
            snap.settings.defaultModelPermission == null &&
            (hasUserExplicitDefaultModel || hasUserExplicitDefaultPermission)
        ) {
            syncSettingsToDaemon()
        }
        syncBotBadge()
        flushPendingBotMarkReads()
        tryFulfillPendingNotificationTarget()
        notifyChanged()
    }

    private fun mergeRemoteConnectedHostsWithSaved(
        incomingHosts: List<ConnectedDevice>,
        activeSid: String,
    ): List<ConnectedDevice> {
        val merged = mutableListOf<ConnectedDevice>()
        val seenIds = linkedSetOf<String>()
        val savedHosts = MiloRemoteClient.getSavedPairedHosts()
        incomingHosts.forEach { host ->
            val isThisActive = host.isCurrent || (activeSid.isNotBlank() && host.id == activeSid)
            val canonicalId = if (isThisActive && activeSid.isNotBlank()) activeSid else host.id
            if (canonicalId !in seenIds) {
                val liveStatus = if (isThisActive && activeTransportLabel.isNotBlank() && host.statusLabel == "1ms") {
                    activeTransportLabel
                } else {
                    host.statusLabel
                }
                merged.add(host.copy(id = canonicalId, statusLabel = liveStatus, isCurrent = isThisActive))
                seenIds.add(canonicalId)
                seenIds.add(host.id)
                if (isThisActive && activeSid.isNotBlank()) {
                    seenIds.add(activeSid)
                    savedHosts.firstOrNull { it.serverId == activeSid || it.id == activeSid }?.let { rec ->
                        seenIds.add(rec.id)
                        val ep = rec.wsUrl.ifBlank { rec.tailscaleEndpoints.firstOrNull().orEmpty() }
                            .ifBlank { rec.endpoints.firstOrNull().orEmpty() }
                        if (ep.isNotBlank()) hostEndpoints[canonicalId] = ep
                    }
                }
            }
        }
        // Preserve all other paired computers saved on this phone so multi-host switching never loses them.
        savedHosts.forEach { rec ->
            val recKey = rec.serverId.ifBlank { rec.id }
            if (rec.id !in seenIds && recKey !in seenIds) {
                seenIds.add(rec.id)
                if (recKey.isNotBlank()) seenIds.add(recKey)
                val ep = rec.wsUrl.ifBlank { rec.tailscaleEndpoints.firstOrNull().orEmpty() }
                    .ifBlank { rec.endpoints.firstOrNull().orEmpty() }
                if (ep.isNotBlank()) hostEndpoints[recKey] = ep
                val isActiveSaved = activeSid.isNotBlank() && (recKey == activeSid || rec.id == activeSid)
                merged.add(
                    ConnectedDevice(
                        id = recKey,
                        name = rec.name,
                        platform = "",
                        statusLabel = if (isActiveSaved && activeTransportLabel.isNotBlank()) {
                            activeTransportLabel
                        } else {
                            standbyStatusLabelForHost(recKey)
                        },
                        isCurrent = isActiveSaved,
                        osKind = rec.osKind,
                    ),
                )
            }
        }
        return merged
    }

    private fun resolveBotTargetBucket(
        conv: BotConversation,
        topicId: String?,
        sideChatId: String?,
    ): MutableList<BotChatBubble> {
        if (!sideChatId.isNullOrBlank()) {
            conv.sideChats.firstOrNull { it.id == sideChatId }?.let { return it.messages }
        }
        if (!topicId.isNullOrBlank()) {
            conv.topics.firstOrNull { it.id == topicId }?.let { return it.messages }
        }
        return conv.messages
    }

    private fun resolveBotBubbleTarget(
        conv: BotConversation,
        topicId: String?,
        sideChatId: String?,
        bubbleId: String,
    ): Pair<MutableList<BotChatBubble>, Int>? {
        fun findIn(list: MutableList<BotChatBubble>): Int =
            if (list.lastOrNull()?.id == bubbleId) list.lastIndex else list.indexOfLast { it.id == bubbleId }

        if (!sideChatId.isNullOrBlank()) {
            conv.sideChats.firstOrNull { it.id == sideChatId }?.messages?.let { list ->
                val idx = findIn(list)
                if (idx >= 0) return list to idx
            }
        }
        if (!topicId.isNullOrBlank()) {
            conv.topics.firstOrNull { it.id == topicId }?.messages?.let { list ->
                val idx = findIn(list)
                if (idx >= 0) return list to idx
            }
        }
        findIn(conv.messages).takeIf { it >= 0 }?.let { return conv.messages to it }
        for (sc in conv.sideChats) {
            findIn(sc.messages).takeIf { it >= 0 }?.let { return sc.messages to it }
        }
        for (tp in conv.topics) {
            findIn(tp.messages).takeIf { it >= 0 }?.let { return tp.messages to it }
        }
        return null
    }

    internal fun applyRemoteDelta(delta: WireDeltaPayload) {
        if (delta.rev > 0L) {
            loadedWorkspaceRev = maxOf(loadedWorkspaceRev, delta.rev)
        }
        delta.hostEndpoints.forEach { (id, ep) -> hostEndpoints[id] = ep }

        if (delta.kind == "messageChunk" && delta.sessionId != null && delta.messageId != null && (delta.textReplace != null || !delta.textAppend.isNullOrEmpty())) {
            val si = sessions.indexOfFirst { it.id == delta.sessionId }
            if (si >= 0) {
                val msgs = sessions[si].messages
                val mi = if (msgs.lastOrNull()?.id == delta.messageId) msgs.lastIndex else msgs.indexOfLast { it.id == delta.messageId }
                if (mi >= 0) {
                    val m = msgs[mi]
                    val bufKey = "sm:${delta.sessionId}:${delta.messageId}"
                    val nextText = if (delta.textReplace != null) {
                        clearStreamingTextBuffer(bufKey)
                        delta.textReplace
                    } else {
                        appendStreamingText(bufKey, m.text, delta.textAppend.orEmpty())
                    }
                    msgs[mi] = m.copy(text = nextText)
                    val cur = sessions[si]
                    sessions[si] = cur.copy(
                        updatedAt = if (cur.isRunning) "进行中" else cur.updatedAt,
                        updatedAtMs = System.currentTimeMillis(),
                        renderRevision = cur.renderRevision + 1,
                    )
                    lastStreamingSessionId = delta.sessionId
                    lastStreamingMessageId = delta.messageId
                    notifyStreamingChanged(chatDirty = true, botDirty = false)
                }
            }
            return
        }

        if (delta.kind == "thinkingChunk" && delta.sessionId != null && delta.messageId != null && (delta.textReplace != null || !delta.textAppend.isNullOrEmpty())) {
            val si = sessions.indexOfFirst { it.id == delta.sessionId }
            if (si >= 0) {
                val msgs = sessions[si].messages
                val mi = if (msgs.lastOrNull()?.id == delta.messageId) msgs.lastIndex else msgs.indexOfLast { it.id == delta.messageId }
                if (mi >= 0) {
                    val m = msgs[mi]
                    val bufKey = "st:${delta.sessionId}:${delta.messageId}"
                    val nextThink = if (delta.textReplace != null) {
                        clearStreamingTextBuffer(bufKey)
                        delta.textReplace
                    } else {
                        appendStreamingText(bufKey, m.thinkingText.orEmpty(), delta.textAppend.orEmpty())
                    }
                    msgs[mi] = m.copy(thinkingText = nextThink)
                    val cur = sessions[si]
                    sessions[si] = cur.copy(
                        updatedAt = if (cur.isRunning) "进行中" else cur.updatedAt,
                        updatedAtMs = System.currentTimeMillis(),
                        renderRevision = cur.renderRevision + 1,
                    )
                    lastStreamingSessionId = delta.sessionId
                    lastStreamingMessageId = delta.messageId
                    notifyStreamingChanged(chatDirty = true, botDirty = false)
                }
            }
            return
        }

        if (delta.kind == "sessionProcessStep" && delta.sessionId != null && delta.messageId != null && delta.processStep != null) {
            val si = sessions.indexOfFirst { it.id == delta.sessionId }
            if (si >= 0) {
                val msgs = sessions[si].messages
                val mi = if (msgs.lastOrNull()?.id == delta.messageId) msgs.lastIndex else msgs.indexOfLast { it.id == delta.messageId }
                if (mi >= 0) {
                    val m = msgs[mi]
                    msgs[mi] = m.copy(processSteps = upsertProcessStep(m.processSteps, delta.processStep))
                    val cur = sessions[si]
                    sessions[si] = cur.copy(
                        updatedAt = if (cur.isRunning) "进行中" else cur.updatedAt,
                        updatedAtMs = System.currentTimeMillis(),
                        renderRevision = cur.renderRevision + 1,
                    )
                    if (cur.isRunning) {
                        lastStreamingSessionId = delta.sessionId
                        lastStreamingMessageId = delta.messageId
                        notifyStreamingChanged(chatDirty = true, botDirty = false)
                    } else {
                        notifyChanged(persistChat = true, persistBot = false)
                    }
                }
            }
            return
        }

        if (delta.kind == "sessionAttachment" && delta.sessionId != null && delta.messageId != null && delta.attachment != null) {
            val si = sessions.indexOfFirst { it.id == delta.sessionId }
            if (si >= 0) {
                val msgs = sessions[si].messages
                val mi = if (msgs.lastOrNull()?.id == delta.messageId) msgs.lastIndex else msgs.indexOfLast { it.id == delta.messageId }
                if (mi >= 0) {
                    val m = msgs[mi]
                    val incoming = delta.attachment
                    val exists = m.attachments.any {
                        it.id == incoming.id || (!incoming.remotePath.isNullOrBlank() && it.remotePath == incoming.remotePath)
                    }
                    if (!exists) {
                        msgs[mi] = m.copy(attachments = m.attachments + incoming)
                        val cur = sessions[si]
                        sessions[si] = cur.copy(
                            updatedAt = if (cur.isRunning) "进行中" else cur.updatedAt,
                            updatedAtMs = System.currentTimeMillis(),
                            renderRevision = cur.renderRevision + 1,
                        )
                        notifyChanged(persistChat = true, persistBot = false)
                    }
                }
            }
            return
        }

        if (delta.kind == "botThinkingChunk" && delta.botConvId != null && delta.bubbleId != null && (delta.textReplace != null || !delta.textAppend.isNullOrEmpty())) {
            val conv = botConversations.firstOrNull { it.id == delta.botConvId }
            if (conv != null) {
                val target = resolveBotBubbleTarget(conv, delta.topicId, delta.sideChatId, delta.bubbleId)
                if (target != null) {
                    val (bucket, bi) = target
                    val b = bucket[bi]
                    val bufKey = "bt:${delta.botConvId}:${delta.topicId.orEmpty()}:${delta.sideChatId.orEmpty()}:${delta.bubbleId}"
                    val nextThink = if (delta.textReplace != null) {
                        clearStreamingTextBuffer(bufKey)
                        delta.textReplace
                    } else {
                        appendStreamingText(bufKey, b.thinkingText.orEmpty(), delta.textAppend.orEmpty())
                    }
                    bucket[bi] = b.copy(thinkingText = nextThink)
                    lastStreamingBotConvId = delta.botConvId
                    lastStreamingBotBubbleId = delta.bubbleId
                    notifyStreamingChanged(chatDirty = false, botDirty = true)
                }
            }
            return
        }

        if (delta.kind == "botActivity" && delta.botConvId != null) {
            val conv = botConversations.firstOrNull { it.id == delta.botConvId }
            if (conv != null) {
                if (delta.liveStatusText != null) {
                    conv.liveStatusText = delta.liveStatusText.ifEmpty { null }
                }
                if (delta.liveEmoji != null) {
                    conv.liveEmoji = delta.liveEmoji.ifEmpty { null }
                }
                if (delta.liveAction != null) {
                    conv.liveAction = delta.liveAction.ifEmpty { null }
                }
                if (delta.liveEye != null) {
                    conv.liveEye = delta.liveEye.ifEmpty { null }
                }
                if (!delta.bubbleId.isNullOrEmpty()) {
                    val target = resolveBotBubbleTarget(conv, delta.topicId, delta.sideChatId, delta.bubbleId)
                    if (target != null) {
                        val (bucket, bi) = target
                        val b = bucket[bi]
                        bucket[bi] = b.copy(activityLabel = delta.activityLabel?.ifEmpty { null })
                    }
                    lastStreamingBotBubbleId = delta.bubbleId
                }
                lastStreamingBotConvId = delta.botConvId
                notifyStreamingChanged(chatDirty = false, botDirty = false)
            }
            return
        }

        if (delta.kind == "botBubbleChunk" && delta.botConvId != null && delta.bubbleId != null && (delta.textReplace != null || !delta.textAppend.isNullOrEmpty())) {
            val conv = botConversations.firstOrNull { it.id == delta.botConvId }
            if (conv != null) {
                val target = resolveBotBubbleTarget(conv, delta.topicId, delta.sideChatId, delta.bubbleId)
                if (target != null) {
                    val (bucket, bi) = target
                    val b = bucket[bi]
                    val bufKey = "bm:${delta.botConvId}:${delta.topicId.orEmpty()}:${delta.sideChatId.orEmpty()}:${delta.bubbleId}"
                    val nextText = if (delta.textReplace != null) {
                        clearStreamingTextBuffer(bufKey)
                        delta.textReplace
                    } else {
                        appendStreamingText(bufKey, b.text, delta.textAppend.orEmpty())
                    }
                    bucket[bi] = b.copy(
                        text = nextText,
                        activityLabel = null,
                    )
                    lastStreamingBotConvId = delta.botConvId
                    lastStreamingBotBubbleId = delta.bubbleId
                    notifyStreamingChanged(chatDirty = false, botDirty = true)
                }
            }
            return
        }

        if (delta.kind == "botProcessStep" && delta.botConvId != null && delta.bubbleId != null && delta.processStep != null) {
            val conv = botConversations.firstOrNull { it.id == delta.botConvId }
            if (conv != null) {
                val target = resolveBotBubbleTarget(conv, delta.topicId, delta.sideChatId, delta.bubbleId)
                if (target != null) {
                    val (bucket, bi) = target
                    val b = bucket[bi]
                    bucket[bi] = b.copy(processSteps = upsertProcessStep(b.processSteps, delta.processStep))
                    if (conv.runState == BotRunState.RUNNING) {
                        lastStreamingBotConvId = delta.botConvId
                        lastStreamingBotBubbleId = delta.bubbleId
                        notifyStreamingChanged(chatDirty = false, botDirty = true)
                    } else {
                        notifyChanged(persistChat = false, persistBot = true)
                    }
                }
            }
            return
        }

        if (delta.kind == "botBubbleAttachment" && delta.botConvId != null && delta.bubbleId != null && delta.attachment != null) {
            val conv = botConversations.firstOrNull { it.id == delta.botConvId }
            if (conv != null) {
                val target = resolveBotBubbleTarget(conv, delta.topicId, delta.sideChatId, delta.bubbleId)
                if (target != null) {
                    val (bucket, bi) = target
                    val b = bucket[bi]
                    val incoming = delta.attachment
                    val exists = b.attachments.any {
                        it.id == incoming.id || (!incoming.remotePath.isNullOrBlank() && it.remotePath == incoming.remotePath)
                    }
                    if (!exists) {
                        bucket[bi] = b.copy(attachments = b.attachments + incoming)
                        notifyChanged(persistChat = false, persistBot = true)
                    }
                }
            }
            return
        }

        delta.session?.let { s ->
            clearStreamingTextBuffer("sm:${s.id}:")
            clearStreamingTextBuffer("st:${s.id}:")
        }
        delta.botConv?.let { c ->
            clearStreamingTextBuffer("bm:${c.id}:")
            clearStreamingTextBuffer("bt:${c.id}:")
        }

        val deltaNowMs = System.currentTimeMillis()
        delta.session?.let { s ->
            val idx = sessions.indexOfFirst { it.id == s.id }
            val prev = if (idx >= 0) sessions[idx] else null
            val reconciled = reconcileIncomingSession(s, prev, deltaNowMs, syncReadBackToRemote = true)
            if (idx >= 0 && prev != null) {
                sessions[idx] = reconciled.copy(renderRevision = prev.renderRevision + 1)
            } else {
                sessions.add(0, reconciled)
            }
        }
        delta.sessions.forEach { s ->
            val idx = sessions.indexOfFirst { it.id == s.id }
            val prev = if (idx >= 0) sessions[idx] else null
            val reconciled = reconcileIncomingSession(s, prev, deltaNowMs, syncReadBackToRemote = true)
            if (idx >= 0 && prev != null) {
                sessions[idx] = reconciled.copy(renderRevision = prev.renderRevision + 1)
            } else {
                sessions.add(0, reconciled)
            }
        }
        if (delta.session != null || delta.sessions.isNotEmpty()) {
            reconcileExplicitlyViewingArchivedSession()
            if (!isActiveSessionValidInList()) {
                val activeParentId = sessions.firstOrNull { it.id == activeSessionId }?.parentSessionId
                val fallback = activeParentId?.let { pid -> sessions.firstOrNull { it.id == pid && !it.isArchived } }
                    ?: sessions.firstOrNull { !it.isArchived && it.parentSessionId == null }
                    ?: sessions.firstOrNull { !it.isArchived }
                    ?: sessions.firstOrNull()
                fallback?.let { activeSessionId = it.id }
                explicitlyViewingArchivedSessionId = null
            }
        }
        delta.deletedSessionId?.let { delId ->
            sessions.removeAll { it.id == delId || (it.parentSessionId == delId && !it.isLocked) }
            for (i in sessions.indices) {
                if (sessions[i].parentSessionId == delId) sessions[i] = sessions[i].copy(parentSessionId = null)
            }
            reconcileExplicitlyViewingArchivedSession()
            if (!isActiveSessionValidInList()) {
                val fallback = sessions.firstOrNull { !it.isArchived && it.parentSessionId == null } ?: sessions.firstOrNull()
                if (fallback != null) activeSessionId = fallback.id
                explicitlyViewingArchivedSessionId = null
            }
        }
        delta.project?.let { p ->
            val idx = projects.indexOfFirst { it.id == p.id }
            if (idx >= 0) projects[idx] = p else projects.add(0, p)
            syncProjectTileAndDock(p)
        }
        delta.deletedProjectId?.let { delId ->
            projects.removeAll { it.id == delId }
            projectOverviewDrafts.remove(delId)
            projectOverviewAttachments.remove(delId)
            pinnableTiles.removeAll { it.kind == PinnableKind.PROJECT && it.targetId == delId }
            dockItems.removeAll { it.kind == DockItemKind.PINNED_PROJECT && it.targetId == delId }
            if (activeDockId == "dock_$delId") activeDockId = CORE_CHAT_ID
            if (currentViewingProjectId == delId) {
                currentViewingProjectId = null
                if (chatSubPage == ChatSubPage.PROJECT_OVERVIEW) chatSubPage = ChatSubPage.CHAT
            }
            if (editingSettingsProjectId == delId) {
                editingSettingsProjectId = null
                if (chatSubPage == ChatSubPage.SETTINGS && settingsRoute == SettingsRoute.PROJECT_DETAIL) {
                    settingsRoute = SettingsRoute.PROJECT_MANAGEMENT
                }
            }
            for (si in sessions.indices) {
                if (sessions[si].projectId == delId) {
                    sessions[si] = sessions[si].copy(projectId = null, groupLabel = "今天")
                }
            }
        }
        delta.bot?.let { b ->
            val idx = bots.indexOfFirst { it.id == b.id }
            if (idx >= 0) bots[idx] = b else bots.add(0, b)
        }
        delta.deletedBotId?.let { delId ->
            bots.removeAll { it.id == delId }
            pruneInvalidBotNavStack()
        }
        delta.botConv?.let { bc ->
            val idx = botConversations.indexOfFirst { it.id == bc.id }
            val merged = reconcileIncomingBotConversation(
                incoming = bc,
                old = if (idx >= 0) botConversations[idx] else null,
                syncReadBackToRemote = true,
            )
            if (idx >= 0) botConversations[idx] = merged else botConversations.add(0, merged)
            syncBotBadge()
        }
        delta.deletedBotConvId?.let { delId ->
            botConversations.removeAll { it.id == delId }
            clearBotConvReadWatermark(delId)
            pruneInvalidBotNavStack()
            syncBotBadge()
        }
        delta.scheduledTask?.let { st ->
            val idx = scheduledTasks.indexOfFirst { it.id == st.id }
            if (idx >= 0) scheduledTasks[idx] = st else scheduledTasks.add(0, st)
        }
        delta.deletedTaskId?.let { delId ->
            scheduledTasks.removeAll { it.id == delId }
        }
        delta.plugins?.let { list ->
            if (list.isNotEmpty()) {
                plugins.clear()
                plugins.addAll(list)
            }
        }
        delta.studioArtworks?.let { list ->
            studioArtworks.clear()
            studioArtworks.addAll(list)
        } ?: run {
            delta.studioArtwork?.let { art ->
                studioArtworks.removeAll {
                    it.id == art.id ||
                        (art.downloadPath.isNotBlank() && it.downloadPath == art.downloadPath)
                }
                studioArtworks.add(0, art)
            }
            delta.deletedArtworkId?.let { delId ->
                studioArtworks.removeAll { it.id == delId }
            }
        }
        delta.providerConfigs?.let { map ->
            if (map.isNotEmpty()) {
                providerConfigs = providerConfigs.toMutableMap().apply { putAll(map) }
            }
        }
        delta.providerSubscriptions?.let { list ->
            providerSubscriptions.clear()
            providerSubscriptions.addAll(list)
        }
        delta.settings?.let { st ->
            applyRemoteSettings(st)
        }
        delta.modelCatalog?.let { mc ->
            if (mc.isNotEmpty()) {
                applyLiveModelCatalog(mc)
            }
        }
        reconcileUnconfiguredDefaultAndBlankSessions()
        if (delta.settings != null) {
            syncUntouchedBlankSessionsToDefaults(pushRpc = false)
        }
        delta.connectedHosts?.let { list ->
            if (list.isNotEmpty() || MiloRemoteClient.getSavedPairedHosts().isNotEmpty()) {
                val activeSid = loadedWorkspaceServerId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: MiloRemoteClient.currentServerId.orEmpty()
                val merged = mergeRemoteConnectedHostsWithSaved(list, activeSid)
                connectedDevices.clear()
                connectedDevices.addAll(merged)
            }
        }
        delta.quota?.let { quota = it }
        tryFulfillPendingNotificationTarget()
        notifyChanged()
    }
}
