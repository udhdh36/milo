package com.nexusai.app.ui.bot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.AttachmentMediaPreview
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.BotAvatarMood
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.setMiloLongClickListener
import com.nexusai.app.core.L
import com.nexusai.app.core.LiquidGlassFrameLayout
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloSwitchView
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.applyLiquidGlass
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotChatHistoryItem
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotProactiveMode
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotHistoryFilter
import com.nexusai.app.model.BotOverlayForm
import com.nexusai.app.model.BotReplyRhythm
import com.nexusai.app.model.BotRoleKind
import com.nexusai.app.model.BotSideChat
import com.nexusai.app.model.BotTimeFormat
import com.nexusai.app.model.GroupDiscussionMode
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.SessionModelConfig
import com.nexusai.app.model.proactiveEffectiveTodaySent
import com.nexusai.app.model.proactiveEstimatedGapLabel
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.chat.LeftEdgeShadowView
import com.nexusai.app.ui.chat.ModelSelectorSheet
import com.nexusai.app.ui.chat.TopFadeScrimView
import com.nexusai.app.ui.components.MonochromeDialog
import com.nexusai.app.ui.components.MiloToast

/**
 * Serene Quiet Luxury & WeChat-clean Contact Profile View:
 * - Clean identity header + SOUL.md mission definition at Position #1
 * - Streamlined 3-row grouped card: Model & Permission, Auto-Updating MEMORY.md, and Cron Schedule
 * - Progressive disclosure into focused 120Hz C++20 parallax sub-pages (all >= 13sp)
 */
class BotProfileView(
    context: Context,
    private val onBack: () -> Unit,
    private val onOpenConversation: (String) -> Unit,
    private val onOpenConversationAtMessage: (conversationId: String, bubbleId: String, topicId: String?) -> Unit = { convId, _, _ ->
        onOpenConversation(convId)
    },
) : FrameLayout(context) {

    private enum class ProfileSection(private val titleZh: String, private val titleEn: String) {
        OVERVIEW("联系人资料", "Contact Info"),
        SOUL("这个助手要帮你做什么？", "What should this Bot do?"),
        MODEL_CONFIG("模型与权限", "Model & Permissions"),
        MEMORIES("长期记忆", "Long-Term Memory"),
        SCHEDULE("主动消息", "Proactive Messages"),
        CHAT_HISTORY("聊天记录", "Chat History"),
        GROUP_MODE("讨论模式", "Discussion Mode");

        val title: String get() = L(titleZh, titleEn)
    }

    private fun localizeCronPreset(raw: String): String =
        formatCronLabelForDisplay(raw, MiloL10n.isEnglish)

    private var currentBotId: String = ""
    private var currentGroupConvId: String = ""
    private var currentFormMode: BotOverlayForm? = null
    private var lastFormDarkMode: Boolean? = null
    private var lastFormEnglish: Boolean? = null
    private var lastBoundDarkMode: Boolean? = null
    private var lastBoundEnglish: Boolean? = null

    // Create Bot form draft state
    private var createBotName: String = ""
    private var createBotSoul: String = ""
    private var createBotAvatarStyle: BotAvatarStyle = BotAvatarStyle.entries.first()
    private var createBotAvatarColor: Int = BotAvatarStyle.entries.first().defaultColor
    private var createBotRoleKind: BotRoleKind = BotRoleKind.SPECIALIST
    private var createBotProvider: String = "Claude"
    private var createBotModel: String = "Claude 4.6 Opus"
    private var createBotEffort: ReasoningEffort = ReasoningEffort.HIGH
    private var createBotPermission: ModelPermission = ModelPermission.APPROVAL
    private var createBotFastMode: Boolean = false
    private var createBotAutoMemory: Boolean = true
    private var createBotScheduleEnabled: Boolean = false
    private var createBotCronPreset: String = "每天 18:00 日终总结"

    // Create Group form draft state
    private var createGroupTitle: String = ""
    private var createGroupMemberQuery: String = ""
    private val createGroupSelectedIds = LinkedHashSet<String>()
    private var createGroupMode: GroupDiscussionMode = GroupDiscussionMode.PARALLEL

    private var topSafeInsetPx: Int = 0
    private var lastBottomInsetPx: Int = 0
    private var currentSection: ProfileSection = ProfileSection.OVERVIEW
    private var activeDetailSection: ProfileSection? = null
    private var sectionDepth: Float = 0f
    private var sectionLayersActive: Boolean = false
    private var isPredictiveBackActive: Boolean = false
    private var isEditingMemoryMd: Boolean = false
    private var editingMemoryDraft: String? = null
    private var editingSoulDraft: String? = null
    private var editingProactiveFocusDraft: String? = null
    private var isProactiveAdvancedExpanded: Boolean = false
    private var liveMemoryAutoSwitchSync: ((Boolean) -> Unit)? = null
    private var liveHistoryRefresh: (() -> Unit)? = null
    private var isSoulRevealed: Boolean = false
    private var animateSoulUnveilOnce: Boolean = false
    private var isMemoryRevealed: Boolean = false
    private var animateMemoryUnveilOnce: Boolean = false
    private var activeUnveilSpring: ChoreographerSpringAnimator? = null
    private var heroAvatarDrawable: BotAvatarDrawable? = null
    private var heroAnimRunning: Boolean = false
    private var heroAnimLastNanos: Long = 0L
    private var heroPokeClearRunnable: Runnable? = null
    private val heroAnimFrameCb = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!heroAnimRunning || !isAttachedToWindow || !isShown) {
                heroAnimRunning = false
                heroAnimLastNanos = 0L
                return
            }
            val dtSec = if (heroAnimLastNanos == 0L) {
                1f / 120f
            } else {
                ((frameTimeNanos - heroAnimLastNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.06f)
            }
            heroAnimLastNanos = frameTimeNanos
            val dr = heroAvatarDrawable
            if (dr == null || !dr.stepFrame(dtSec)) {
                heroAnimRunning = false
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun startHeroAvatarAnim() {
        if (heroAnimRunning || !isAttachedToWindow || !isShown || isReduceMotionEnabled(context)) return
        heroAnimRunning = true
        heroAnimLastNanos = 0L
        Choreographer.getInstance().postFrameCallback(heroAnimFrameCb)
    }

    private fun stopHeroAvatarAnim() {
        if (!heroAnimRunning) return
        heroAnimRunning = false
        heroAnimLastNanos = 0L
        Choreographer.getInstance().removeFrameCallback(heroAnimFrameCb)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE || !isShown) {
            stopHeroAvatarAnim()
        } else if (heroAvatarDrawable != null) {
            startHeroAvatarAnim()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE || !isShown) {
            stopHeroAvatarAnim()
        } else if (heroAvatarDrawable != null) {
            startHeroAvatarAnim()
        }
    }

    private var historyQuery: String = ""
    private var historyFilter: BotHistoryFilter = BotHistoryFilter.ALL
    private var historyTopicId: String? = null
    private var historyBotScopeKey: String? = null

    private data class BotHistoryScopeOption(
        val key: String,
        val label: String,
        val convId: String,
        val bucketId: String? = null,
        val onlyMainBucket: Boolean = false,
    )

    val isInSubSection: Boolean
        get() = currentSection != ProfileSection.OVERVIEW

    private val sectionSpring = ChoreographerSpringAnimator(
        stiffness = MiloMotion.SPRING_NAV_STIFFNESS,
        dampingRatio = MiloMotion.SPRING_NAV_DAMPING,
        onUpdate = { pos -> applySectionDepth((pos / MiloMotion.SPRING_NORM_SCALE).coerceIn(0f, 1f)) },
        onSettle = {
            releaseSectionLayers()
            applySectionSettled()
        },
    )

    private val topScrim = TopFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
    }

    private val overviewScroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        setPadding(dp(16f), dp(66f), dp(16f), dp(32f))
    }
    private val overviewCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    private val sectionDimScrim = View(context).apply {
        setBackgroundColor(0xFF000000.toInt())
        alpha = 0f
        visibility = View.GONE
        isClickable = false
        isFocusable = false
    }

    private val sectionEdgeShadow = LeftEdgeShadowView(context).apply {
        visibility = View.GONE
        isClickable = false
        isFocusable = false
    }

    private val detailScroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        setPadding(dp(16f), dp(66f), dp(16f), dp(32f))
    }
    private val detailCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    private val floatingTopBar = FrameLayout(context).apply {
        setPadding(dp(14f), dp(8f), dp(14f), dp(6f))
        clipChildren = false
        clipToPadding = false
    }
    private val backBtn = LiquidGlassFrameLayout(context)
    private val backIcon = ImageView(context)
    private val topTitleView = TextView(context).apply {
        text = ProfileSection.OVERVIEW.title
        textSize = 17f
        typeface = fontSemibold
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    init {
        isClickable = true
        isFocusable = true

        overviewScroll.addView(overviewCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        detailScroll.addView(detailCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        backBtn.addView(backIcon, LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
        backBtn.setOnClickListener {
            if (!popSubSectionIfNeeded()) {
                onBack()
            }
        }
        floatingTopBar.addView(backBtn, LayoutParams(dp(40f), dp(40f), Gravity.START or Gravity.CENTER_VERTICAL))
        floatingTopBar.addView(
            topTitleView,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(40f), Gravity.CENTER).apply {
                marginStart = dp(58f)
                marginEnd = dp(58f)
            },
        )

        addView(overviewScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(sectionDimScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(sectionEdgeShadow, LayoutParams(dp(16f), LayoutParams.MATCH_PARENT))
        addView(detailScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(topScrim, LayoutParams(LayoutParams.MATCH_PARENT, dp(128f), Gravity.TOP))
        addView(floatingTopBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            floatingTopBar.setPadding(dp(14f), topPx + dp(8f), dp(14f), dp(6f))
            topScrim.layoutParams = (topScrim.layoutParams as LayoutParams).apply {
                height = topPx + dp(124f)
            }
            applyScrollPaddings()
        }
    }

    fun updateBottomPadding(bottomPx: Int) {
        if (lastBottomInsetPx != bottomPx) {
            lastBottomInsetPx = bottomPx
            applyScrollPaddings()
        }
    }

    private fun applyScrollPaddings() {
        val topPad = topSafeInsetPx + dp(64f)
        val botPad = lastBottomInsetPx + dp(32f)
        overviewScroll.setPadding(dp(16f), topPad, dp(16f), botPad)
        detailScroll.setPadding(dp(16f), topPad, dp(16f), botPad)
    }

    private fun overviewHeaderTitle(): String = when (currentFormMode) {
        BotOverlayForm.CREATE_BOT -> L("创建助手", "New Bot")
        BotOverlayForm.CREATE_GROUP -> L("创建群聊", "New Group")
        null -> if (currentGroupConvId.isNotEmpty()) L("群聊资料", "Group Info") else ProfileSection.OVERVIEW.title
    }

    fun resetToOverview() {
        hideIme()
        isPredictiveBackActive = false
        isEditingMemoryMd = false
        editingMemoryDraft = null
        editingSoulDraft = null
        editingProactiveFocusDraft = null
        isProactiveAdvancedExpanded = false
        liveMemoryAutoSwitchSync = null
        liveHistoryRefresh = null
        isSoulRevealed = false
        animateSoulUnveilOnce = false
        isMemoryRevealed = false
        animateMemoryUnveilOnce = false
        activeUnveilSpring?.stop()
        activeUnveilSpring = null
        historyQuery = ""
        historyFilter = BotHistoryFilter.ALL
        historyTopicId = null
        historyBotScopeKey = null
        sectionSpring.stop()
        releaseSectionLayers()
        currentSection = ProfileSection.OVERVIEW
        activeDetailSection = null
        sectionDepth = 0f
        topTitleView.text = overviewHeaderTitle()
        overviewScroll.scrollTo(0, 0)
        detailScroll.scrollTo(0, 0)
        applySectionSettled()
    }

    fun popSubSectionIfNeeded(): Boolean {
        if (currentSection == ProfileSection.OVERVIEW) return false
        hideIme()
        isPredictiveBackActive = false
        isEditingMemoryMd = false
        editingMemoryDraft = null
        editingSoulDraft = null
        editingProactiveFocusDraft = null
        isProactiveAdvancedExpanded = false
        liveMemoryAutoSwitchSync = null
        liveHistoryRefresh = null
        isMemoryRevealed = false
        animateMemoryUnveilOnce = false
        activeUnveilSpring?.stop()
        activeUnveilSpring = null
        historyQuery = ""
        historyFilter = BotHistoryFilter.ALL
        historyTopicId = null
        historyBotScopeKey = null
        val currentDepth = sectionDepth.let { if (it > 0.02f) it else 1f }
        currentSection = ProfileSection.OVERVIEW
        topTitleView.text = overviewHeaderTitle()
        enableSectionLayers()
        sectionSpring.animateTo(currentDepth * 1000f, 0f)
        applySectionDepth(currentDepth)
        return true
    }

    fun onPredictiveBackStarted() {
        if (currentSection == ProfileSection.OVERVIEW) return
        hideIme()
        isPredictiveBackActive = true
        sectionSpring.stop()
        enableSectionLayers()
        applySectionDepth(1f)
    }

    fun onPredictiveBackProgressed(progress: Float) {
        if (!isPredictiveBackActive) return
        val targetDepth = (1f - progress * 0.88f).coerceIn(0.05f, 1f)
        applySectionDepth(targetDepth)
    }

    fun onPredictiveBackCancelled() {
        if (!isPredictiveBackActive) return
        isPredictiveBackActive = false
        enableSectionLayers()
        sectionSpring.animateTo(sectionDepth * 1000f, 1000f)
    }

    fun bind(botId: String) {
        val botChanged = currentBotId != botId || currentGroupConvId.isNotEmpty() || currentFormMode != null
        if (botChanged) {
            currentGroupConvId = ""
            currentFormMode = null
            lastFormDarkMode = null
            lastFormEnglish = null
            currentBotId = botId
            resetToOverview()
        }
        val prevOverviewY = if (botChanged) 0 else overviewScroll.scrollY
        val prevDetailY = if (botChanged) 0 else detailScroll.scrollY

        currentBotId = botId
        currentGroupConvId = ""
        currentFormMode = null
        val p = AppStore.palette
        val curEnglish = MiloL10n.isEnglish
        val themeChanged = lastBoundDarkMode != p.isDark || lastBoundEnglish != curEnglish
        lastBoundDarkMode = p.isDark
        lastBoundEnglish = curEnglish
        val bot = AppStore.botById(botId) ?: return

        setBackgroundColor(p.bgPrimary)
        overviewScroll.setBackgroundColor(p.bgPrimary)
        detailScroll.setBackgroundColor(p.bgPrimary)
        topScrim.baseColor = p.bgPrimary
        sectionEdgeShadow.isDark = p.isDark
        backBtn.applyLiquidGlass(p.isDark, dpF(20f), elevationDp = 6f)
        backIcon.setImageDrawable(AppIconDrawable(AppIcon.BACK, p.textPrimary, dpF(2.0f)))
        topTitleView.text = currentSection.title
        topTitleView.setTextColor(p.textPrimary)

        rebuildOverview(bot)
        if (!botChanged && prevOverviewY > 0) {
            overviewScroll.post { overviewScroll.scrollTo(0, prevOverviewY) }
        }

        val detailTarget = when {
            currentSection != ProfileSection.OVERVIEW -> currentSection
            activeDetailSection != null -> activeDetailSection
            else -> null
        }
        if (detailTarget != null) {
            val hasFocusedDetailInput = !botChanged && !themeChanged && detailCol.findFocus() is EditText
            when {
                hasFocusedDetailInput && detailTarget == ProfileSection.SOUL -> Unit
                hasFocusedDetailInput && detailTarget == ProfileSection.SCHEDULE -> Unit
                hasFocusedDetailInput && detailTarget == ProfileSection.MEMORIES && isEditingMemoryMd -> {
                    liveMemoryAutoSwitchSync?.invoke(bot.autoUpdateMemory)
                }
                hasFocusedDetailInput && detailTarget == ProfileSection.CHAT_HISTORY && liveHistoryRefresh != null -> {
                    liveHistoryRefresh?.invoke()
                }
                else -> {
                    rebuildDetail(bot, detailTarget)
                    if (!botChanged && prevDetailY > 0) {
                        detailScroll.post { detailScroll.scrollTo(0, prevDetailY) }
                    }
                }
            }
        }
    }

    fun bindGroup(conversationId: String) {
        val conv = AppStore.botConversations.firstOrNull { it.id == conversationId && it.kind == BotConvKind.GROUP } ?: return
        val groupChanged = currentGroupConvId != conversationId || currentBotId.isNotEmpty() || currentFormMode != null
        if (groupChanged) {
            currentBotId = ""
            currentFormMode = null
            lastFormDarkMode = null
            lastFormEnglish = null
            currentGroupConvId = conversationId
            resetToOverview()
        }
        val prevOverviewY = if (groupChanged) 0 else overviewScroll.scrollY
        val prevDetailY = if (groupChanged) 0 else detailScroll.scrollY

        currentGroupConvId = conversationId
        currentBotId = ""
        currentFormMode = null
        val p = AppStore.palette
        val curEnglish = MiloL10n.isEnglish
        val themeChanged = lastBoundDarkMode != p.isDark || lastBoundEnglish != curEnglish
        lastBoundDarkMode = p.isDark
        lastBoundEnglish = curEnglish
        setBackgroundColor(p.bgPrimary)
        overviewScroll.setBackgroundColor(p.bgPrimary)
        detailScroll.setBackgroundColor(p.bgPrimary)
        topScrim.baseColor = p.bgPrimary
        sectionEdgeShadow.isDark = p.isDark
        backBtn.applyLiquidGlass(p.isDark, dpF(20f), elevationDp = 6f)
        backIcon.setImageDrawable(AppIconDrawable(AppIcon.BACK, p.textPrimary, dpF(2.0f)))
        topTitleView.text = if (currentSection == ProfileSection.OVERVIEW) L("群聊资料", "Group Info") else currentSection.title
        topTitleView.setTextColor(p.textPrimary)

        rebuildGroupOverview(conv)
        if (!groupChanged && prevOverviewY > 0) {
            overviewScroll.post { overviewScroll.scrollTo(0, prevOverviewY) }
        }

        val detailTarget = when {
            currentSection == ProfileSection.GROUP_MODE || currentSection == ProfileSection.CHAT_HISTORY -> currentSection
            activeDetailSection == ProfileSection.GROUP_MODE || activeDetailSection == ProfileSection.CHAT_HISTORY -> activeDetailSection
            else -> null
        }
        if (detailTarget != null) {
            val hasFocusedHistoryInput = !groupChanged && !themeChanged &&
                detailTarget == ProfileSection.CHAT_HISTORY &&
                detailCol.findFocus() is EditText &&
                liveHistoryRefresh != null
            if (hasFocusedHistoryInput) {
                liveHistoryRefresh?.invoke()
            } else {
                when (detailTarget) {
                    ProfileSection.GROUP_MODE -> rebuildGroupModeDetail(conv)
                    ProfileSection.CHAT_HISTORY -> rebuildChatHistoryDetail(bot = null, groupConv = conv)
                    else -> Unit
                }
                if (!groupChanged && prevDetailY > 0) {
                    detailScroll.post { detailScroll.scrollTo(0, prevDetailY) }
                }
            }
        }
    }

    fun bindCreateBot() {
        val p = AppStore.palette
        val curEnglish = MiloL10n.isEnglish
        val formChanged = currentFormMode != BotOverlayForm.CREATE_BOT || currentBotId.isNotEmpty() || currentGroupConvId.isNotEmpty()
        val themeChanged = lastFormDarkMode != p.isDark || lastFormEnglish != curEnglish
        if (formChanged) {
            currentBotId = ""
            currentGroupConvId = ""
            currentFormMode = BotOverlayForm.CREATE_BOT
            createBotName = ""
            createBotSoul = ""
            val defaultStyle = BotAvatarStyle.entries[AppStore.bots.size % BotAvatarStyle.entries.size]
            createBotAvatarStyle = defaultStyle
            createBotAvatarColor = defaultStyle.defaultColor
            createBotRoleKind = BotRoleKind.SPECIALIST
            val defCfg = AppStore.currentSessionModelConfig()
            createBotProvider = defCfg.providerName
            createBotModel = defCfg.modelName
            createBotEffort = defCfg.reasoningEffort
            createBotPermission = ModelPermission.APPROVAL
            createBotFastMode = defCfg.fastMode
            createBotAutoMemory = true
            createBotScheduleEnabled = false
            createBotCronPreset = "每天 18:00 日终总结"
            resetToOverview()
        }

        setBackgroundColor(p.bgPrimary)
        overviewScroll.setBackgroundColor(p.bgPrimary)
        detailScroll.setBackgroundColor(p.bgPrimary)
        topScrim.baseColor = p.bgPrimary
        sectionEdgeShadow.isDark = p.isDark
        backBtn.applyLiquidGlass(p.isDark, dpF(20f), elevationDp = 6f)
        backIcon.setImageDrawable(AppIconDrawable(AppIcon.BACK, p.textPrimary, dpF(2.0f)))
        topTitleView.text = L("创建助手", "New Bot")
        topTitleView.setTextColor(p.textPrimary)

        if (formChanged || themeChanged) {
            lastFormDarkMode = p.isDark
            lastFormEnglish = curEnglish
            rebuildCreateBotForm()
        }
    }

    fun bindCreateGroup() {
        val p = AppStore.palette
        val curEnglish = MiloL10n.isEnglish
        val formChanged = currentFormMode != BotOverlayForm.CREATE_GROUP || currentBotId.isNotEmpty() || currentGroupConvId.isNotEmpty()
        val themeChanged = lastFormDarkMode != p.isDark || lastFormEnglish != curEnglish
        if (formChanged) {
            currentBotId = ""
            currentGroupConvId = ""
            currentFormMode = BotOverlayForm.CREATE_GROUP
            createGroupTitle = ""
            createGroupMemberQuery = ""
            createGroupSelectedIds.clear()
            AppStore.bots.take(3).forEach { createGroupSelectedIds.add(it.id) }
            createGroupMode = GroupDiscussionMode.PARALLEL
            resetToOverview()
        }

        setBackgroundColor(p.bgPrimary)
        overviewScroll.setBackgroundColor(p.bgPrimary)
        detailScroll.setBackgroundColor(p.bgPrimary)
        topScrim.baseColor = p.bgPrimary
        sectionEdgeShadow.isDark = p.isDark
        backBtn.applyLiquidGlass(p.isDark, dpF(20f), elevationDp = 6f)
        backIcon.setImageDrawable(AppIconDrawable(AppIcon.BACK, p.textPrimary, dpF(2.0f)))
        topTitleView.text = L("创建群聊", "New Group")
        topTitleView.setTextColor(p.textPrimary)

        if (formChanged || themeChanged) {
            lastFormDarkMode = p.isDark
            lastFormEnglish = curEnglish
            rebuildCreateGroupForm()
        }
    }

    private fun openSubSection(section: ProfileSection) {
        val inGroup = currentGroupConvId.isNotEmpty()
        val conv = if (inGroup) {
            AppStore.botConversations.firstOrNull { it.id == currentGroupConvId && it.kind == BotConvKind.GROUP } ?: return
        } else {
            null
        }
        val bot = if (!inGroup) AppStore.botById(currentBotId) ?: return else null
        hideIme()
        if (section == ProfileSection.CHAT_HISTORY) {
            historyQuery = ""
            historyFilter = BotHistoryFilter.ALL
            historyTopicId = null
            historyBotScopeKey = null
        } else {
            liveHistoryRefresh = null
        }
        if (section == ProfileSection.SOUL && bot != null) {
            editingSoulDraft = bot.soulPrompt
        }
        if (section == ProfileSection.SCHEDULE && bot != null) {
            editingProactiveFocusDraft = bot.proactiveFocus
            isProactiveAdvancedExpanded = false
        }
        isPredictiveBackActive = false
        currentSection = section
        activeDetailSection = section
        topTitleView.text = section.title
        detailScroll.setBackgroundColor(AppStore.palette.bgPrimary)
        if (inGroup && conv != null) {
            when (section) {
                ProfileSection.GROUP_MODE -> rebuildGroupModeDetail(conv)
                ProfileSection.CHAT_HISTORY -> rebuildChatHistoryDetail(bot = null, groupConv = conv)
                else -> Unit
            }
        } else if (bot != null) {
            rebuildDetail(bot, section)
        }
        detailScroll.scrollTo(0, 0)

        overviewScroll.bringToFront()
        sectionDimScrim.bringToFront()
        sectionEdgeShadow.bringToFront()
        detailScroll.bringToFront()
        topScrim.bringToFront()
        floatingTopBar.bringToFront()

        val startD = if (sectionSpring.isRunning) sectionDepth else 0f
        enableSectionLayers()
        sectionSpring.animateTo(startD * 1000f, 1000f)
        applySectionDepth(startD)
    }

    private fun enableSectionLayers() {
        if (!sectionLayersActive) {
            sectionLayersActive = true
            overviewScroll.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            detailScroll.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun releaseSectionLayers() {
        if (sectionLayersActive) {
            sectionLayersActive = false
            overviewScroll.setLayerType(View.LAYER_TYPE_NONE, null)
            detailScroll.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun applySectionDepth(depth: Float) {
        val d = depth.coerceIn(0f, 1f)
        sectionDepth = d
        val w = width.toFloat().let { if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat() }
        val packed = NativePhysicsEngine.computeParallaxStackPacked(d, w, AppStore.palette.isDark)
        val overTx = NativePhysicsEngine.unpackParallaxOverTx(packed)
        val underTx = NativePhysicsEngine.unpackParallaxUnderTx(packed, w)
        val scrimAlpha = NativePhysicsEngine.unpackParallaxScrimAlpha(packed)
        val shadowAlpha = NativePhysicsEngine.unpackParallaxShadowAlpha(packed)

        overviewScroll.translationX = underTx
        overviewScroll.alpha = 1f - 0.14f * d
        sectionDimScrim.visibility = View.VISIBLE
        sectionDimScrim.alpha = scrimAlpha
        detailScroll.visibility = View.VISIBLE
        detailScroll.translationX = overTx
        sectionEdgeShadow.visibility = View.VISIBLE
        sectionEdgeShadow.translationX = overTx - dpF(16f)
        sectionEdgeShadow.alpha = shadowAlpha
        topScrim.invalidate()
    }

    private fun applySectionSettled() {
        val w = width.toFloat().let { if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat() }
        sectionDimScrim.visibility = View.GONE
        sectionDimScrim.alpha = 0f
        sectionEdgeShadow.visibility = View.GONE
        if (currentSection == ProfileSection.OVERVIEW) {
            sectionDepth = 0f
            activeDetailSection = null
            overviewScroll.translationX = 0f
            overviewScroll.alpha = 1f
            detailScroll.visibility = View.GONE
            detailScroll.translationX = w
        } else {
            sectionDepth = 1f
            overviewScroll.translationX = -w * 0.28f
            overviewScroll.alpha = 0.86f
            detailScroll.visibility = View.VISIBLE
            detailScroll.translationX = 0f
        }
    }

    private fun rebuildOverview(bot: BotContact) {
        val p = AppStore.palette
        overviewCol.removeAllViews()

        // 1. Clean Hero Identity Card
        stopHeroAvatarAnim()
        heroPokeClearRunnable?.let { removeCallbacks(it) }
        heroPokeClearRunnable = null
        val heroCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(20f), dp(20f), dp(20f), dp(20f))
            background = roundedBg(p.bgSurface, dpF(MiloRadius.LG), dp(0.5f).coerceAtLeast(1), p.borderStrong)
            applySoftShadow(this, 2f, p.isDark)
        }
        val idRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val heroDr = BotAvatarDrawable(bot.avatarStyle, bot.avatarColor, dpF(18f)).apply {
            mood = BotAvatarMood.ALIVE_IDLE
        }
        heroAvatarDrawable = heroDr
        val pokeActionHint = TextView(context).apply {
            textSize = 11.5f
            typeface = fontRegular
            setTextColor(p.accent)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        idRow.addView(
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                setImageDrawable(heroDr)
                contentDescription = L(
                    "点按戳一戳 ${bot.name} 表演动作，长按更换形象",
                    "Tap to poke ${bot.name}, long press to change avatar",
                )
                setOnClickListener {
                    val act = heroDr.playRandomFunAction()
                    startHeroAvatarAnim()
                    pokeActionHint.text = "「${act.label}」"
                    pokeActionHint.setTextColor(p.accent)
                    pokeActionHint.visibility = View.VISIBLE
                    heroPokeClearRunnable?.let { removeCallbacks(it) }
                    val clearTask = Runnable {
                        pokeActionHint.visibility = View.GONE
                    }
                    heroPokeClearRunnable = clearTask
                    postDelayed(clearTask, 2200L)
                }
                setMiloLongClickListener { v ->
                    HapticsEngine.longPressActivate(v)
                    BotSheets.showAvatarPickerSheet(context, bot.avatarStyle, bot.avatarColor) { style, color ->
                        AppStore.updateBotAvatar(bot.id, style, color)
                    }
                    true
                }
            },
            LinearLayout.LayoutParams(dp(64f), dp(64f)).apply { marginEnd = dp(16f) },
        )
        post { startHeroAvatarAnim() }
        val metaCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val nameLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                MonochromeDialog.showTextInput(
                    context = context,
                    title = L("修改助手名称", "Rename Assistant"),
                    fieldLabel = L("助手名称", "Assistant Name"),
                    initialText = bot.name,
                    hintText = L("输入助手名称", "Enter assistant name"),
                ) { nextName ->
                    AppStore.renameBot(bot.id, nextName)
                }
            }
        }
        val nameMaxW = (
            resources.displayMetrics.widthPixels -
                dp(if (bot.roleKind == BotRoleKind.DISPATCHER) 216f else 172f)
            ).coerceAtLeast(dp(96f))
        nameLine.addView(
            TextView(context).apply {
                text = bot.name
                textSize = 20f
                typeface = fontSemibold
                setTextColor(p.textPrimary)
                maxLines = 1
                maxWidth = nameMaxW
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        nameLine.addView(
            ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).apply { marginStart = dp(6f) }
                setImageDrawable(AppIconDrawable(AppIcon.EDIT, p.textMuted, dpF(1.8f)))
            },
        )
        if (bot.roleKind == BotRoleKind.DISPATCHER) {
            nameLine.addView(
                TextView(context).apply {
                    text = L("总控", "Hub")
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.accent)
                    setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
                    background = roundedBg(p.accentSoft, dpF(8f))
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8f)
                },
            )
        }
        metaCol.addView(nameLine)
        val avatarSubRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        avatarSubRow.addView(
            TextView(context).apply {
                text = L("换形象", "Avatar")
                textSize = 11.5f
                typeface = fontMedium
                setTextColor(p.textSecondary)
                setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
                background = roundedBg(p.bgElevated, dpF(10f), dp(0.5f).coerceAtLeast(1), p.border)
                applyPressFeedback(p, cornerRadiusDp = 10f)
                contentDescription = L("更换助手头像与颜色", "Change assistant avatar and color")
                setOnClickListener {
                    BotSheets.showAvatarPickerSheet(context, bot.avatarStyle, bot.avatarColor) { style, color ->
                        AppStore.updateBotAvatar(bot.id, style, color)
                    }
                }
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        avatarSubRow.addView(
            pokeActionHint,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10f)
            },
        )
        metaCol.addView(
            avatarSubRow,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5f)
            },
        )
        idRow.addView(metaCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        heroCard.addView(idRow)

        val ctaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(18f), 0, 0)
        }
        ctaRow.addView(
            TextView(context).apply {
                text = L("发消息", "Message")
                textSize = 15f
                typeface = fontMedium
                gravity = Gravity.CENTER
                minimumHeight = dp(44f)
                setTextColor(p.bgSurface)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.textPrimary, dpF(13f))
                applyPressFeedback(p, cornerRadiusDp = 13f, onDarkSurface = !p.isDark)
                setOnClickListener {
                    AppStore.openBotMainOrSideChat(bot.id, sideChatId = null, fromProfile = true)
                }
            },
            LinearLayout.LayoutParams(0, dp(44f), 1f).apply { marginEnd = dp(8f) },
        )
        ctaRow.addView(
            TextView(context).apply {
                text = L("新建旁聊", "New Side Chat")
                textSize = 15f
                typeface = fontMedium
                gravity = Gravity.CENTER
                minimumHeight = dp(44f)
                setTextColor(p.textPrimary)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.bgElevated, dpF(13f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applyPressFeedback(p, cornerRadiusDp = 13f)
                setOnClickListener {
                    val existingSideCount = AppStore.botConversations
                        .firstOrNull { c -> c.kind != BotConvKind.GROUP && c.botId == bot.id }
                        ?.sideChats
                        ?.size ?: 0
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = L("新建旁聊", "New Side Chat"),
                        fieldLabel = L("旁聊名称", "Side Chat Name"),
                        initialText = L("旁聊 #${existingSideCount + 1}", "Side Chat #${existingSideCount + 1}"),
                        hintText = L("输入旁聊名称（不计入主聊记忆）", "Enter side chat name (excluded from main memory)"),
                        confirmLabel = L("创建", "Create"),
                    ) { title ->
                        AppStore.createBotSideChatForBot(bot.id, title, fromProfile = true)
                    }
                }
            },
            LinearLayout.LayoutParams(0, dp(44f), 1f),
        )
        heroCard.addView(ctaRow)
        overviewCol.addView(heroCard)

        // 2. First Section: SOUL.md Mission Definition (frosted-glass tap-to-reveal)
        addSectionLabel(overviewCol, L("这个助手要帮你做什么？", "What should this assistant do for you?"))
        val hasSoul = bot.soulPrompt.isNotBlank()
        if (!hasSoul) {
            val soulCard = makeGroupedCard()
            val soulRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(15f), dp(14f), dp(15f))
                applyPressFeedback(p)
                setOnClickListener {
                    openSubSection(ProfileSection.SOUL)
                }
            }
            soulRow.addView(
                TextView(context).apply {
                    text = L(
                        "点击定义这个助手的角色、职责与做事原则…",
                        "Tap to define this assistant's role, responsibilities & rules…",
                    )
                    textSize = 15f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    setLineSpacing(dpF(4f), 1f)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(10f)
                },
            )
            soulRow.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f))
                    setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.9f)))
                },
            )
            soulCard.addView(soulRow)
            overviewCol.addView(soulCard)
        } else {
            val soulBodyCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(15f), dp(16f), dp(14f))
            }
            soulBodyCol.addView(
                TextView(context).apply {
                    text = bot.soulPrompt
                    textSize = 15f
                    typeface = fontRegular
                    setTextColor(p.textPrimary)
                    setLineSpacing(dpF(4.5f), 1f)
                },
            )
            if (isSoulRevealed) {
                soulBodyCol.addView(
                    makeDivider(context, p.border),
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)).apply {
                        topMargin = dp(12f)
                        bottomMargin = dp(10f)
                    },
                )
                val actionsRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL or Gravity.END
                }
                actionsRow.addView(
                    TextView(context).apply {
                        text = L("收起", "Collapse")
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(p.textSecondary)
                        setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
                        background = roundedBg(p.bgElevated, dpF(9f))
                        applyPressFeedback(p, cornerRadiusDp = 9f)
                        setOnClickListener {
                            isSoulRevealed = false
                            animateSoulUnveilOnce = false
                            rebuildOverview(bot)
                        }
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8f)
                    },
                )
                actionsRow.addView(
                    TextView(context).apply {
                        text = L("编辑职责", "Edit Role")
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                        setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
                        background = roundedBg(p.accentSoft, dpF(9f))
                        applyPressFeedback(p, cornerRadiusDp = 9f)
                        setOnClickListener {
                            openSubSection(ProfileSection.SOUL)
                        }
                    },
                )
                soulBodyCol.addView(actionsRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            val shouldAnimate = animateSoulUnveilOnce
            animateSoulUnveilOnce = false
            overviewCol.addView(
                wrapWithFrostedVeil(
                    contentView = soulBodyCol,
                    revealed = isSoulRevealed,
                    animateUnveil = shouldAnimate,
                    collapsedHeightDp = 104f,
                    pillIcon = AppIcon.SPARKLE,
                    pillText = L("轻触显示职责内容", "Tap to reveal role"),
                    onReveal = {
                        isSoulRevealed = true
                        animateSoulUnveilOnce = true
                        rebuildOverview(bot)
                    },
                ),
            )
        }

        // 3. Streamlined Assistant Settings Card (Model & Permission, Reply Rhythm, Memory, Schedule)
        addSectionLabel(overviewCol, L("助手配置", "Assistant Settings"))
        val configCard = makeGroupedCard()
        addNavRow(
            card = configCard,
            icon = AppIcon.SPARKLE,
            title = L("模型与权限", "Model & Permissions"),
        ) {
            openSubSection(ProfileSection.MODEL_CONFIG)
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.CHAT,
            title = L("回复节奏", "Reply Rhythm"),
            valueLabel = bot.replyRhythm.label,
            valueSizeSp = 13.5f,
        ) {
            val next = if (bot.replyRhythm == BotReplyRhythm.EFFICIENT) {
                BotReplyRhythm.NATURAL
            } else {
                BotReplyRhythm.EFFICIENT
            }
            if (AppStore.setBotReplyRhythm(bot.id, next)) {
                MiloToast.show(
                    context,
                    L(
                        "已切换为「${next.label}」· ${next.hint.take(18)}…",
                        "Switched to \"${next.label}\" · ${next.hint.take(28)}…",
                    ),
                )
            }
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.FILE,
            title = L("长期记忆", "Long-term Memory"),
        ) {
            openSubSection(ProfileSection.MEMORIES)
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        val proactiveSummary = when {
            bot.proactiveMode != BotProactiveMode.OFF ->
                L("每天 ${bot.proactiveDailyLimit} 次", "${bot.proactiveDailyLimit}/day")
            !bot.cronLabel.isNullOrBlank() -> localizeCronPreset(bot.cronLabel)
            else -> L("未开启", "Off")
        }
        addNavRow(
            card = configCard,
            icon = AppIcon.SPARKLE,
            title = L("主动消息", "Proactive Messages"),
            valueLabel = proactiveSummary,
            valueSizeSp = 13.5f,
        ) {
            openSubSection(ProfileSection.SCHEDULE)
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.FOLDER,
            title = L("工作区目录", "Workspace Directory"),
            valueLabel = bot.workspacePath,
            valueSizeSp = 13.5f,
        ) {
            BotSheets.showWorkspacePickerSheet(context, bot)
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addSwitchRow(
            card = configCard,
            title = L("星标助手", "Star Assistant"),
            checked = bot.isStarred,
            leadingView = FrameLayout(context).apply {
                background = roundedBg(p.bgElevated, dpF(8.5f), dp(0.5f).coerceAtLeast(1), p.border)
                addView(
                    ImageView(context).apply {
                        layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(AppIcon.PIN, p.textPrimary, dpF(1.8f)))
                    },
                )
            },
            leadingSizeDp = 30f,
            leadingMarginEndDp = 10f,
            minHeightDp = 52f,
        ) {
            val nextStar = AppStore.toggleBotStarred(bot.id)
            MiloToast.show(context, if (nextStar) L("已设为星标助手", "Starred assistant") else L("已取消星标", "Removed star"))
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.SEARCH,
            title = L("查看聊天记录", "View Chat History"),
        ) {
            openSubSection(ProfileSection.CHAT_HISTORY)
        }
        overviewCol.addView(configCard)

        // 4. Inline Session List Card (Main Chat + Side Chats, matching Group Topics layout)
        val allBotConvs = AppStore.conversationsForBot(bot.id)
        val directConvs = allBotConvs.filter { it.kind != BotConvKind.GROUP }
        val groupConvs = allBotConvs.filter { it.kind == BotConvKind.GROUP }
        val primaryConv = directConvs.firstOrNull()
        val extraDirectConvs = directConvs.drop(1)
        val primarySideChats = primaryConv?.sideChats.orEmpty()
        val sessionCount = 1 + primarySideChats.size + extraDirectConvs.sumOf { 1 + it.sideChats.size }

        val sessionHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(20f), dp(4f), dp(8f))
        }
        sessionHeaderRow.addView(
            TextView(context).apply {
                text = L("会话列表 ($sessionCount)", "Sessions ($sessionCount)")
                textSize = 13f
                typeface = fontSemibold
                setTextColor(p.textMuted)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        sessionHeaderRow.addView(
            TextView(context).apply {
                text = L("+ 新建旁聊", "+ New Side Chat")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.accent)
                setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                background = roundedBg(p.accentSoft, dpF(8f))
                setOnClickListener {
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = L("新建旁聊", "New Side Chat"),
                        fieldLabel = L("旁聊名称", "Side Chat Name"),
                        initialText = L("旁聊 #${primarySideChats.size + 1}", "Side Chat #${primarySideChats.size + 1}"),
                        hintText = L("输入旁聊名称（不计入主聊记忆）", "Enter side chat name (excluded from main memory)"),
                        confirmLabel = L("创建", "Create"),
                    ) { title ->
                        AppStore.createBotSideChatInProfile(bot.id, title)
                    }
                }
            },
        )
        overviewCol.addView(
            sessionHeaderRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )

        val sessionsCard = makeGroupedCard()
        val isMainCurrent = primaryConv == null || primaryConv.activeSideChatId == null
        addInlineSessionRow(
            card = sessionsCard,
            title = L("# 主聊", "# Main Chat"),
            isCurrent = isMainCurrent,
            badgeText = L("长期记忆", "Memory"),
            onTap = {
                AppStore.openBotMainOrSideChat(bot.id, sideChatId = null, fromProfile = true)
            },
        )
        if (primaryConv != null) {
            primarySideChats.forEach { side ->
                sessionsCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                addSideChatSessionRow(
                    card = sessionsCard,
                    conv = primaryConv,
                    side = side,
                    title = "# ${side.title}",
                    isCurrent = primaryConv.activeSideChatId == side.id,
                    onTap = {
                        AppStore.openBotMainOrSideChat(bot.id, sideChatId = side.id, fromProfile = true)
                    },
                )
            }
        }
        extraDirectConvs.forEach { extraConv ->
            val convLabel = AppStore.conversationDisplayName(extraConv)
            sessionsCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
            addInlineSessionRow(
                card = sessionsCard,
                title = L("# $convLabel · 主聊", "# $convLabel · Main"),
                isCurrent = extraConv.activeSideChatId == null,
                badgeText = AppStore.displayBotConversationLastTime(extraConv),
                onTap = {
                    AppStore.selectBotSideChat(extraConv.id, null)
                    onOpenConversation(extraConv.id)
                },
            )
            extraConv.sideChats.forEach { side ->
                sessionsCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                addSideChatSessionRow(
                    card = sessionsCard,
                    conv = extraConv,
                    side = side,
                    title = "# $convLabel · ${side.title}",
                    isCurrent = extraConv.activeSideChatId == side.id,
                    onTap = {
                        AppStore.selectBotSideChat(extraConv.id, side.id)
                        onOpenConversation(extraConv.id)
                    },
                )
            }
        }
        overviewCol.addView(sessionsCard)

        if (groupConvs.isNotEmpty()) {
            addSectionLabel(overviewCol, L("参与群聊 (${groupConvs.size})", "Groups (${groupConvs.size})"))
            val groupsCard = makeGroupedCard()
            groupConvs.forEachIndexed { idx, grp ->
                if (idx > 0) {
                    groupsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
                }
                addNavRow(
                    card = groupsCard,
                    icon = AppIcon.USERS,
                    title = AppStore.conversationDisplayName(grp),
                    valueLabel = if (grp.topics.isNotEmpty()) L("${grp.topics.size} 个话题", "${grp.topics.size} topics") else AppStore.displayBotConversationLastTime(grp),
                    valueSizeSp = 13.5f,
                ) {
                    onOpenConversation(grp.id)
                }
            }
            overviewCol.addView(groupsCard)
        }

        val actionsCard = makeGroupedCard()
        val canDelete = AppStore.canDeleteBot(bot.id)
        actionsCard.addView(
            TextView(context).apply {
                text = L("清空聊天记录", "Clear Chat History")
                textSize = 15.5f
                typeface = fontMedium
                gravity = Gravity.CENTER
                minimumHeight = dp(52f)
                setTextColor(if (canDelete) p.textPrimary else p.danger)
                setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
                applyPressFeedback(p)
                setOnClickListener {
                    HapticsEngine.destructiveWarning(it)
                    MonochromeDialog.showConfirmDestructive(
                        context = context,
                        title = L("清空聊天记录", "Clear Chat History"),
                        message = L(
                            "确定清空与「${bot.name}」的全部聊天记录吗？长期记忆将完整保留。",
                            "Clear all chat history with \"${bot.name}\"? Long-term memory will be kept.",
                        ),
                        confirmLabel = L("清空", "Clear"),
                    ) {
                        AppStore.clearBotChatHistory(bot.id)
                        MiloToast.show(context, L("已清空聊天记录（长期记忆已保留）", "Chat history cleared (memory kept)"))
                    }
                }
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        if (canDelete) {
            actionsCard.addView(makeDivider(context, p.border))
            actionsCard.addView(
                TextView(context).apply {
                    text = L("删除助手", "Delete Assistant")
                    textSize = 15.5f
                    typeface = fontMedium
                    gravity = Gravity.CENTER
                    minimumHeight = dp(52f)
                    setTextColor(p.danger)
                    setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
                    applyPressFeedback(p)
                    setOnClickListener {
                        HapticsEngine.destructiveWarning(it)
                        MonochromeDialog.showConfirmDestructive(
                            context = context,
                            title = L("删除助手", "Delete Assistant"),
                            message = L(
                                "确定删除「${bot.name}」及其单聊对话吗？群聊中的该成员也会被移除。",
                                "Delete \"${bot.name}\" and its direct chat? It will also be removed from groups.",
                            ),
                            confirmLabel = L("删除", "Delete"),
                        ) {
                            AppStore.deleteBot(bot.id)
                        }
                    }
                },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        }
        overviewCol.addView(
            actionsCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(18f)
            },
        )
    }

    private fun rebuildGroupOverview(conv: BotConversation) {
        val p = AppStore.palette
        overviewCol.removeAllViews()

        // 1. Group Members Grid Card
        val members = conv.memberBotIds.mapNotNull { AppStore.botById(it) }
        addSectionLabel(overviewCol, L("群成员 (${members.size})", "Members (${members.size})"), topDp = 6f)
        val membersCard = makeGroupedCard().apply {
            setPadding(dp(12f), dp(14f), dp(12f), dp(10f))
        }
        val memberGrid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        data class MemberTile(val bot: BotContact?)
        val gridItems = members.map { MemberTile(it) } + MemberTile(null)
        gridItems.chunked(4).forEach { rowItems ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
            }
            for (i in 0 until 4) {
                val cell = rowItems.getOrNull(i)
                if (cell == null) {
                    row.addView(View(context), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                } else {
                    val col = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(dp(4f), dp(4f), dp(4f), dp(8f))
                    }
                    if (cell.bot != null) {
                        val b = cell.bot
                        col.addView(
                            ImageView(context).apply {
                                scaleType = ImageView.ScaleType.FIT_XY
                                setImageDrawable(BotAvatarDrawable(b.avatarStyle, b.avatarColor, dpF(12f)))
                            },
                            LinearLayout.LayoutParams(dp(48f), dp(48f)),
                        )
                        col.addView(
                            TextView(context).apply {
                                text = b.name
                                textSize = 12f
                                typeface = fontRegular
                                setTextColor(p.textPrimary)
                                gravity = Gravity.CENTER
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            },
                            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                topMargin = dp(6f)
                            },
                        )
                        col.setOnClickListener {
                            AppStore.openBotProfile(b.id, fromChat = false)
                        }
                    } else {
                        val manageBox = FrameLayout(context).apply {
                            background = roundedBg(p.bgElevated, dpF(12f), dp(0.75f).coerceAtLeast(1), p.borderStrong)
                            addView(
                                ImageView(context).apply {
                                    layoutParams = FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER)
                                    setImageDrawable(AppIconDrawable(AppIcon.PLUS, p.textSecondary, dpF(1.9f)))
                                },
                            )
                        }
                        col.addView(manageBox, LinearLayout.LayoutParams(dp(48f), dp(48f)))
                        col.addView(
                            TextView(context).apply {
                                text = L("管理", "Manage")
                                textSize = 12f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                                gravity = Gravity.CENTER
                                maxLines = 1
                            },
                            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                topMargin = dp(6f)
                            },
                        )
                        col.setOnClickListener {
                            BotSheets.showEditGroupMembersSheet(context, conv.id)
                        }
                    }
                    row.addView(col, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                }
            }
            memberGrid.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        membersCard.addView(memberGrid)
        overviewCol.addView(membersCard)

        // 2. Group Settings Card
        addSectionLabel(overviewCol, L("群聊设置", "Group Settings"))
        val settingsCard = makeGroupedCard()
        addNavRow(
            card = settingsCard,
            icon = AppIcon.EDIT,
            title = L("群聊名称", "Group Name"),
            valueLabel = AppStore.conversationDisplayName(conv),
        ) {
            MonochromeDialog.showTextInput(
                context = context,
                title = L("修改群聊名称", "Rename Group"),
                fieldLabel = L("群聊名称", "Group Name"),
                initialText = AppStore.conversationDisplayName(conv),
                hintText = L("输入群聊名称", "Enter group name"),
            ) { nextName ->
                AppStore.renameBotConversation(conv.id, nextName)
            }
        }
        settingsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = settingsCard,
            icon = AppIcon.SPARKLE,
            title = L("讨论模式", "Discussion Mode"),
            valueLabel = conv.discussionMode.label,
        ) {
            openSubSection(ProfileSection.GROUP_MODE)
        }
        settingsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = settingsCard,
            icon = AppIcon.SEARCH,
            title = L("查看聊天记录", "View Chat History"),
        ) {
            openSubSection(ProfileSection.CHAT_HISTORY)
        }
        settingsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addSwitchRow(
            card = settingsCard,
            title = L("置顶群聊", "Pin Group"),
            checked = conv.isPinned,
        ) {
            AppStore.toggleBotConversationPinned(conv.id)
        }
        settingsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addSwitchRow(
            card = settingsCard,
            title = L("消息免打扰", "Mute Notifications"),
            checked = conv.isMuted,
        ) {
            AppStore.toggleBotConversationMuted(conv.id)
        }
        overviewCol.addView(settingsCard)

        // 3. Group Topics Management Card
        val topicHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(20f), dp(4f), dp(8f))
        }
        topicHeaderRow.addView(
            TextView(context).apply {
                text = L("群话题 (${conv.topics.size})", "Topics (${conv.topics.size})")
                textSize = 13f
                typeface = fontSemibold
                setTextColor(p.textMuted)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        topicHeaderRow.addView(
            TextView(context).apply {
                text = L("+ 新建话题", "+ New Topic")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.accent)
                setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                background = roundedBg(p.accentSoft, dpF(8f))
                setOnClickListener {
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = L("新建群话题", "New Group Topic"),
                        fieldLabel = L("话题名称", "Topic Name"),
                        initialText = L("话题 #${conv.topics.size + 1}", "Topic #${conv.topics.size + 1}"),
                        hintText = L("输入话题名称", "Enter topic name"),
                        confirmLabel = L("创建", "Create"),
                    ) { title ->
                        AppStore.createGroupTopic(conv.id, title)
                    }
                }
            },
        )
        overviewCol.addView(topicHeaderRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val topicsCard = makeGroupedCard()
        if (conv.topics.isEmpty()) {
            topicsCard.addView(
                TextView(context).apply {
                    text = L("暂无群话题", "No topics yet")
                    textSize = 14.5f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    gravity = Gravity.CENTER
                    setPadding(dp(16f), dp(20f), dp(16f), dp(20f))
                },
            )
        } else {
            conv.topics.forEachIndexed { idx, topic ->
                if (idx > 0) {
                    topicsCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                }
                val isCurrent = topic.id == conv.activeTopicId
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(52f)
                    setPadding(dp(16f), dp(10f), dp(12f), dp(10f))
                    setOnClickListener {
                        AppStore.selectGroupTopic(conv.id, topic.id)
                        onOpenConversation(conv.id)
                    }
                }
                row.addView(
                    TextView(context).apply {
                        text = "# ${topic.title}"
                        textSize = 15f
                        typeface = if (isCurrent) fontSemibold else fontRegular
                        setTextColor(if (isCurrent) p.accent else p.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
                )
                row.addView(
                    ImageView(context).apply {
                        setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
                        setImageDrawable(AppIconDrawable(AppIcon.EDIT, p.textSecondary, dpF(1.75f)))
                        setOnClickListener {
                            MonochromeDialog.showTextInput(
                                context = context,
                                title = L("重命名话题", "Rename Topic"),
                                fieldLabel = L("话题名称", "Topic Name"),
                                initialText = topic.title,
                                hintText = L("输入话题名称", "Enter topic name"),
                            ) { nextTitle ->
                                AppStore.renameGroupTopic(conv.id, topic.id, nextTitle)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(dp(30f), dp(30f)),
                )
                if (conv.topics.size > 1) {
                    row.addView(
                        ImageView(context).apply {
                            setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
                            setImageDrawable(AppIconDrawable(AppIcon.TRASH, p.danger, dpF(1.75f)))
                            setOnClickListener {
                                HapticsEngine.destructiveWarning(it)
                                MonochromeDialog.showConfirmDestructive(
                                    context = context,
                                    title = L("删除群话题", "Delete Topic"),
                                    message = L(
                                        "确定删除话题「# ${topic.title}」及其中消息吗？",
                                        "Delete topic \"# ${topic.title}\" and all its messages?",
                                    ),
                                    confirmLabel = L("删除", "Delete"),
                                ) {
                                    AppStore.deleteGroupTopic(conv.id, topic.id)
                                }
                            }
                        },
                        LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginStart = dp(2f) },
                    )
                }
                topicsCard.addView(row)
            }
        }
        overviewCol.addView(topicsCard)

        // 4. Clear / Dissolve Group Actions Card
        val dangerCard = makeGroupedCard()
        dangerCard.addView(
            TextView(context).apply {
                text = L("清空聊天记录", "Clear Chat History")
                textSize = 15.5f
                typeface = fontRegular
                gravity = Gravity.CENTER
                minimumHeight = dp(52f)
                setTextColor(p.textPrimary)
                setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
                setOnClickListener {
                    HapticsEngine.destructiveWarning(it)
                    MonochromeDialog.showConfirmDestructive(
                        context = context,
                        title = L("清空聊天记录", "Clear Chat History"),
                        message = L(
                            "确定清空「${AppStore.conversationDisplayName(conv)}」所有话题的全部聊天记录吗？各成员的长期记忆（MEMORY.md）将完整保留，不会被清除。",
                            "Clear all chat history across every topic in \"${AppStore.conversationDisplayName(conv)}\"? Each member's long-term memory (MEMORY.md) will be kept intact.",
                        ),
                        confirmLabel = L("清空", "Clear"),
                    ) {
                        AppStore.clearGroupChatHistory(conv.id)
                        MiloToast.show(context, L("已清空群聊全部话题记录（长期记忆已保留）", "Cleared all group topic history (memory kept)"))
                    }
                }
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        dangerCard.addView(makeDivider(context, p.border))
        dangerCard.addView(
            TextView(context).apply {
                text = L("解散群聊", "Disband Group")
                textSize = 15.5f
                typeface = fontMedium
                gravity = Gravity.CENTER
                minimumHeight = dp(52f)
                setTextColor(p.danger)
                setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
                setOnClickListener {
                    HapticsEngine.destructiveWarning(it)
                    MonochromeDialog.showConfirmDestructive(
                        context = context,
                        title = L("解散群聊", "Disband Group"),
                        message = L(
                            "确定解散「${AppStore.conversationDisplayName(conv)}」并删除所有话题记录吗？",
                            "Disband \"${AppStore.conversationDisplayName(conv)}\" and delete all topic history?",
                        ),
                        confirmLabel = L("解散", "Disband"),
                    ) {
                        AppStore.deleteBotConversation(conv.id)
                    }
                }
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        overviewCol.addView(
            dangerCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(20f)
            },
        )
    }

    private fun rebuildGroupModeDetail(conv: BotConversation) {
        val p = AppStore.palette
        detailCol.removeAllViews()
        addSectionLabel(detailCol, L("选择多 Bot 协同规则", "Multi-Bot Collaboration Mode"), topDp = 6f)
        val modeCard = makeGroupedCard()
        GroupDiscussionMode.entries.forEachIndexed { idx, mode ->
            if (idx > 0) {
                modeCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
            }
            addSelectionRow(
                card = modeCard,
                title = mode.label,
                selected = mode == conv.discussionMode,
                subtitle = mode.description,
            ) {
                AppStore.setGroupDiscussionMode(conv.id, mode)
            }
        }
        detailCol.addView(modeCard)
    }

    private fun rebuildCreateBotForm() {
        val p = AppStore.palette
        overviewCol.removeAllViews()

        // 1. Identity Card (Avatar Picker + Bot Name)
        val heroCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(18f), dp(18f), dp(18f))
            background = roundedBg(p.bgSurface, dpF(20f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
            applySoftShadow(this, 2f)
        }
        val avatarPreview = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageDrawable(BotAvatarDrawable(createBotAvatarStyle, createBotAvatarColor, dpF(18f)))
        }
        val avatarHintLabel = TextView(context).apply {
            text = L("更换头像 · ${createBotAvatarStyle.label}", "Change Avatar · ${createBotAvatarStyle.label}")
            textSize = 13f
            typeface = fontMedium
            setTextColor(p.accent)
        }
        val openAvatarPicker = { v: View ->
            BotSheets.showAvatarPickerSheet(context, createBotAvatarStyle, createBotAvatarColor) { style, color ->
                createBotAvatarStyle = style
                createBotAvatarColor = color
                avatarPreview.setImageDrawable(BotAvatarDrawable(style, color, dpF(18f)))
                avatarHintLabel.text = L("更换头像 · ${style.label}", "Change Avatar · ${style.label}")
            }
        }
        avatarPreview.setOnClickListener { openAvatarPicker(it) }
        avatarHintLabel.setOnClickListener { openAvatarPicker(it) }

        val nameInput = EditText(context).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                isAutoHandwritingEnabled = false
            }
            if (createBotName.isNotEmpty()) setText(createBotName)
            hint = L("助手名称（留空自动命名）", "Assistant name (auto if blank)")
            textSize = 18f
            typeface = fontSemibold
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            background = null
            isSingleLine = true
            setPadding(0, dp(2f), 0, dp(4f))
            addTextChangedListener(
                object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) {
                        createBotName = s?.toString().orEmpty()
                    }
                },
            )
        }
        val identityCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        identityCol.addView(nameInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        identityCol.addView(
            avatarHintLabel,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
        )
        heroCard.addView(avatarPreview, LinearLayout.LayoutParams(dp(64f), dp(64f)).apply { marginEnd = dp(16f) })
        heroCard.addView(identityCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        overviewCol.addView(heroCard)

        // 2. SOUL.md Definition
        addSectionLabel(overviewCol, L("这个助手要帮你做什么？", "What should this assistant do for you?"))
        val soulCard = makeGroupedCard().apply {
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        }
        soulCard.addView(
            EditText(context).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    isAutoHandwritingEnabled = false
                }
                if (createBotSoul.isNotEmpty()) setText(createBotSoul)
                hint = L(
                    "描述这个助手的身份、职责分工与做事原则…",
                    "Describe this assistant's identity, responsibilities & rules…",
                )
                textSize = 15f
                typeface = fontRegular
                setTextColor(p.textPrimary)
                setHintTextColor(p.textMuted)
                background = null
                minLines = 4
                maxLines = 7
                gravity = Gravity.TOP or Gravity.START
                setLineSpacing(dpF(4f), 1f)
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(s: Editable?) {
                            createBotSoul = s?.toString().orEmpty()
                        }
                    },
                )
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        overviewCol.addView(soulCard)

        // 3. Role Type
        addSectionLabel(overviewCol, L("角色类型", "Role Type"))
        val roleTrack = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
            background = roundedBg(p.segmentedTrackBg, dpF(MiloRadius.SEGMENTED_TRACK))
        }
        fun rebuildRoleSegment() {
            roleTrack.removeAllViews()
            BotRoleKind.entries.forEach { role ->
                val active = role == createBotRoleKind
                roleTrack.addView(
                    TextView(context).apply {
                        text = role.label
                        textSize = 14f
                        typeface = if (active) fontSemibold else fontRegular
                        gravity = Gravity.CENTER
                        setTextColor(if (active) p.textPrimary else p.textMuted)
                        setPadding(dp(8f), dp(9f), dp(8f), dp(9f))
                        background = if (active) roundedBg(p.segmentedActiveBg, dpF(10f)) else null
                        setOnClickListener {
                            createBotRoleKind = role
                            rebuildRoleSegment()
                        }
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
            }
        }
        rebuildRoleSegment()
        overviewCol.addView(roleTrack, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 4. Model & Permission
        addSectionLabel(overviewCol, L("模型与权限", "Model & Permissions"))
        overviewCol.addView(
            ModelSelectorSheet.buildEmbeddedCard(
                context = context,
                initialConfig = SessionModelConfig(
                    providerName = createBotProvider,
                    modelName = createBotModel,
                    reasoningEffort = createBotEffort,
                    permission = createBotPermission,
                    fastMode = createBotFastMode,
                ),
            ) { prov, mdl, eff, perm, fast ->
                createBotProvider = prov
                createBotModel = mdl
                createBotEffort = eff
                createBotPermission = perm
                createBotFastMode = fast
                val opt = AppStore.modelOptionFor(prov, mdl)
                SessionModelConfig(
                    providerName = prov,
                    modelName = mdl,
                    reasoningEffort = AppStore.coerceEffortForModel(prov, mdl, eff),
                    permission = perm,
                    fastMode = fast && (opt?.supportsFastMode == true),
                )
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )

        // 5. Memory & Schedule
        addSectionLabel(overviewCol, L("记忆与定时", "Memory & Schedule"))
        val prefsCard = makeGroupedCard()
        val presetsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        fun rebuildPrefsCard() {
            prefsCard.removeAllViews()
            addSwitchRow(
                card = prefsCard,
                title = L("对话中自动更新 MEMORY.md", "Auto-update MEMORY.md in chats"),
                checked = createBotAutoMemory,
            ) {
                createBotAutoMemory = !createBotAutoMemory
                rebuildPrefsCard()
            }
            prefsCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
            addSwitchRow(
                card = prefsCard,
                title = L("定时汇报", "Scheduled Reports"),
                checked = createBotScheduleEnabled,
            ) {
                createBotScheduleEnabled = !createBotScheduleEnabled
                rebuildPrefsCard()
            }

            presetsContainer.removeAllViews()
            if (createBotScheduleEnabled) {
                val scheduleCard = makeGroupedCard()
                val presets = listOf("每天 09:30 晨间简报", "每天 18:00 日终总结", "每 4 小时健康巡检")
                presets.forEachIndexed { idx, preset ->
                    if (idx > 0) scheduleCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                    addSelectionRow(
                        card = scheduleCard,
                        title = localizeCronPreset(preset),
                        selected = preset == createBotCronPreset,
                    ) {
                        createBotCronPreset = preset
                        rebuildPrefsCard()
                    }
                }
                presetsContainer.addView(
                    scheduleCard,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(10f)
                    },
                )
            }
        }
        rebuildPrefsCard()
        overviewCol.addView(prefsCard)
        overviewCol.addView(presetsContainer)

        // 6. Primary Submit CTA
        overviewCol.addView(
            TextView(context).apply {
                text = L("创建助手", "Create Assistant")
                textSize = 15.5f
                typeface = fontSemibold
                gravity = Gravity.CENTER
                minimumHeight = dp(48f)
                setTextColor(p.bgSurface)
                background = roundedBg(p.textPrimary, dpF(15f))
                setOnClickListener {
                    hideIme()
                    val customName = createBotName.trim()
                    val cleanSoul = createBotSoul.trim()
                    val derivedName = customName.ifEmpty {
                        cleanSoul
                            .removePrefix("帮我")
                            .removePrefix("负责")
                            .replace(Regex("""[，。；！？、：:,.!?].*"""), "")
                            .trim()
                            .take(10)
                    }
                    val created = AppStore.createBot(
                        name = derivedName,
                        roleTag = "",
                        model = createBotModel,
                        roleKind = createBotRoleKind,
                        providerName = createBotProvider,
                        permission = createBotPermission,
                        cronLabel = if (createBotScheduleEnabled) createBotCronPreset else null,
                        soulPrompt = cleanSoul,
                        avatarStyle = createBotAvatarStyle,
                        avatarColor = createBotAvatarColor,
                        effort = createBotEffort,
                        fastMode = createBotFastMode,
                        autoUpdateMemory = createBotAutoMemory,
                    )
                    MiloToast.show(context, L("已创建「${created.name}」", "Created \"${created.name}\""))
                    AppStore.openBotChat(created.id)
                }
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48f)).apply {
                topMargin = dp(24f)
            },
        )
    }

    private fun rebuildCreateGroupForm() {
        val p = AppStore.palette
        overviewCol.removeAllViews()

        // 1. Group Title
        addSectionLabel(overviewCol, L("群聊名称", "Group Name"), topDp = 6f)
        val titleCard = makeGroupedCard().apply {
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
        }
        titleCard.addView(
            EditText(context).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    isAutoHandwritingEnabled = false
                }
                if (createGroupTitle.isNotEmpty()) setText(createGroupTitle)
                hint = L("输入群聊名称（留空自动生成）", "Enter group name (auto if blank)")
                textSize = 15.5f
                typeface = fontRegular
                setTextColor(p.textPrimary)
                setHintTextColor(p.textMuted)
                background = null
                isSingleLine = true
                setPadding(0, dp(4f), 0, dp(4f))
                addTextChangedListener(
                    object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(s: Editable?) {
                            createGroupTitle = s?.toString().orEmpty()
                        }
                    },
                )
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        overviewCol.addView(titleCard)

        // 2. Members Checklist with live filter
        val memberHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(20f), dp(4f), dp(8f))
        }
        val memberHeaderLabel = TextView(context).apply {
            textSize = 13f
            typeface = fontSemibold
            setTextColor(p.textMuted)
        }
        val toggleAllBtn = TextView(context).apply {
            textSize = 13f
            typeface = fontMedium
            setTextColor(p.accent)
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            background = roundedBg(p.accentSoft, dpF(8f))
        }
        memberHeaderRow.addView(memberHeaderLabel, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        memberHeaderRow.addView(toggleAllBtn)
        overviewCol.addView(memberHeaderRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val membersCard = makeGroupedCard()
        val searchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        }
        searchRow.addView(
            ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).apply { marginEnd = dp(8f) }
                setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textMuted, dpF(1.85f)))
            },
        )
        val searchInput = EditText(context).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                isAutoHandwritingEnabled = false
            }
            if (createGroupMemberQuery.isNotEmpty()) setText(createGroupMemberQuery)
            hint = L("搜索联系人…", "Search contacts…")
            textSize = 14.5f
            typeface = fontRegular
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            background = null
            isSingleLine = true
            setPadding(0, dp(2f), 0, dp(2f))
        }
        searchRow.addView(searchInput, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        membersCard.addView(searchRow)
        membersCard.addView(makeDivider(context, p.border))

        val membersListHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        membersCard.addView(membersListHost)
        overviewCol.addView(membersCard)

        val submitBtn = TextView(context).apply {
            textSize = 15.5f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            minimumHeight = dp(48f)
            setTextColor(p.bgSurface)
            background = roundedBg(p.textPrimary, dpF(15f))
        }

        fun refreshMembersList() {
            val allBots = AppStore.bots.toList()
            val q = createGroupMemberQuery.trim()
            val filtered = if (q.isEmpty()) {
                allBots
            } else {
                allBots.filter { b ->
                    b.name.contains(q, ignoreCase = true) ||
                        NativePhysicsEngine.fuzzyScore(q, b.name) > 0
                }
            }
            memberHeaderLabel.text = L("群成员 (${createGroupSelectedIds.size})", "Members (${createGroupSelectedIds.size})")
            toggleAllBtn.text = if (createGroupSelectedIds.size >= allBots.size && allBots.isNotEmpty()) L("清空", "Clear") else L("全选", "Select All")
            submitBtn.text = L("创建群聊 (${createGroupSelectedIds.size})", "Create Group (${createGroupSelectedIds.size})")

            membersListHost.removeAllViews()
            if (filtered.isEmpty()) {
                membersListHost.addView(
                    TextView(context).apply {
                        text = L("未找到匹配的联系人", "No matching contacts")
                        textSize = 14f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                        gravity = Gravity.CENTER
                        setPadding(dp(16f), dp(20f), dp(16f), dp(20f))
                    },
                )
                return
            }
            filtered.forEachIndexed { idx, bot ->
                if (idx > 0) membersListHost.addView(makeDivider(context, p.border, startMarginDp = 66f))
                val chosen = bot.id in createGroupSelectedIds
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(54f)
                    setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
                    setOnClickListener {
                        if (chosen) {
                            createGroupSelectedIds.remove(bot.id)
                        } else {
                            createGroupSelectedIds.add(bot.id)
                        }
                        refreshMembersList()
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_XY
                        setImageDrawable(BotAvatarDrawable(bot.avatarStyle, bot.avatarColor, dpF(10f)))
                    },
                    LinearLayout.LayoutParams(dp(38f), dp(38f)).apply { marginEnd = dp(12f) },
                )
                row.addView(
                    TextView(context).apply {
                        text = bot.name
                        textSize = 15.5f
                        typeface = if (chosen) fontSemibold else fontRegular
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                val badge = FrameLayout(context).apply {
                    background = if (chosen) {
                        roundedBg(p.textPrimary, dpF(12f))
                    } else {
                        roundedBg(0x00000000, dpF(12f), dp(1f).coerceAtLeast(1), p.borderStrong)
                    }
                    if (chosen) {
                        addView(
                            ImageView(context).apply {
                                layoutParams = FrameLayout.LayoutParams(dp(13f), dp(13f), Gravity.CENTER)
                                setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.bgSurface, dpF(2.1f)))
                            },
                        )
                    }
                }
                row.addView(badge, LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginStart = dp(8f) })
                membersListHost.addView(row)
            }
        }

        searchInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    createGroupMemberQuery = s?.toString().orEmpty()
                    refreshMembersList()
                }
            },
        )
        toggleAllBtn.setOnClickListener {
            val allBots = AppStore.bots.toList()
            if (createGroupSelectedIds.size >= allBots.size) {
                createGroupSelectedIds.clear()
            } else {
                createGroupSelectedIds.clear()
                allBots.forEach { b -> createGroupSelectedIds.add(b.id) }
            }
            refreshMembersList()
        }

        // 3. Discussion Mode
        addSectionLabel(overviewCol, L("讨论模式", "Discussion Mode"))
        val modeCard = makeGroupedCard()
        fun rebuildModeCard() {
            modeCard.removeAllViews()
            GroupDiscussionMode.entries.forEachIndexed { idx, mode ->
                if (idx > 0) modeCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                addSelectionRow(
                    card = modeCard,
                    title = mode.label,
                    selected = mode == createGroupMode,
                    subtitle = null,
                ) {
                    createGroupMode = mode
                    rebuildModeCard()
                }
            }
        }
        rebuildModeCard()
        overviewCol.addView(modeCard)

        refreshMembersList()
        submitBtn.setOnClickListener {
            val minMembers = if (AppStore.bots.size >= 2) 2 else 1
            if (createGroupSelectedIds.size < minMembers) {
                HapticsEngine.destructiveWarning(it)
                MiloToast.show(context, L("请至少选择 $minMembers 位助手", "Select at least $minMembers assistant(s)"))
                return@setOnClickListener
            }
            hideIme()
            val grp = AppStore.createBotGroup(
                title = createGroupTitle,
                memberBotIds = createGroupSelectedIds.toList(),
                mode = createGroupMode,
            )
            MiloToast.show(context, L("已创建「${grp.title}」", "Created \"${grp.title}\""))
        }
        overviewCol.addView(
            submitBtn,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48f)).apply {
                topMargin = dp(24f)
            },
        )
    }

    private fun rebuildDetail(bot: BotContact, section: ProfileSection) {
        val p = AppStore.palette
        liveMemoryAutoSwitchSync = null
        detailCol.removeAllViews()

        when (section) {
            ProfileSection.OVERVIEW -> Unit

            ProfileSection.SOUL -> {
                addSectionLabel(detailCol, L("角色与职责", "Role & Responsibilities"), topDp = 6f)
                val editorCard = makeGroupedCard().apply {
                    setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                }
                val initialSoul = editingSoulDraft ?: bot.soulPrompt
                editingSoulDraft = initialSoul
                val soulInput = EditText(context).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        isAutoHandwritingEnabled = false
                    }
                    setText(initialSoul)
                    setSelection(text?.length ?: 0)
                    hint = L(
                        "描述这个助手是谁、要帮你解决什么问题、遵循哪些原则…",
                        "Describe who this assistant is, what problems it solves, and its rules…",
                    )
                    textSize = 15.5f
                    typeface = fontRegular
                    setTextColor(p.textPrimary)
                    setHintTextColor(p.textMuted)
                    background = null
                    minLines = 6
                    gravity = Gravity.TOP or Gravity.START
                    setLineSpacing(dpF(4f), 1f)
                    addTextChangedListener(
                        object : TextWatcher {
                            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                            override fun afterTextChanged(s: Editable?) {
                                editingSoulDraft = s?.toString().orEmpty()
                            }
                        },
                    )
                }
                editorCard.addView(soulInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                detailCol.addView(editorCard)

                detailCol.addView(
                    TextView(context).apply {
                        text = L("保存", "Save")
                        textSize = 15.5f
                        typeface = fontMedium
                        gravity = Gravity.CENTER
                        minimumHeight = dp(46f)
                        setTextColor(p.bgSurface)
                        background = roundedBg(p.textPrimary, dpF(14f))
                        setOnClickListener {
                            AppStore.updateBotSoulPrompt(bot.id, editingSoulDraft.orEmpty())
                            editingSoulDraft = null
                            MiloToast.show(context, L("已保存助手职责", "Saved assistant role"))
                            popSubSectionIfNeeded()
                        }
                    },
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)).apply {
                        topMargin = dp(16f)
                    },
                )
            }

            ProfileSection.MODEL_CONFIG -> {
                addSectionLabel(detailCol, L("模型、推理与权限", "Model, Reasoning & Permissions"), topDp = 6f)
                val cfg = SessionModelConfig(
                    providerName = bot.providerName,
                    modelName = bot.model,
                    reasoningEffort = bot.effort,
                    permission = bot.permission,
                    fastMode = bot.fastMode,
                )
                detailCol.addView(
                    ModelSelectorSheet.buildEmbeddedCard(
                        context = context,
                        initialConfig = cfg,
                    ) { prov, mdl, eff, perm, fast ->
                        AppStore.updateBotProfileConfig(
                            botId = bot.id,
                            providerName = prov,
                            model = mdl,
                            effort = eff,
                            permission = perm,
                            fastMode = fast,
                        )
                        val updatedBot = AppStore.botById(bot.id) ?: bot
                        SessionModelConfig(
                            providerName = updatedBot.providerName,
                            modelName = updatedBot.model,
                            reasoningEffort = updatedBot.effort,
                            permission = updatedBot.permission,
                            fastMode = updatedBot.fastMode,
                        )
                    },
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
            }

            ProfileSection.MEMORIES -> {
                addSectionLabel(detailCol, L("自动同步", "Auto Sync"), topDp = 6f)
                val autoCard = makeGroupedCard()
                fun bindAutoSwitchRow(checked: Boolean) {
                    autoCard.removeAllViews()
                    addSwitchRow(
                        card = autoCard,
                        title = L("对话中自动更新 MEMORY.md", "Auto-update MEMORY.md in chats"),
                        checked = checked,
                    ) {
                        val currentChecked = AppStore.botById(bot.id)?.autoUpdateMemory ?: checked
                        val nextChecked = !currentChecked
                        AppStore.setBotAutoUpdateMemory(bot.id, nextChecked)
                        bindAutoSwitchRow(nextChecked)
                    }
                }
                bindAutoSwitchRow(bot.autoUpdateMemory)
                liveMemoryAutoSwitchSync = ::bindAutoSwitchRow
                detailCol.addView(autoCard)

                val displayMemoryMd = editingMemoryDraft ?: bot.memoryMarkdown
                val hasUnsavedMemoryDraft = editingMemoryDraft != null && editingMemoryDraft != bot.memoryMarkdown

                val headerRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(6f), dp(20f), dp(4f), dp(8f))
                }
                headerRow.addView(
                    TextView(context).apply {
                        text = if (hasUnsavedMemoryDraft) {
                            L("MEMORY.md · 未保存草稿", "MEMORY.md · Unsaved draft")
                        } else {
                            "MEMORY.md · ${MiloL10n.localize(bot.memoryUpdatedAt)}"
                        }
                        textSize = 13f
                        typeface = fontSemibold
                        setTextColor(if (hasUnsavedMemoryDraft) p.accent else p.textMuted)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(8f)
                    },
                )
                if (!isEditingMemoryMd && isMemoryRevealed && displayMemoryMd.isNotBlank()) {
                    headerRow.addView(
                        TextView(context).apply {
                            text = L("收起", "Collapse")
                            textSize = 13.5f
                            typeface = fontMedium
                            setTextColor(p.textSecondary)
                            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                            background = roundedBg(p.bgElevated, dpF(8f))
                            setOnClickListener {
                                isMemoryRevealed = false
                                animateMemoryUnveilOnce = false
                                rebuildDetail(bot, ProfileSection.MEMORIES)
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = dp(6f)
                        },
                    )
                }
                headerRow.addView(
                    TextView(context).apply {
                        text = if (isEditingMemoryMd) L("预览", "Preview") else L("编辑", "Edit")
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                        setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                        background = roundedBg(p.accentSoft, dpF(8f))
                        setOnClickListener {
                            if (!isEditingMemoryMd) {
                                if (editingMemoryDraft == null) {
                                    editingMemoryDraft = bot.memoryMarkdown
                                }
                                isEditingMemoryMd = true
                            } else {
                                hideIme()
                                if (editingMemoryDraft == bot.memoryMarkdown) {
                                    editingMemoryDraft = null
                                }
                                isEditingMemoryMd = false
                                isMemoryRevealed = true
                            }
                            rebuildDetail(bot, ProfileSection.MEMORIES)
                        }
                    },
                )
                detailCol.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

                if (isEditingMemoryMd) {
                    val docCard = makeGroupedCard().apply {
                        setPadding(dp(16f), dp(15f), dp(16f), dp(15f))
                    }
                    val mdInput = EditText(context).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            isAutoHandwritingEnabled = false
                        }
                        setText(editingMemoryDraft ?: bot.memoryMarkdown)
                        setSelection(text?.length ?: 0)
                        hint = L(
                            "# MEMORY.md\n\n## 偏好与准则\n- 记录助手长期记忆与协作规则…",
                            "# MEMORY.md\n\n## Preferences & Rules\n- Record long-term memory and working rules…",
                        )
                        textSize = 14.5f
                        typeface = Typeface.MONOSPACE
                        setTextColor(p.textPrimary)
                        setHintTextColor(p.textMuted)
                        background = null
                        minLines = 10
                        gravity = Gravity.TOP or Gravity.START
                        setLineSpacing(dpF(4f), 1f)
                        addTextChangedListener(
                            object : TextWatcher {
                                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                                override fun afterTextChanged(s: Editable?) {
                                    editingMemoryDraft = s?.toString().orEmpty()
                                }
                            },
                        )
                    }
                    docCard.addView(
                        mdInput,
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                    )
                    detailCol.addView(docCard)

                    detailCol.addView(
                        TextView(context).apply {
                            text = L("保存 MEMORY.md", "Save MEMORY.md")
                            textSize = 15.5f
                            typeface = fontMedium
                            gravity = Gravity.CENTER
                            minimumHeight = dp(46f)
                            setTextColor(p.bgSurface)
                            background = roundedBg(p.textPrimary, dpF(14f))
                            setOnClickListener {
                                hideIme()
                                isEditingMemoryMd = false
                                isMemoryRevealed = true
                                val toSave = editingMemoryDraft ?: bot.memoryMarkdown
                                editingMemoryDraft = null
                                AppStore.updateBotMemoryMarkdown(bot.id, toSave)
                                MiloToast.show(context, L("已保存长期记忆", "Saved long-term memory"))
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)).apply {
                            topMargin = dp(16f)
                        },
                    )
                } else if (displayMemoryMd.isBlank()) {
                    val docCard = makeGroupedCard().apply {
                        setPadding(dp(16f), dp(15f), dp(16f), dp(15f))
                    }
                    docCard.addView(
                        TextView(context).apply {
                            text = L(
                                "暂无 MEMORY.md 内容，对话后将自动沉淀，或轻触右上角「编辑」手动编写。",
                                "No MEMORY.md yet. Memories accumulate automatically after chats, or tap \"Edit\" above to write manually.",
                            )
                            textSize = 14.5f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            setLineSpacing(dpF(4f), 1f)
                            setPadding(0, dp(8f), 0, dp(8f))
                            setOnClickListener {
                                editingMemoryDraft = L(
                                    "# MEMORY.md\n\n## 偏好与准则\n- ",
                                    "# MEMORY.md\n\n## Preferences & Rules\n- ",
                                )
                                isEditingMemoryMd = true
                                rebuildDetail(bot, ProfileSection.MEMORIES)
                            }
                        },
                    )
                    detailCol.addView(docCard)
                } else {
                    val mdWrap = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(16f), dp(15f), dp(16f), dp(15f))
                    }
                    val mdContainer = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                    }
                    ChatMarkdownRenderer.renderInto(
                        container = mdContainer,
                        text = displayMemoryMd,
                        selectableText = isMemoryRevealed,
                        onCopyCode = { code ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("memory_code", code))
                            MiloToast.show(context, L("已复制代码", "Code copied"))
                        },
                    )
                    mdWrap.addView(
                        mdContainer,
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                    )
                    val shouldAnimate = animateMemoryUnveilOnce
                    animateMemoryUnveilOnce = false
                    detailCol.addView(
                        wrapWithFrostedVeil(
                            contentView = mdWrap,
                            revealed = isMemoryRevealed,
                            animateUnveil = shouldAnimate,
                            collapsedHeightDp = 152f,
                            pillIcon = AppIcon.FILE,
                            pillText = L("轻触打开 MEMORY.md", "Tap to open MEMORY.md"),
                            onReveal = {
                                isMemoryRevealed = true
                                animateMemoryUnveilOnce = true
                                rebuildDetail(bot, ProfileSection.MEMORIES)
                            },
                        ),
                    )
                    if (hasUnsavedMemoryDraft) {
                        detailCol.addView(
                            TextView(context).apply {
                                text = L("保存 MEMORY.md", "Save MEMORY.md")
                                textSize = 15.5f
                                typeface = fontMedium
                                gravity = Gravity.CENTER
                                minimumHeight = dp(46f)
                                setTextColor(p.bgSurface)
                                background = roundedBg(p.textPrimary, dpF(14f))
                                setOnClickListener {
                                    val toSave = editingMemoryDraft ?: bot.memoryMarkdown
                                    editingMemoryDraft = null
                                    AppStore.updateBotMemoryMarkdown(bot.id, toSave)
                                    MiloToast.show(context, L("已保存长期记忆", "Saved long-term memory"))
                                }
                            },
                            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)).apply {
                                topMargin = dp(16f)
                            },
                        )
                    }
                }
            }

            ProfileSection.SCHEDULE -> {
                val isProactiveOn = bot.proactiveMode != BotProactiveMode.OFF
                val todaySent = proactiveEffectiveTodaySent(bot.proactiveTodaySent, bot.proactiveLastSentAtMs)
                val gapHint = proactiveEstimatedGapLabel(bot.proactiveDailyLimit, bot.proactiveQuietHours)

                // 1. Unified Master Card: Switch + Daily Limit + Style + Quiet Hours
                val masterCard = makeGroupedCard()
                addSwitchRow(
                    card = masterCard,
                    title = L("主动消息", "Proactive Messages"),
                    checked = isProactiveOn,
                    minHeightDp = 56f,
                ) {
                    val nextMode = if (isProactiveOn) BotProactiveMode.OFF else BotProactiveMode.SMART
                    AppStore.updateBotProactiveConfig(bot.id, mode = nextMode)
                    MiloToast.show(
                        context,
                        if (nextMode == BotProactiveMode.OFF) L("已关闭主动消息", "Proactive messages off")
                        else L("已开启主动消息", "Proactive messages on"),
                    )
                }

                // Subtle live status subtitle inside the master card
                val mutedPrimaryConv = AppStore.botConversations.firstOrNull {
                    it.botId == bot.id && it.kind != BotConvKind.GROUP && it.isMuted
                }
                val isPrimaryConvMuted = mutedPrimaryConv != null
                val statusSummary = if (!isProactiveOn) {
                    L("关闭后仅在你提问时回复", "Replies only when you message")
                } else {
                    buildList {
                        add(L("今日 $todaySent/${bot.proactiveDailyLimit} 次", "Today $todaySent/${bot.proactiveDailyLimit}"))
                        add(gapHint)
                        val st = bot.proactiveLastStatus.trim()
                        if (st.isNotEmpty() && st != "跳过：会话已静音") add(MiloL10n.localize(st))
                        if (isPrimaryConvMuted && !st.contains("免打扰静默")) {
                            add(L("免打扰静默送达", "Quiet in-chat delivery"))
                        }
                    }.joinToString(" · ")
                }
                masterCard.addView(
                    TextView(context).apply {
                        text = statusSummary
                        textSize = 13f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(16f), 0, dp(16f), dp(12f))
                    },
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )

                if (isProactiveOn) {
                    // Row 2: Daily Limit (clean compact stepper, no redundant chip wall)
                    masterCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                    val limitRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(56f)
                        setPadding(dp(16f), dp(8f), dp(14f), dp(8f))
                    }
                    limitRow.addView(
                        TextView(context).apply {
                            text = L("每日次数", "Daily Limit")
                            textSize = 15f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                        },
                        LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                    )
                    val stepper = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = roundedBg(p.bgElevated, dpF(12f), dp(0.5f).coerceAtLeast(1), p.border)
                        setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
                    }
                    val minusBtn = TextView(context).apply {
                        text = "−"
                        textSize = 18f
                        typeface = fontSemibold
                        gravity = Gravity.CENTER
                        setTextColor(if (bot.proactiveDailyLimit <= 1) p.textMuted else p.textPrimary)
                        background = roundedBg(p.bgSurface, dpF(9f))
                        contentDescription = L("减少每日主动消息次数", "Decrease daily proactive limit")
                        isEnabled = bot.proactiveDailyLimit > 1
                        setOnClickListener {
                            AppStore.updateBotProactiveConfig(bot.id, dailyLimit = (bot.proactiveDailyLimit - 1).coerceAtLeast(1))
                        }
                    }
                    val countLabel = TextView(context).apply {
                        text = L("${bot.proactiveDailyLimit} 次", "${bot.proactiveDailyLimit}/d")
                        textSize = 14.5f
                        typeface = fontSemibold
                        gravity = Gravity.CENTER
                        setTextColor(p.textPrimary)
                        setPadding(dp(10f), 0, dp(10f), 0)
                    }
                    val plusBtn = TextView(context).apply {
                        text = "+"
                        textSize = 18f
                        typeface = fontSemibold
                        gravity = Gravity.CENTER
                        setTextColor(if (bot.proactiveDailyLimit >= 12) p.textMuted else p.textPrimary)
                        background = roundedBg(p.bgSurface, dpF(9f))
                        contentDescription = L("增加每日主动消息次数", "Increase daily proactive limit")
                        isEnabled = bot.proactiveDailyLimit < 12
                        setOnClickListener {
                            AppStore.updateBotProactiveConfig(bot.id, dailyLimit = (bot.proactiveDailyLimit + 1).coerceAtMost(12))
                        }
                    }
                    stepper.addView(minusBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)))
                    stepper.addView(countLabel, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    stepper.addView(plusBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)))
                    limitRow.addView(stepper, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    masterCard.addView(limitRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

                    // Row 3: Content Scope (clean 2-way segmented control: Smart vs Important)
                    masterCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                    val styleRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(56f)
                        setPadding(dp(16f), dp(8f), dp(14f), dp(8f))
                    }
                    styleRow.addView(
                        TextView(context).apply {
                            text = L("内容范围", "Content")
                            textSize = 15f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                        },
                        LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                    )
                    val segTrack = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
                        background = roundedBg(p.segmentedTrackBg, dpF(MiloRadius.SEGMENTED_TRACK))
                    }
                    listOf(BotProactiveMode.SMART, BotProactiveMode.IMPORTANT_ONLY).forEach { m ->
                        val active = bot.proactiveMode == m
                        segTrack.addView(
                            TextView(context).apply {
                                text = m.localizedLabel()
                                textSize = 13.5f
                                typeface = if (active) fontSemibold else fontRegular
                                gravity = Gravity.CENTER
                                setTextColor(if (active) p.textPrimary else p.textSecondary)
                                setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
                                background = if (active) roundedBg(p.segmentedActiveBg, dpF(MiloRadius.SM)) else null
                                contentDescription = L("切换主动消息为${m.localizedLabel()}", "Switch proactive content to ${m.localizedLabel()}")
                                setOnClickListener {
                                    AppStore.updateBotProactiveConfig(bot.id, mode = m)
                                }
                            },
                            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36f)),
                        )
                    }
                    styleRow.addView(segTrack, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    masterCard.addView(styleRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

                    // Row 4: Quiet Hours (single compact tappable row opening clean bottom sheet)
                    masterCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                    val quietDisplay = if (bot.proactiveQuietHours.equals("OFF", ignoreCase = true)) {
                        L("关闭", "Off")
                    } else {
                        bot.proactiveQuietHours.replace("-", "–")
                    }
                    addNavRow(
                        card = masterCard,
                        icon = AppIcon.CLOCK,
                        title = L("免打扰", "Quiet Hours"),
                        valueLabel = quietDisplay,
                        valueSizeSp = 14f,
                    ) {
                        BotSheets.showProactiveQuietHoursSheet(context, bot.proactiveQuietHours) { chosen ->
                            AppStore.updateBotProactiveConfig(bot.id, quietHours = chosen)
                        }
                    }
                }
                detailCol.addView(
                    masterCard,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(8f)
                    },
                )

                if (isProactiveOn && mutedPrimaryConv != null) {
                    val muteWarnCard = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14f), dp(10f), dp(12f), dp(10f))
                        background = roundedBg(p.warningSoft, dpF(MiloRadius.LG), dp(0.75f).coerceAtLeast(1), p.warning)
                    }
                    muteWarnCard.addView(
                        ImageView(context).apply {
                            setImageDrawable(AppIconDrawable(AppIcon.LOCK, p.warning, dpF(1.8f)))
                            contentDescription = L("对话已开启免打扰", "Conversation is muted")
                        },
                        LinearLayout.LayoutParams(dp(18f), dp(18f)).apply {
                            marginEnd = dp(10f)
                        },
                    )
                    muteWarnCard.addView(
                        TextView(context).apply {
                            text = L(
                                "当前对话已开启免打扰，主动消息不会弹通知或红点",
                                "Chat is muted — proactive messages won't trigger alerts or badges",
                            )
                            textSize = 13f
                            typeface = fontRegular
                            setTextColor(p.textPrimary)
                        },
                        LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = dp(10f)
                        },
                    )
                    muteWarnCard.addView(
                        TextView(context).apply {
                            text = L("恢复提醒", "Unmute")
                            textSize = 13f
                            typeface = fontSemibold
                            gravity = Gravity.CENTER
                            minimumHeight = dp(44f)
                            setTextColor(p.warning)
                            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                            background = roundedBg(p.bgSurface, dpF(MiloRadius.SM), dp(0.75f).coerceAtLeast(1), p.warning)
                            contentDescription = L("恢复消息提醒并解除免打扰", "Restore notifications and unmute chat")
                            setOnClickListener {
                                AppStore.toggleBotConversationMuted(mutedPrimaryConv.id)
                                MiloToast.show(context, L("已恢复消息提醒", "Notifications restored"))
                                rebuildDetail(AppStore.botById(bot.id) ?: bot, ProfileSection.SCHEDULE)
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
                    )
                    detailCol.addView(
                        muteWarnCard,
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(10f)
                        },
                    )
                }

                if (isProactiveOn) {
                    // 2. Concise Focus Card (what topics the user actually wants proactively)
                    val focusCard = makeGroupedCard().apply {
                        setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                    }
                    val focusHeader = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    focusHeader.addView(
                        TextView(context).apply {
                            text = L("关注方向（选填）", "Topics to Watch (Optional)")
                            textSize = 14f
                            typeface = fontMedium
                            setTextColor(p.textSecondary)
                        },
                        LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                    )
                    val currentFocusDraft = editingProactiveFocusDraft ?: bot.proactiveFocus
                    val saveFocusBtn = TextView(context).apply {
                        text = L("保存", "Save")
                        textSize = 13.5f
                        typeface = fontSemibold
                        gravity = Gravity.CENTER
                        setTextColor(p.bgSurface)
                        setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
                        background = roundedBg(p.textPrimary, dpF(10f))
                        visibility = if (currentFocusDraft.trim() != bot.proactiveFocus.trim()) View.VISIBLE else View.GONE
                        contentDescription = L("保存主动消息关注方向", "Save proactive focus topics")
                    }
                    focusHeader.addView(saveFocusBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(32f)))
                    focusCard.addView(
                        focusHeader,
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(8f)
                        },
                    )
                    val focusEdit = EditText(context).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            isAutoHandwritingEnabled = false
                        }
                        setText(currentFocusDraft)
                        setSelection(text?.length ?: 0)
                        hint = L("例如：仓库进展、AI 开源动态、未收尾待办…（留空自动判断）", "e.g. repo progress, AI news, open tasks…")
                        textSize = 14.5f
                        typeface = fontRegular
                        setTextColor(p.textPrimary)
                        setHintTextColor(p.textMuted)
                        minLines = 2
                        maxLines = 4
                        gravity = Gravity.TOP or Gravity.START
                        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                        background = roundedBg(p.bgElevated, dpF(12f), dp(0.5f).coerceAtLeast(1), p.border)
                        addTextChangedListener(
                            object : TextWatcher {
                                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                                override fun afterTextChanged(s: Editable?) {
                                    val txt = s?.toString().orEmpty()
                                    editingProactiveFocusDraft = txt
                                    saveFocusBtn.visibility = if (txt.trim() != bot.proactiveFocus.trim()) View.VISIBLE else View.GONE
                                }
                            },
                        )
                    }
                    saveFocusBtn.setOnClickListener {
                        val toSave = focusEdit.text?.toString().orEmpty().trim()
                        editingProactiveFocusDraft = toSave
                        hideIme()
                        focusEdit.clearFocus()
                        AppStore.updateBotProactiveConfig(bot.id, focus = toSave)
                        MiloToast.show(context, L("已保存关注方向", "Saved focus topics"))
                    }
                    focusCard.addView(focusEdit, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                    detailCol.addView(
                        focusCard,
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(12f)
                        },
                    )

                    // 3. Clean Preview Trigger Button
                    detailCol.addView(
                        TextView(context).apply {
                            text = L("立即试发一条", "Send a Preview Now")
                            textSize = 15f
                            typeface = fontSemibold
                            gravity = Gravity.CENTER
                            minimumHeight = dp(46f)
                            setTextColor(p.bgSurface)
                            background = roundedBg(p.textPrimary, dpF(14f))
                            contentDescription = L("立即试发一条主动消息", "Send a proactive preview message now")
                            setOnClickListener {
                                AppStore.triggerBotProactivePulse(bot.id)
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)).apply {
                            topMargin = dp(12f)
                        },
                    )
                }

                // 4. Collapsed Advanced Card (Scout Model Sheet + Scheduled Reports)
                val scoutSummary = bot.proactiveScoutModel.ifBlank { L("自动轻量", "Auto Fast") }
                val cronEnabled = !bot.cronLabel.isNullOrBlank()
                val cronSummary = if (cronEnabled) localizeCronPreset(bot.cronLabel!!) else L("定时关", "Schedule off")
                val advCard = makeGroupedCard()
                val advToggleRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(52f)
                    setPadding(dp(16f), dp(12f), dp(14f), dp(12f))
                    contentDescription = L("展开或收起高级选项", "Toggle advanced options")
                    setOnClickListener {
                        isProactiveAdvancedExpanded = !isProactiveAdvancedExpanded
                        rebuildDetail(bot, ProfileSection.SCHEDULE)
                    }
                }
                advToggleRow.addView(
                    TextView(context).apply {
                        text = L("高级选项", "Advanced")
                        textSize = 15f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
                )
                advToggleRow.addView(
                    TextView(context).apply {
                        text = if (isProactiveOn) "$scoutSummary · $cronSummary" else cronSummary
                        textSize = 13.5f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                        gravity = Gravity.END
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(dp(10f), 0, dp(6f), 0)
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                advToggleRow.addView(
                    ImageView(context).apply {
                        setImageDrawable(
                            AppIconDrawable(
                                if (isProactiveAdvancedExpanded) AppIcon.CHEVRON_DOWN else AppIcon.CHEVRON_RIGHT,
                                p.textMuted,
                                dpF(1.85f),
                            ),
                        )
                    },
                    LinearLayout.LayoutParams(dp(15f), dp(15f)),
                )
                advCard.addView(advToggleRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

                if (isProactiveAdvancedExpanded) {
                    if (isProactiveOn) {
                        advCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                        addNavRow(
                            card = advCard,
                            icon = AppIcon.SPARKLE,
                            title = L("后台侦察模型", "Scout Model"),
                            valueLabel = scoutSummary,
                            valueSizeSp = 13.5f,
                        ) {
                            BotSheets.showProactiveScoutModelSheet(context, bot) { scoutProv, scoutMdl, scoutEff, scoutPerm, scoutFast ->
                                AppStore.updateBotProactiveConfig(
                                    bot.id,
                                    scoutProvider = scoutProv,
                                    scoutModel = scoutMdl,
                                    scoutEffort = scoutEff,
                                    scoutPermission = scoutPerm,
                                    scoutFastMode = scoutFast,
                                )
                            }
                        }
                    }
                    advCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                    addSwitchRow(
                        card = advCard,
                        title = L("固定定时汇报", "Scheduled Reports"),
                        checked = cronEnabled,
                        minHeightDp = 52f,
                    ) {
                        val nextCron = if (cronEnabled) "" else "每天 18:00 日终总结"
                        AppStore.updateBotProfileConfig(bot.id, cronLabel = nextCron)
                        MiloToast.show(
                            context,
                            if (nextCron.isEmpty()) L("已关闭定时汇报", "Scheduled reports disabled")
                            else L("已开启：${localizeCronPreset(nextCron)}", "Enabled: ${localizeCronPreset(nextCron)}"),
                        )
                    }
                    if (cronEnabled) {
                        advCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                        addNavRow(
                            card = advCard,
                            icon = AppIcon.CLOCK,
                            title = L("推送频率", "Schedule"),
                            valueLabel = localizeCronPreset(bot.cronLabel!!),
                            valueSizeSp = 13.5f,
                        ) {
                            BotSheets.showCronPresetSheet(context, bot.cronLabel) { preset ->
                                AppStore.updateBotProfileConfig(bot.id, cronLabel = preset)
                            }
                        }
                    }
                }
                detailCol.addView(
                    advCard,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(12f)
                    },
                )
            }

            ProfileSection.CHAT_HISTORY -> {
                rebuildChatHistoryDetail(bot = bot, groupConv = null)
            }

            ProfileSection.GROUP_MODE -> {
                val conv = AppStore.botConversations.firstOrNull { it.id == currentGroupConvId && it.kind == BotConvKind.GROUP }
                if (conv != null) {
                    rebuildGroupModeDetail(conv)
                }
            }
        }
    }

    private fun rebuildChatHistoryDetail(bot: BotContact?, groupConv: BotConversation?) {
        val p = AppStore.palette
        detailCol.removeAllViews()

        val searchBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44f)
            setPadding(dp(12f), dp(4f), dp(8f), dp(4f))
            background = roundedBg(p.bgSurface, dpF(14f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
        }
        searchBox.addView(
            ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(8f) }
                setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textMuted, dpF(1.85f)))
            },
        )
        val clearBtn = ImageView(context).apply {
            setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
            setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textMuted, dpF(1.85f)))
            contentDescription = L("清空搜索", "Clear search")
            visibility = if (historyQuery.isNotEmpty()) View.VISIBLE else View.GONE
        }
        var resultsLimit = 80
        lateinit var renderResults: () -> Unit

        val searchInput = EditText(context).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                isAutoHandwritingEnabled = false
            }
            if (historyQuery.isNotEmpty()) setText(historyQuery)
            setSelection(text?.length ?: 0)
            hint = L("搜索聊天记录…", "Search chat history…")
            textSize = 15f
            typeface = fontRegular
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(0, dp(6f), dp(4f), dp(6f))
            setOnEditorActionListener { v, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    hideIme()
                    v.clearFocus()
                    true
                } else {
                    false
                }
            }
            addTextChangedListener(
                object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) {
                        val next = s?.toString().orEmpty()
                        if (next != historyQuery) {
                            historyQuery = next
                            resultsLimit = 80
                            clearBtn.visibility = if (next.isNotEmpty()) View.VISIBLE else View.GONE
                            renderResults()
                        }
                    }
                },
            )
        }
        clearBtn.setOnClickListener {
            searchInput.setText("")
        }
        searchBox.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        searchBox.addView(clearBtn, LinearLayout.LayoutParams(dp(28f), dp(28f)))
        detailCol.addView(
            searchBox,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )

        val filterScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val filterRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        filterScroll.addView(filterRow, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        detailCol.addView(
            filterScroll,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12f)
            },
        )

        val botIdRef = bot?.id
        val groupIdRef = groupConv?.id
        var multiDirect = false
        var botScopeOptions: List<BotHistoryScopeOption> = emptyList()

        fun refreshScopeState(): BotConversation? {
            val liveGroup = groupIdRef?.let { gid ->
                AppStore.botConversations.firstOrNull { it.id == gid && it.kind == BotConvKind.GROUP }
            }
            if (botIdRef != null) {
                val botConvs = AppStore.conversationsForBot(botIdRef)
                val botDirectConvs = botConvs.filter { it.kind != BotConvKind.GROUP }
                val botGroupConvs = botConvs.filter { it.kind == BotConvKind.GROUP }
                multiDirect = botDirectConvs.size > 1
                botScopeOptions = buildList {
                    botDirectConvs.forEach { dConv ->
                        val prefix = if (multiDirect) "${AppStore.conversationDisplayName(dConv)} · " else ""
                        add(
                            BotHistoryScopeOption(
                                key = "MAIN:${dConv.id}",
                                label = L("$prefix# 主聊", "$prefix# Main Chat"),
                                convId = dConv.id,
                                bucketId = null,
                                onlyMainBucket = true,
                            ),
                        )
                        dConv.sideChats.forEach { side ->
                            add(
                                BotHistoryScopeOption(
                                    key = "SIDE:${dConv.id}:${side.id}",
                                    label = "$prefix# ${side.title}",
                                    convId = dConv.id,
                                    bucketId = side.id,
                                    onlyMainBucket = false,
                                ),
                            )
                        }
                    }
                    botGroupConvs.forEach { gConv ->
                        add(
                            BotHistoryScopeOption(
                                key = "GROUP:${gConv.id}",
                                label = L("群聊 · ${AppStore.conversationDisplayName(gConv)}", "Group · ${AppStore.conversationDisplayName(gConv)}"),
                                convId = gConv.id,
                                bucketId = null,
                                onlyMainBucket = false,
                            ),
                        )
                    }
                }
                if (historyBotScopeKey != null && botScopeOptions.none { it.key == historyBotScopeKey }) {
                    historyBotScopeKey = null
                }
            } else {
                multiDirect = false
                botScopeOptions = emptyList()
            }
            if (liveGroup != null && historyTopicId != null && liveGroup.topics.none { it.id == historyTopicId }) {
                historyTopicId = null
            }
            return liveGroup
        }

        val initialGroup = refreshScopeState()
        val initialShowScopeBar = (initialGroup != null && initialGroup.topics.size > 1) || (botIdRef != null && botScopeOptions.isNotEmpty())
        val topicScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            visibility = if (initialShowScopeBar) View.VISIBLE else View.GONE
        }
        val topicRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topicScroll.addView(topicRow, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        detailCol.addView(
            topicScroll,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f)
            },
        )

        val resultsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        detailCol.addView(
            resultsContainer,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12f)
            },
        )

        fun buildHistoryChip(label: String, selected: Boolean, onTap: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                textSize = 13.5f
                typeface = if (selected) fontMedium else fontRegular
                setTextColor(if (selected) p.bgSurface else p.textSecondary)
                setPadding(dp(13f), dp(6f), dp(13f), dp(6f))
                background = if (selected) {
                    roundedBg(p.textPrimary, dpF(16f))
                } else {
                    roundedBg(p.bgSurface, dpF(16f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                }
                setOnClickListener {
                    onTap()
                }
            }

        fun rebuildFilterChips() {
            filterRow.removeAllViews()
            BotHistoryFilter.entries.forEachIndexed { idx, f ->
                filterRow.addView(
                    buildHistoryChip(f.label, f == historyFilter) {
                        if (historyFilter != f) {
                            historyFilter = f
                            resultsLimit = 80
                            rebuildFilterChips()
                            renderResults()
                        }
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) marginStart = dp(8f)
                    },
                )
            }
        }

        fun rebuildTopicChips() {
            val liveGroup = refreshScopeState()
            val showScopeBar = (liveGroup != null && liveGroup.topics.size > 1) || (botIdRef != null && botScopeOptions.isNotEmpty())
            topicScroll.visibility = if (showScopeBar) View.VISIBLE else View.GONE
            topicRow.removeAllViews()
            if (!showScopeBar) return
            if (liveGroup != null) {
                topicRow.addView(
                    buildHistoryChip(L("全部话题", "All Topics"), historyTopicId == null) {
                        if (historyTopicId != null) {
                            historyTopicId = null
                            resultsLimit = 80
                            rebuildTopicChips()
                            renderResults()
                        }
                    },
                )
                liveGroup.topics.forEach { t ->
                    topicRow.addView(
                        buildHistoryChip("# ${t.title}", historyTopicId == t.id) {
                            if (historyTopicId != t.id) {
                                historyTopicId = t.id
                                resultsLimit = 80
                                rebuildTopicChips()
                                renderResults()
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            marginStart = dp(8f)
                        },
                    )
                }
            } else {
                topicRow.addView(
                    buildHistoryChip(L("全部会话", "All Sessions"), historyBotScopeKey == null) {
                        if (historyBotScopeKey != null) {
                            historyBotScopeKey = null
                            resultsLimit = 80
                            rebuildTopicChips()
                            renderResults()
                        }
                    },
                )
                botScopeOptions.forEach { opt ->
                    topicRow.addView(
                        buildHistoryChip(opt.label, historyBotScopeKey == opt.key) {
                            if (historyBotScopeKey != opt.key) {
                                historyBotScopeKey = opt.key
                                resultsLimit = 80
                                rebuildTopicChips()
                                renderResults()
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            marginStart = dp(8f)
                        },
                    )
                }
            }
        }

        renderResults = {
            val liveGroup = refreshScopeState()
            resultsContainer.removeAllViews()
            val activeBotScope = botScopeOptions.firstOrNull { it.key == historyBotScopeKey }
            val items = when {
                liveGroup != null -> AppStore.queryGroupChatHistory(
                    conversationId = liveGroup.id,
                    query = historyQuery,
                    filter = historyFilter,
                    topicId = historyTopicId,
                )
                botIdRef != null -> AppStore.queryBotChatHistory(
                    botId = botIdRef,
                    query = historyQuery,
                    filter = historyFilter,
                    scopeConversationId = activeBotScope?.convId,
                    scopeBucketId = activeBotScope?.bucketId,
                    onlyMainBucket = activeBotScope?.onlyMainBucket ?: false,
                )
                else -> emptyList()
            }

            val trimmedQ = historyQuery.trim()
            val hasFilterActive = trimmedQ.isNotEmpty() ||
                historyFilter != BotHistoryFilter.ALL ||
                historyTopicId != null ||
                historyBotScopeKey != null
            resultsContainer.addView(
                TextView(context).apply {
                    text = if (trimmedQ.isNotEmpty()) {
                        L("找到 ${items.size} 条相关记录", "Found ${items.size} matching messages")
                    } else {
                        L("共 ${items.size} 条记录", "${items.size} messages total")
                    }
                    textSize = 13f
                    typeface = fontSemibold
                    setTextColor(p.textMuted)
                    setPadding(dp(6f), dp(2f), dp(6f), dp(8f))
                },
            )

            if (items.isEmpty()) {
                val emptyCard = makeGroupedCard()
                val emptyCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(20f), dp(30f), dp(20f), dp(30f))
                }
                emptyCol.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { bottomMargin = dp(10f) }
                        setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textMuted, dpF(1.75f)))
                    },
                )
                emptyCol.addView(
                    TextView(context).apply {
                        text = if (hasFilterActive) L("暂无匹配的聊天记录", "No matching chat history") else L("暂无聊天记录", "No chat history yet")
                        textSize = 14.5f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                )
                emptyCard.addView(emptyCol)
                resultsContainer.addView(emptyCard)
            } else {
                val visibleItems = items.take(resultsLimit)
                val listCard = makeGroupedCard()
                visibleItems.forEachIndexed { idx, entry ->
                    if (idx > 0) {
                        listCard.addView(makeDivider(context, p.border, startMarginDp = 64f))
                    }
                    listCard.addView(
                        buildChatHistoryRow(
                            item = entry,
                            query = trimmedQ,
                            showConvContext = if (liveGroup != null) liveGroup.topics.size > 1 else true,
                            isInGroupView = liveGroup != null,
                            hasMultipleDirectConvs = multiDirect,
                        ),
                    )
                }
                if (items.size > visibleItems.size) {
                    listCard.addView(makeDivider(context, p.border))
                    listCard.addView(
                        TextView(context).apply {
                            text = L("显示更多 (${items.size - visibleItems.size} 条)", "Show more (${items.size - visibleItems.size})")
                            textSize = 14f
                            typeface = fontMedium
                            gravity = Gravity.CENTER
                            setTextColor(p.accent)
                            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                            setOnClickListener {
                                resultsLimit += 80
                                renderResults()
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                    )
                }
                resultsContainer.addView(listCard)
            }
        }

        liveHistoryRefresh = {
            rebuildTopicChips()
            renderResults()
        }
        rebuildFilterChips()
        rebuildTopicChips()
        renderResults()
    }

    private fun buildChatHistoryRow(
        item: BotChatHistoryItem,
        query: String,
        showConvContext: Boolean,
        isInGroupView: Boolean,
        hasMultipleDirectConvs: Boolean = false,
    ): View {
        val p = AppStore.palette
        val displaySender = if (item.bubble.isFromUser) L("我", "Me") else MiloL10n.localize(item.senderName)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            contentDescription = L("定位到 ${item.senderName} 的消息", "Jump to $displaySender's message")
            setOnClickListener {
                hideIme()
                onOpenConversationAtMessage(item.conversationId, item.bubble.id, item.topicId)
            }
        }

        val avatarView: View = if (item.bubble.isFromUser || item.speakerBot == null) {
            TextView(context).apply {
                text = L("我", "Me")
                textSize = 14f
                typeface = fontSemibold
                gravity = Gravity.CENTER
                setTextColor(p.bgSurface)
                background = roundedBg(p.textPrimary, dpF(10f))
            }
        } else {
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                setImageDrawable(BotAvatarDrawable(item.speakerBot.avatarStyle, item.speakerBot.avatarColor, dpF(10f)))
            }
        }
        row.addView(avatarView, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginEnd = dp(12f) })

        val bodyCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val topLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val mainChatLabel = L("主聊", "Main")
        val contextSuffix = when {
            !showConvContext -> ""
            isInGroupView && !item.topicTitle.isNullOrBlank() -> " · #${item.topicTitle}"
            !isInGroupView && item.isGroupConversation && !item.topicTitle.isNullOrBlank() ->
                " · ${item.conversationTitle} · #${item.topicTitle}"
            !isInGroupView && item.isGroupConversation ->
                " · ${item.conversationTitle}"
            !isInGroupView && hasMultipleDirectConvs ->
                " · ${item.conversationTitle} · #${item.topicTitle ?: mainChatLabel}"
            !isInGroupView ->
                " · #${item.topicTitle ?: mainChatLabel}"
            else -> " · ${item.conversationTitle}"
        }
        topLine.addView(
            TextView(context).apply {
                text = "$displaySender$contextSuffix"
                textSize = 13.5f
                typeface = fontMedium
                setTextColor(p.textSecondary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            },
        )
        topLine.addView(
            TextView(context).apply {
                text = MiloL10n.localize(BotTimeFormat.separatorLabel(item.bubble.createdAtMs))
                textSize = 12f
                typeface = fontRegular
                setTextColor(p.textMuted)
                maxLines = 1
            },
        )
        bodyCol.addView(topLine, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        if (item.previewText.isNotBlank()) {
            bodyCol.addView(
                TextView(context).apply {
                    text = highlightHistoryQuery(MiloL10n.localize(item.previewText), query, p.accent)
                    textSize = 14.5f
                    typeface = fontRegular
                    setTextColor(p.textPrimary)
                    setLineSpacing(dpF(3f), 1f)
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4f)
                },
            )
        }

        val visualAtts = item.bubble.attachments.filter { AttachmentMediaPreview.isVisualMedia(it) }
        if (visualAtts.isNotEmpty()) {
            val thumbRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val thumbSize = dp(54f)
            val thumbRadius = dpF(8f)
            visualAtts.take(3).forEachIndexed { idx, att ->
                val thumbCard = FrameLayout(context).apply {
                    background = roundedBg(p.bgElevated, thumbRadius, dp(0.5f).coerceAtLeast(1), p.borderStrong)
                    contentDescription = L("查看 ${att.name}", "View ${att.name}")
                    setOnClickListener {
                        hideIme()
                        AttachmentMediaPreview.showFullScreenViewer(context, visualAtts, idx)
                    }
                }
                val thumbImg = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, thumbRadius)
                        }
                    }
                }
                AttachmentMediaPreview.bindThumbnail(thumbImg, att, thumbSize * 2, thumbSize * 2)
                thumbCard.addView(thumbImg, FrameLayout.LayoutParams(thumbSize, thumbSize))
                thumbRow.addView(
                    thumbCard,
                    LinearLayout.LayoutParams(thumbSize, thumbSize).apply {
                        if (idx > 0) marginStart = dp(6f)
                    },
                )
            }
            bodyCol.addView(
                thumbRow,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                },
            )
        }

        val fileAtts = item.bubble.attachments.filter { it.kind == AttachmentKind.FILE }
        val extraSummary = when {
            fileAtts.isNotEmpty() -> fileAtts.joinToString(L("、", ", ")) { L("[文件] ${it.name}", "[File] ${it.name}") }
            item.bubble.runDiffCard != null && !item.previewText.startsWith("[代码变更]") && !item.previewText.startsWith("[Code Changes]") ->
                L("[代码变更] ${item.bubble.runDiffCard.summary}", "[Code Changes] ${MiloL10n.localize(item.bubble.runDiffCard.summary)}")
            else -> ""
        }
        if (extraSummary.isNotEmpty()) {
            bodyCol.addView(
                TextView(context).apply {
                    text = highlightHistoryQuery(extraSummary, query, p.accent)
                    textSize = 12.5f
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                    setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                    background = roundedBg(p.bgElevated, dpF(8f))
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                },
            )
        }

        row.addView(bodyCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun highlightHistoryQuery(text: String, query: String, accentColor: Int): CharSequence {
        if (query.isEmpty()) return text
        val sp = SpannableString(text)
        var start = 0
        while (true) {
            val idx = text.indexOf(query, start, ignoreCase = true)
            if (idx < 0) break
            val end = idx + query.length
            sp.setSpan(ForegroundColorSpan(accentColor), idx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(StyleSpan(Typeface.BOLD), idx, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            start = end
        }
        return sp
    }

    private fun makeGroupedCard(): LinearLayout {
        val p = AppStore.palette
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(p.bgSurface, dpF(18f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
            clipToOutline = true
        }
    }

    private fun wrapWithFrostedVeil(
        contentView: View,
        revealed: Boolean,
        animateUnveil: Boolean,
        collapsedHeightDp: Float,
        pillIcon: AppIcon,
        pillText: String,
        onReveal: () -> Unit,
    ): FrameLayout {
        val p = AppStore.palette
        val radiusPx = dpF(18f)
        val container = FrameLayout(context).apply {
            background = roundedBg(p.bgSurface, radiusPx, dp(0.5f).coerceAtLeast(1), p.borderStrong)
            clipToOutline = true
        }

        val maxCollapsePx = dp(collapsedHeightDp)
        val contentHost = if (!revealed) {
            MaxHeightFrameLayout(context, maxCollapsePx).apply {
                minimumHeight = dp(92f)
                addView(
                    contentView,
                    FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
            }
        } else {
            FrameLayout(context).apply {
                addView(
                    contentView,
                    FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
            }
        }
        container.addView(
            contentHost,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )

        if (!revealed) {
            applyBlurEffectIfSupported(contentView, dpF(20f))
            contentView.alpha = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.34f else 0f

            val veilOverlay = buildVeilOverlay(
                drawLegacySilhouettes = Build.VERSION.SDK_INT < Build.VERSION_CODES.S,
                pillIcon = pillIcon,
                pillText = pillText,
                showPill = true,
            ).apply {
                isClickable = true
                isFocusable = true
                applyPressFeedback(p, cornerRadiusDp = 18f)
                setOnClickListener {
                    onReveal()
                }
            }
            container.addView(
                veilOverlay,
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
            )
            return container
        }

        if (animateUnveil) {
            // Keep revealed text 100% sharp (never step low-radius blur across readable text);
            // smoothly dissolve the frosted glass veil overlay to reveal crisp content cleanly.
            applyBlurEffectIfSupported(contentView, 0f)
            contentView.alpha = 0.62f

            val veilOverlay = buildVeilOverlay(
                drawLegacySilhouettes = Build.VERSION.SDK_INT < Build.VERSION_CODES.S,
                pillIcon = pillIcon,
                pillText = pillText,
                showPill = false,
            ).apply {
                isClickable = false
                isFocusable = false
            }
            container.addView(
                veilOverlay,
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
            )

            activeUnveilSpring?.stop()
            val spring = ChoreographerSpringAnimator(
                stiffness = 440f,
                dampingRatio = 0.96f,
                onUpdate = { pos ->
                    val frac = (pos / 1000f).coerceIn(0f, 1f)
                    veilOverlay.alpha = frac
                    contentView.alpha = 1f - 0.38f * frac
                },
                onSettle = {
                    veilOverlay.visibility = View.GONE
                    contentView.alpha = 1f
                    applyBlurEffectIfSupported(contentView, 0f)
                },
            )
            activeUnveilSpring = spring
            spring.animateTo(1000f, 0f)
        } else {
            applyBlurEffectIfSupported(contentView, 0f)
            contentView.alpha = 1f
        }
        return container
    }

    private fun applyBlurEffectIfSupported(target: View, radiusPx: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            target.setRenderEffect(
                if (radiusPx > 0.6f) {
                    RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                } else {
                    null
                },
            )
        }
    }

    private fun buildVeilOverlay(
        drawLegacySilhouettes: Boolean,
        pillIcon: AppIcon,
        pillText: String,
        showPill: Boolean,
    ): FrameLayout {
        val p = AppStore.palette
        val overlay = FrameLayout(context)
        overlay.addView(
            FrostedVeilBackdropView(context, p.isDark, drawLegacySilhouettes),
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        if (showPill) {
            val pill = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(14f), dp(8f), dp(16f), dp(8f))
                background = roundedBg(
                    p.bgSurface,
                    dpF(20f),
                    dp(0.75f).coerceAtLeast(1),
                    p.borderStrong,
                )
                applySoftShadow(this, 4f)
            }
            pill.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).apply {
                        marginEnd = dp(6f)
                    }
                    setImageDrawable(AppIconDrawable(pillIcon, p.textPrimary, dpF(1.85f)))
                },
            )
            pill.addView(
                TextView(context).apply {
                    text = pillText
                    textSize = 14f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                },
            )
            overlay.addView(
                pill,
                FrameLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                ),
            )
        }
        return overlay
    }

    private fun addSectionLabel(parent: LinearLayout, label: String, topDp: Float = 20f) {
        parent.addView(
            TextView(context).apply {
                text = label
                textSize = 13f
                typeface = fontSemibold
                setTextColor(AppStore.palette.textMuted)
                setPadding(dp(6f), dp(topDp), dp(6f), dp(8f))
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }

    private fun addNavRow(
        card: LinearLayout,
        icon: AppIcon,
        title: String,
        valueLabel: String? = null,
        valueSizeSp: Float = 14.5f,
        onClick: () -> Unit,
    ) {
        val p = AppStore.palette
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52f)
            setPadding(dp(16f), dp(13f), dp(14f), dp(13f))
            applyPressFeedback(p)
            setOnClickListener {
                onClick()
            }
        }
        val iconTile = FrameLayout(context).apply {
            background = roundedBg(p.bgElevated, dpF(8.5f), dp(0.5f).coerceAtLeast(1), p.border)
            addView(
                ImageView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
                    setImageDrawable(AppIconDrawable(icon, p.textPrimary, dpF(1.8f)))
                },
            )
        }
        row.addView(iconTile, LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(10f) })
        row.addView(
            TextView(context).apply {
                text = title
                textSize = 15.5f
                typeface = fontRegular
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (!valueLabel.isNullOrBlank()) {
            row.addView(
                TextView(context).apply {
                    text = valueLabel
                    textSize = valueSizeSp
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    maxLines = 1
                    maxWidth = dp(185f)
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(8f), 0, dp(4f), 0)
                },
            )
        }
        row.addView(
            ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f))
                setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.9f)))
            },
        )
        card.addView(row)
    }

    private fun addInlineSessionRow(
        card: LinearLayout,
        title: String,
        isCurrent: Boolean,
        badgeText: String? = null,
        onTap: () -> Unit,
        trailingActions: (LinearLayout.() -> Unit)? = null,
    ) {
        val p = AppStore.palette
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52f)
            setPadding(dp(16f), dp(10f), dp(12f), dp(10f))
            applyPressFeedback(p)
            setOnClickListener {
                onTap()
            }
        }
        row.addView(
            TextView(context).apply {
                text = title
                textSize = 15f
                typeface = if (isCurrent) fontSemibold else fontRegular
                setTextColor(if (isCurrent) p.accent else p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
        )
        if (!badgeText.isNullOrBlank()) {
            row.addView(
                TextView(context).apply {
                    text = badgeText
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.textMuted)
                    setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
                    background = roundedBg(p.bgElevated, dpF(6f))
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = if (trailingActions != null) dp(6f) else dp(4f)
                },
            )
        }
        trailingActions?.invoke(row)
        card.addView(row)
    }

    private fun addSideChatSessionRow(
        card: LinearLayout,
        conv: BotConversation,
        side: BotSideChat,
        title: String,
        isCurrent: Boolean,
        onTap: () -> Unit,
    ) {
        val p = AppStore.palette
        addInlineSessionRow(
            card = card,
            title = title,
            isCurrent = isCurrent,
            onTap = onTap,
            trailingActions = {
                addView(
                    ImageView(context).apply {
                        setPadding(dp(13f), dp(13f), dp(13f), dp(13f))
                        contentDescription = L("重命名旁聊", "Rename side chat")
                        setImageDrawable(AppIconDrawable(AppIcon.EDIT, p.textSecondary, dpF(1.75f)))
                        applyPressFeedback(p, isCircle = true)
                        setOnClickListener {
                            MonochromeDialog.showTextInput(
                                context = context,
                                title = L("重命名旁聊", "Rename Side Chat"),
                                fieldLabel = L("旁聊名称", "Side Chat Name"),
                                initialText = side.title,
                                hintText = L("输入旁聊名称", "Enter side chat name"),
                            ) { nextTitle ->
                                AppStore.renameBotSideChat(conv.id, side.id, nextTitle)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(dp(44f), dp(44f)),
                )
                addView(
                    ImageView(context).apply {
                        setPadding(dp(13f), dp(13f), dp(13f), dp(13f))
                        contentDescription = L("删除旁聊", "Delete side chat")
                        setImageDrawable(AppIconDrawable(AppIcon.TRASH, p.danger, dpF(1.75f)))
                        applyPressFeedback(p, isCircle = true)
                        setOnClickListener {
                            HapticsEngine.destructiveWarning(it)
                            MonochromeDialog.showConfirmDestructive(
                                context = context,
                                title = L("删除旁聊", "Delete Side Chat"),
                                message = L(
                                    "确定删除旁聊「# ${side.title}」及其中消息吗？",
                                    "Delete side chat \"# ${side.title}\" and its messages?",
                                ),
                                confirmLabel = L("删除", "Delete"),
                            ) {
                                AppStore.deleteBotSideChat(conv.id, side.id)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginStart = dp(8f) },
                )
            },
        )
    }

    private fun addSelectionRow(
        card: LinearLayout,
        title: String,
        selected: Boolean,
        subtitle: String? = null,
        leadingView: View? = null,
        leadingSizeDp: Float = 32f,
        onClick: () -> Unit,
    ) {
        val p = AppStore.palette
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54f)
            setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
            applyPressFeedback(p)
            setOnClickListener {
                onClick()
            }
        }
        if (leadingView != null) {
            val sz = dp(leadingSizeDp)
            row.addView(leadingView, LinearLayout.LayoutParams(sz, sz).apply { marginEnd = dp(12f) })
        }
        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(
            TextView(context).apply {
                text = title
                textSize = 15.5f
                typeface = if (selected) fontSemibold else fontRegular
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
        )
        if (!subtitle.isNullOrBlank()) {
            textCol.addView(
                TextView(context).apply {
                    text = subtitle
                    textSize = 13.5f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2f)
                },
            )
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (selected) {
            row.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(8f) }
                    setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.accent, dpF(2.15f)))
                },
            )
        }
        card.addView(row)
    }

    private fun addSwitchRow(
        card: LinearLayout,
        title: String,
        checked: Boolean,
        leadingView: View? = null,
        leadingSizeDp: Float = 38f,
        leadingMarginEndDp: Float = 12f,
        minHeightDp: Float = 54f,
        onToggle: () -> Unit,
    ) {
        val p = AppStore.palette
        val switchView = MiloSwitchView(context).apply {
            applyPalette(p)
            setChecked(checked, animate = false)
            isClickable = false
            isFocusable = false
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(minHeightDp)
            setPadding(dp(16f), dp(11f), dp(16f), dp(11f))
            applyPressFeedback(p)
            setOnClickListener {
                switchView.setChecked(!switchView.isChecked, animate = true)
                onToggle()
            }
        }
        if (leadingView != null) {
            val sz = dp(leadingSizeDp)
            row.addView(leadingView, LinearLayout.LayoutParams(sz, sz).apply { marginEnd = dp(leadingMarginEndDp) })
        }
        row.addView(
            TextView(context).apply {
                text = title
                textSize = 15.5f
                typeface = fontRegular
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        row.addView(
            switchView,
            LinearLayout.LayoutParams(dp(44f), dp(26f)).apply { marginStart = dp(12f) },
        )
        card.addView(row)
    }

    private fun hideIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopHeroAvatarAnim()
        heroPokeClearRunnable?.let { removeCallbacks(it) }
        heroPokeClearRunnable = null
        sectionSpring.stop()
        activeUnveilSpring?.stop()
        activeUnveilSpring = null
        releaseSectionLayers()
    }
}

private class MaxHeightFrameLayout(
    context: Context,
    private val maxHeightPx: Int,
) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val size = MeasureSpec.getSize(heightMeasureSpec)
        val capped = if (maxHeightPx > 0 && (mode == MeasureSpec.UNSPECIFIED || size > maxHeightPx)) {
            MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
        } else {
            heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, capped)
    }
}

private class FrostedVeilBackdropView(
    context: Context,
    private val isDark: Boolean,
    private val drawSilhouettes: Boolean,
) : View(context) {

    private val frostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = if (isDark) 0x2EFFFFFF else 0x1D0D0D0D
        maskFilter = BlurMaskFilter(context.dpF(6f), BlurMaskFilter.Blur.NORMAL)
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dpF(0.75f)
        color = if (isDark) 0x26FFFFFF else 0x1F000000
    }
    private val rect = RectF()
    private val radiusPx = context.dpF(18f)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        frostPaint.shader = LinearGradient(
            0f,
            0f,
            wf * 0.25f,
            hf,
            if (isDark) {
                intArrayOf(0xEB1A1A1A.toInt(), 0xDB171717.toInt(), 0xEA1F1F1F.toInt())
            } else {
                intArrayOf(0xECFFFFFF.toInt(), 0xDAF3F3F3.toInt(), 0xE8F9F9F9.toInt())
            },
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        glossPaint.shader = LinearGradient(
            0f,
            0f,
            wf,
            hf * 0.55f,
            if (isDark) 0x16FFFFFF else 0x6BFFFFFF,
            0x00FFFFFF,
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radiusPx, radiusPx, frostPaint)

        if (drawSilhouettes) {
            val left = context.dpF(16f)
            val barH = context.dpF(9f)
            var y = context.dpF(18f)
            var row = 0
            while (y + barH < h - context.dpF(14f)) {
                val frac = when (row % 4) {
                    0 -> 0.52f
                    1 -> 0.86f
                    2 -> 0.74f
                    else -> 0.62f
                }
                rect.set(left, y, left + (w - left * 2f) * frac, y + barH)
                canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, bandPaint)
                y += context.dpF(20f)
                row++
            }
        }

        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radiusPx, radiusPx, glossPaint)
        val half = rimPaint.strokeWidth * 0.5f
        rect.set(half, half, w - half, h - half)
        canvas.drawRoundRect(rect, radiusPx, radiusPx, rimPaint)
    }
}

private fun isCronFieldToken(tok: String): Boolean =
    tok.isNotEmpty() && tok.all { it in '0'..'9' || it == '*' || it == '/' || it == '-' || it == ',' }

private fun isFiveFieldCron(expr: String): Boolean {
    val parts = expr.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return parts.size == 5 && parts.all(::isCronFieldToken)
}

private fun humanizeFiveFieldCron(expr: String, isEnglish: Boolean): String {
    val parts = expr.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (parts.size != 5 || !parts.all(::isCronFieldToken)) return expr.trim()
    val (minF, hourF, domF, monF, dowF) = parts

    if (minF.startsWith("*/") && hourF == "*" && domF == "*" && monF == "*" && dowF == "*") {
        val n = minF.removePrefix("*/").toIntOrNull()
        if (n != null && n > 0) return if (isEnglish) "Every ${n}m" else "每 $n 分钟"
    }
    val minVal = minF.toIntOrNull()
    if (hourF.startsWith("*/") && domF == "*" && monF == "*" && dowF == "*") {
        val n = hourF.removePrefix("*/").toIntOrNull()
        if (n != null && n > 0) {
            return if (minVal != null && minVal in 1..59) {
                val mm = minVal.toString().padStart(2, '0')
                if (isEnglish) "Every ${n}h (:$mm)" else "每 $n 小时 (:$mm)"
            } else {
                if (isEnglish) "Every ${n}h" else "每 $n 小时"
            }
        }
    }
    if (hourF == "*" && domF == "*" && monF == "*" && dowF == "*") {
        return when {
            minVal == 0 -> if (isEnglish) "Hourly" else "每小时整点"
            minVal != null && minVal in 1..59 -> {
                val mm = minVal.toString().padStart(2, '0')
                if (isEnglish) "Hourly (:$mm)" else "每小时 :$mm"
            }
            else -> if (isEnglish) "Hourly" else "每小时"
        }
    }
    val hourVal = hourF.toIntOrNull()
    if (minVal != null && hourVal != null && minVal in 0..59 && hourVal in 0..23) {
        val hm = "${hourVal.toString().padStart(2, '0')}:${minVal.toString().padStart(2, '0')}"
        if (domF == "*" && monF == "*") {
            if (dowF == "*") return if (isEnglish) "Daily $hm" else "每天 $hm"
            if (dowF == "1-5") return if (isEnglish) "Weekdays $hm" else "工作日 $hm"
            if (dowF in setOf("0,6", "6,0", "6,7", "7,6", "6-7")) {
                return if (isEnglish) "Weekends $hm" else "周末 $hm"
            }
            val dowNamesZh = mapOf(0 to "日", 7 to "日", 1 to "一", 2 to "二", 3 to "三", 4 to "四", 5 to "五", 6 to "六")
            val dowNamesEn = mapOf(0 to "Sun", 7 to "Sun", 1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat")
            val nums = dowF.split(",").mapNotNull { it.trim().toIntOrNull() }
            if (nums.isNotEmpty() && nums.size == dowF.split(",").size) {
                if (isEnglish) {
                    val joined = nums.mapNotNull { dowNamesEn[it] }.joinToString("/")
                    if (joined.isNotEmpty()) return "$joined $hm"
                } else {
                    val joined = nums.mapNotNull { dowNamesZh[it] }.joinToString("、")
                    if (joined.isNotEmpty()) return "每周$joined $hm"
                }
            }
        }
        val domVal = domF.toIntOrNull()
        if (domVal != null && domVal in 1..31 && dowF == "*") {
            if (monF == "*") return if (isEnglish) "Monthly Day $domVal $hm" else "每月 $domVal 日 $hm"
            val monVal = monF.toIntOrNull()
            if (monVal != null && monVal in 1..12) {
                return if (isEnglish) "Yearly $monVal/$domVal $hm" else "每年 $monVal 月 $domVal 日 $hm"
            }
        }
        return if (isEnglish) "Scheduled $hm" else "定时 $hm"
    }
    return if (isEnglish) "Scheduled" else "定时计划"
}

internal fun formatCronLabelForDisplay(raw: String, isEnglish: Boolean): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (isFiveFieldCron(trimmed)) return humanizeFiveFieldCron(trimmed, isEnglish)
    for (sep in listOf(" · ", "·", " - ", " — ")) {
        val idx = trimmed.indexOf(sep)
        if (idx > 0) {
            val left = trimmed.substring(0, idx).trim()
            val right = trimmed.substring(idx + sep.length).trim()
            if (isFiveFieldCron(left)) {
                val human = humanizeFiveFieldCron(left, isEnglish)
                return if (right.isEmpty()) human else "$human · ${if (isEnglish) MiloL10n.localize(right) else right}"
            }
        }
    }
    val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.size > 5) {
        val prefix = tokens.take(5).joinToString(" ")
        if (isFiveFieldCron(prefix)) {
            val rest = tokens.drop(5).joinToString(" ").trimStart('·', '-', '—', ' ')
            val human = humanizeFiveFieldCron(prefix, isEnglish)
            return if (rest.isEmpty()) human else "$human · ${if (isEnglish) MiloL10n.localize(rest) else rest}"
        }
    }
    if (!isEnglish) return trimmed
    return when (trimmed) {
        "每天 09:30 晨间简报" -> "Daily 09:30 Morning Briefing"
        "每天 18:00 日终总结" -> "Daily 18:00 Daily Summary"
        "每 4 小时健康巡检" -> "Every 4h Health Check"
        "工作日 09:30 晨间拆解" -> "Weekdays 09:30 Morning Plan"
        else -> MiloL10n.localize(trimmed)
    }
}
