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
import com.nexusai.app.core.LiquidGlassFrameLayout
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.applyLiquidGlass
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

    private enum class ProfileSection(val title: String) {
        OVERVIEW("联系人资料"),
        SOUL("这个助手要帮你做什么？"),
        MODEL_CONFIG("模型与权限"),
        MEMORIES("长期记忆"),
        SCHEDULE("定时汇报"),
        CHAT_HISTORY("聊天记录"),
        GROUP_MODE("讨论模式"),
    }

    private var currentBotId: String = ""
    private var currentGroupConvId: String = ""
    private var currentFormMode: BotOverlayForm? = null
    private var lastFormDarkMode: Boolean? = null
    private var lastBoundDarkMode: Boolean? = null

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
                1f / 60f
            } else {
                ((frameTimeNanos - heroAnimLastNanos) / 1_000_000_000.0).toFloat().coerceIn(0.004f, 0.06f)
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
        stiffness = 460f,
        dampingRatio = 0.98f,
        onUpdate = { pos -> applySectionDepth((pos / 1000f).coerceIn(0f, 1f)) },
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
        setPadding(dp(14f), dp(10f), dp(14f), dp(6f))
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
            HapticsEngine.selectionTick(it)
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
            floatingTopBar.setPadding(dp(14f), topPx + dp(10f), dp(14f), dp(6f))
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
        BotOverlayForm.CREATE_BOT -> "创建助手"
        BotOverlayForm.CREATE_GROUP -> "创建群聊"
        null -> if (currentGroupConvId.isNotEmpty()) "群聊资料" else ProfileSection.OVERVIEW.title
    }

    fun resetToOverview() {
        hideIme()
        isPredictiveBackActive = false
        isEditingMemoryMd = false
        editingMemoryDraft = null
        editingSoulDraft = null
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
            currentBotId = botId
            resetToOverview()
        }
        val prevOverviewY = if (botChanged) 0 else overviewScroll.scrollY
        val prevDetailY = if (botChanged) 0 else detailScroll.scrollY

        currentBotId = botId
        currentGroupConvId = ""
        currentFormMode = null
        val p = AppStore.palette
        val themeChanged = lastBoundDarkMode != p.isDark
        lastBoundDarkMode = p.isDark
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
            currentGroupConvId = conversationId
            resetToOverview()
        }
        val prevOverviewY = if (groupChanged) 0 else overviewScroll.scrollY
        val prevDetailY = if (groupChanged) 0 else detailScroll.scrollY

        currentGroupConvId = conversationId
        currentBotId = ""
        currentFormMode = null
        val p = AppStore.palette
        val themeChanged = lastBoundDarkMode != p.isDark
        lastBoundDarkMode = p.isDark
        setBackgroundColor(p.bgPrimary)
        overviewScroll.setBackgroundColor(p.bgPrimary)
        detailScroll.setBackgroundColor(p.bgPrimary)
        topScrim.baseColor = p.bgPrimary
        sectionEdgeShadow.isDark = p.isDark
        backBtn.applyLiquidGlass(p.isDark, dpF(20f), elevationDp = 6f)
        backIcon.setImageDrawable(AppIconDrawable(AppIcon.BACK, p.textPrimary, dpF(2.0f)))
        topTitleView.text = if (currentSection == ProfileSection.OVERVIEW) "群聊资料" else currentSection.title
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
        val formChanged = currentFormMode != BotOverlayForm.CREATE_BOT || currentBotId.isNotEmpty() || currentGroupConvId.isNotEmpty()
        val themeChanged = lastFormDarkMode != p.isDark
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
        topTitleView.text = "创建助手"
        topTitleView.setTextColor(p.textPrimary)

        if (formChanged || themeChanged) {
            lastFormDarkMode = p.isDark
            rebuildCreateBotForm()
        }
    }

    fun bindCreateGroup() {
        val p = AppStore.palette
        val formChanged = currentFormMode != BotOverlayForm.CREATE_GROUP || currentBotId.isNotEmpty() || currentGroupConvId.isNotEmpty()
        val themeChanged = lastFormDarkMode != p.isDark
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
        topTitleView.text = "创建群聊"
        topTitleView.setTextColor(p.textPrimary)

        if (formChanged || themeChanged) {
            lastFormDarkMode = p.isDark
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
            background = roundedBg(p.bgSurface, dpF(20f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
            applySoftShadow(this, 2f)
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
            text = "戳戳头像互动"
            textSize = 11.5f
            typeface = fontRegular
            setTextColor(p.textMuted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        idRow.addView(
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                setImageDrawable(heroDr)
                contentDescription = "点按戳一戳 ${bot.name} 表演动作，长按更换形象"
                setOnClickListener { v ->
                    HapticsEngine.reactionPopPulse(v)
                    val act = heroDr.playRandomFunAction()
                    startHeroAvatarAnim()
                    pokeActionHint.text = "「${act.labelZh}」 · 再戳换一个"
                    pokeActionHint.setTextColor(p.accent)
                    heroPokeClearRunnable?.let { removeCallbacks(it) }
                    val clearTask = Runnable {
                        pokeActionHint.text = "戳戳头像互动"
                        pokeActionHint.setTextColor(p.textMuted)
                    }
                    heroPokeClearRunnable = clearTask
                    postDelayed(clearTask, 2200L)
                }
                setOnLongClickListener { v ->
                    HapticsEngine.selectionTick(v)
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
                HapticsEngine.selectionTick(it)
                MonochromeDialog.showTextInput(
                    context = context,
                    title = "修改助手名称",
                    fieldLabel = "助手名称",
                    initialText = bot.name,
                    hintText = "输入助手名称",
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
                    text = "总控"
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
            pokeActionHint,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        avatarSubRow.addView(
            TextView(context).apply {
                text = "换形象"
                textSize = 11.5f
                typeface = fontMedium
                setTextColor(p.textSecondary)
                setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
                background = roundedBg(p.bgElevated, dpF(10f), dp(0.5f).coerceAtLeast(1), p.border)
                contentDescription = "更换助手头像与颜色"
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    BotSheets.showAvatarPickerSheet(context, bot.avatarStyle, bot.avatarColor) { style, color ->
                        AppStore.updateBotAvatar(bot.id, style, color)
                    }
                }
            },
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
                text = "发消息"
                textSize = 15f
                typeface = fontMedium
                gravity = Gravity.CENTER
                minimumHeight = dp(44f)
                setTextColor(p.bgSurface)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.textPrimary, dpF(13f))
                setOnClickListener {
                    HapticsEngine.confirmAction(it)
                    AppStore.openBotMainOrSideChat(bot.id, sideChatId = null, fromProfile = true)
                }
            },
            LinearLayout.LayoutParams(0, dp(44f), 1f).apply { marginEnd = dp(8f) },
        )
        ctaRow.addView(
            TextView(context).apply {
                text = "新建旁聊"
                textSize = 15f
                typeface = fontMedium
                gravity = Gravity.CENTER
                minimumHeight = dp(44f)
                setTextColor(p.textPrimary)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = roundedBg(p.bgElevated, dpF(13f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                setOnClickListener {
                    HapticsEngine.confirmAction(it)
                    val existingSideCount = AppStore.botConversations
                        .firstOrNull { c -> c.kind != BotConvKind.GROUP && c.botId == bot.id }
                        ?.sideChats
                        ?.size ?: 0
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = "新建旁聊",
                        fieldLabel = "旁聊名称",
                        initialText = "旁聊 #${existingSideCount + 1}",
                        hintText = "输入旁聊名称（不计入主聊记忆）",
                        confirmLabel = "创建",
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
        addSectionLabel(overviewCol, "这个助手要帮你做什么？")
        val hasSoul = bot.soulPrompt.isNotBlank()
        if (!hasSoul) {
            val soulCard = makeGroupedCard()
            val soulRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(15f), dp(14f), dp(15f))
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    openSubSection(ProfileSection.SOUL)
                }
            }
            soulRow.addView(
                TextView(context).apply {
                    text = "点击定义这个助手的角色、职责与做事原则（SOUL.md）…"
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
                        text = "收起"
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(p.textSecondary)
                        setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
                        background = roundedBg(p.bgElevated, dpF(9f))
                        setOnClickListener {
                            HapticsEngine.selectionTick(it)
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
                        text = "编辑职责"
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                        setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
                        background = roundedBg(p.accentSoft, dpF(9f))
                        setOnClickListener {
                            HapticsEngine.selectionTick(it)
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
                    pillText = "轻触显示职责内容",
                    onReveal = {
                        isSoulRevealed = true
                        animateSoulUnveilOnce = true
                        rebuildOverview(bot)
                    },
                ),
            )
        }

        // 3. Streamlined Assistant Settings Card (Avatar, Model & Permission, Auto MEMORY.md, Schedule)
        addSectionLabel(overviewCol, "助手配置")
        val configCard = makeGroupedCard()
        addNavRow(
            card = configCard,
            icon = AppIcon.BOT,
            title = "助手头像",
        ) {
            BotSheets.showAvatarPickerSheet(context, bot.avatarStyle, bot.avatarColor) { style, color ->
                AppStore.updateBotAvatar(bot.id, style, color)
            }
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.SPARKLE,
            title = "模型与权限",
        ) {
            openSubSection(ProfileSection.MODEL_CONFIG)
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.CHAT,
            title = "回复节奏",
            valueLabel = bot.replyRhythm.label,
            valueSizeSp = 13.5f,
        ) {
            val next = if (bot.replyRhythm == BotReplyRhythm.EFFICIENT) {
                BotReplyRhythm.NATURAL
            } else {
                BotReplyRhythm.EFFICIENT
            }
            if (AppStore.setBotReplyRhythm(bot.id, next)) {
                MiloToast.show(context, "已切换为「${next.label}」· ${next.hint.take(18)}…")
            }
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.FILE,
            title = "长期记忆",
        ) {
            openSubSection(ProfileSection.MEMORIES)
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.CLOCK,
            title = "定时汇报",
        ) {
            openSubSection(ProfileSection.SCHEDULE)
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.FOLDER,
            title = "工作区目录",
            valueLabel = bot.workspacePath,
            valueSizeSp = 13.5f,
        ) {
            BotSheets.showWorkspacePickerSheet(context, bot)
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addSwitchRow(
            card = configCard,
            title = "星标助手",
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
            MiloToast.show(context, if (nextStar) "已设为星标助手" else "已取消星标")
        }
        configCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = configCard,
            icon = AppIcon.SEARCH,
            title = "查看聊天记录",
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
                text = "会话列表 ($sessionCount)"
                textSize = 13f
                typeface = fontSemibold
                setTextColor(p.textMuted)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        sessionHeaderRow.addView(
            TextView(context).apply {
                text = "+ 新建旁聊"
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.accent)
                setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                background = roundedBg(p.accentSoft, dpF(8f))
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = "新建旁聊",
                        fieldLabel = "旁聊名称",
                        initialText = "旁聊 #${primarySideChats.size + 1}",
                        hintText = "输入旁聊名称（不计入主聊记忆）",
                        confirmLabel = "创建",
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
            title = "# 主聊",
            isCurrent = isMainCurrent,
            badgeText = "长期记忆",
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
                title = "# $convLabel · 主聊",
                isCurrent = extraConv.activeSideChatId == null,
                badgeText = extraConv.lastTime,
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
            addSectionLabel(overviewCol, "参与群聊 (${groupConvs.size})")
            val groupsCard = makeGroupedCard()
            groupConvs.forEachIndexed { idx, grp ->
                if (idx > 0) {
                    groupsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
                }
                addNavRow(
                    card = groupsCard,
                    icon = AppIcon.USERS,
                    title = AppStore.conversationDisplayName(grp),
                    valueLabel = if (grp.topics.isNotEmpty()) "${grp.topics.size} 个话题" else grp.lastTime,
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
                text = "清空聊天记录"
                textSize = 15.5f
                typeface = fontMedium
                gravity = Gravity.CENTER
                minimumHeight = dp(52f)
                setTextColor(if (canDelete) p.textPrimary else p.danger)
                setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
                setOnClickListener {
                    HapticsEngine.destructiveWarning(it)
                    MonochromeDialog.showConfirmDestructive(
                        context = context,
                        title = "清空聊天记录",
                        message = "确定清空与「${bot.name}」的全部聊天记录吗？长期记忆（MEMORY.md）将完整保留，不会被清除。",
                        confirmLabel = "清空",
                    ) {
                        AppStore.clearBotChatHistory(bot.id)
                        MiloToast.show(context, "已清空聊天记录（长期记忆已保留）")
                    }
                }
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        if (canDelete) {
            actionsCard.addView(makeDivider(context, p.border))
            actionsCard.addView(
                TextView(context).apply {
                    text = "删除助手"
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
                            title = "删除助手",
                            message = "确定删除「${bot.name}」及其单聊对话吗？群聊中的该成员也会被移除。",
                            confirmLabel = "删除",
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
        addSectionLabel(overviewCol, "群成员 (${members.size})", topDp = 6f)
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
                            HapticsEngine.selectionTick(it)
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
                                text = "管理"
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
                            HapticsEngine.selectionTick(it)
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
        addSectionLabel(overviewCol, "群聊设置")
        val settingsCard = makeGroupedCard()
        addNavRow(
            card = settingsCard,
            icon = AppIcon.EDIT,
            title = "群聊名称",
            valueLabel = AppStore.conversationDisplayName(conv),
        ) {
            MonochromeDialog.showTextInput(
                context = context,
                title = "修改群聊名称",
                fieldLabel = "群聊名称",
                initialText = AppStore.conversationDisplayName(conv),
                hintText = "输入群聊名称",
            ) { nextName ->
                AppStore.renameBotConversation(conv.id, nextName)
            }
        }
        settingsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = settingsCard,
            icon = AppIcon.SPARKLE,
            title = "讨论模式",
            valueLabel = conv.discussionMode.label,
        ) {
            openSubSection(ProfileSection.GROUP_MODE)
        }
        settingsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addNavRow(
            card = settingsCard,
            icon = AppIcon.SEARCH,
            title = "查看聊天记录",
        ) {
            openSubSection(ProfileSection.CHAT_HISTORY)
        }
        settingsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addSwitchRow(
            card = settingsCard,
            title = "置顶群聊",
            checked = conv.isPinned,
        ) {
            AppStore.toggleBotConversationPinned(conv.id)
        }
        settingsCard.addView(makeDivider(context, p.border, startMarginDp = 56f))
        addSwitchRow(
            card = settingsCard,
            title = "消息免打扰",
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
                text = "群话题 (${conv.topics.size})"
                textSize = 13f
                typeface = fontSemibold
                setTextColor(p.textMuted)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        topicHeaderRow.addView(
            TextView(context).apply {
                text = "+ 新建话题"
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.accent)
                setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                background = roundedBg(p.accentSoft, dpF(8f))
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = "新建群话题",
                        fieldLabel = "话题名称",
                        initialText = "话题 #${conv.topics.size + 1}",
                        hintText = "输入话题名称",
                        confirmLabel = "创建",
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
                    text = "暂无群话题"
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
                        HapticsEngine.selectionTick(it)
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
                            HapticsEngine.selectionTick(it)
                            MonochromeDialog.showTextInput(
                                context = context,
                                title = "重命名话题",
                                fieldLabel = "话题名称",
                                initialText = topic.title,
                                hintText = "输入话题名称",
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
                                    title = "删除群话题",
                                    message = "确定删除话题「# ${topic.title}」及其中消息吗？",
                                    confirmLabel = "删除",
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
                text = "清空聊天记录"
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
                        title = "清空聊天记录",
                        message = "确定清空「${AppStore.conversationDisplayName(conv)}」所有话题的全部聊天记录吗？各成员的长期记忆（MEMORY.md）将完整保留，不会被清除。",
                        confirmLabel = "清空",
                    ) {
                        AppStore.clearGroupChatHistory(conv.id)
                        MiloToast.show(context, "已清空群聊全部话题记录（长期记忆已保留）")
                    }
                }
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        dangerCard.addView(makeDivider(context, p.border))
        dangerCard.addView(
            TextView(context).apply {
                text = "解散群聊"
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
                        title = "解散群聊",
                        message = "确定解散「${AppStore.conversationDisplayName(conv)}」并删除所有话题记录吗？",
                        confirmLabel = "解散",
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
        addSectionLabel(detailCol, "选择多 Bot 协同规则", topDp = 6f)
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
            text = "更换头像 · ${createBotAvatarStyle.label}"
            textSize = 13f
            typeface = fontMedium
            setTextColor(p.accent)
        }
        val openAvatarPicker = { v: View ->
            HapticsEngine.selectionTick(v)
            BotSheets.showAvatarPickerSheet(context, createBotAvatarStyle, createBotAvatarColor) { style, color ->
                createBotAvatarStyle = style
                createBotAvatarColor = color
                avatarPreview.setImageDrawable(BotAvatarDrawable(style, color, dpF(18f)))
                avatarHintLabel.text = "更换头像 · ${style.label}"
            }
        }
        avatarPreview.setOnClickListener { openAvatarPicker(it) }
        avatarHintLabel.setOnClickListener { openAvatarPicker(it) }

        val nameInput = EditText(context).apply {
            if (createBotName.isNotEmpty()) setText(createBotName)
            hint = "助手名称（留空自动命名）"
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
        addSectionLabel(overviewCol, "这个助手要帮你做什么？")
        val soulCard = makeGroupedCard().apply {
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        }
        soulCard.addView(
            EditText(context).apply {
                if (createBotSoul.isNotEmpty()) setText(createBotSoul)
                hint = "描述这个助手的身份、职责分工与做事原则（SOUL.md）…"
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
        addSectionLabel(overviewCol, "角色类型")
        val roleTrack = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
            background = roundedBg(p.segmentedTrackBg, dpF(14f))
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
                            HapticsEngine.selectionTick(it)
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
        addSectionLabel(overviewCol, "模型与权限")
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
        addSectionLabel(overviewCol, "记忆与定时")
        val prefsCard = makeGroupedCard()
        val presetsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        fun rebuildPrefsCard() {
            prefsCard.removeAllViews()
            addSwitchRow(
                card = prefsCard,
                title = "对话中自动更新 MEMORY.md",
                checked = createBotAutoMemory,
            ) {
                createBotAutoMemory = !createBotAutoMemory
                rebuildPrefsCard()
            }
            prefsCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
            addSwitchRow(
                card = prefsCard,
                title = "定时汇报",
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
                        title = preset,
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
                text = "创建助手"
                textSize = 15.5f
                typeface = fontSemibold
                gravity = Gravity.CENTER
                minimumHeight = dp(48f)
                setTextColor(p.bgSurface)
                background = roundedBg(p.textPrimary, dpF(15f))
                setOnClickListener {
                    HapticsEngine.confirmAction(it)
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
                    MiloToast.show(context, "已创建「${created.name}」")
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
        addSectionLabel(overviewCol, "群聊名称", topDp = 6f)
        val titleCard = makeGroupedCard().apply {
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
        }
        titleCard.addView(
            EditText(context).apply {
                if (createGroupTitle.isNotEmpty()) setText(createGroupTitle)
                hint = "输入群聊名称（留空自动生成）"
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
            if (createGroupMemberQuery.isNotEmpty()) setText(createGroupMemberQuery)
            hint = "搜索联系人…"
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
            memberHeaderLabel.text = "群成员 (${createGroupSelectedIds.size})"
            toggleAllBtn.text = if (createGroupSelectedIds.size >= allBots.size && allBots.isNotEmpty()) "清空" else "全选"
            submitBtn.text = "创建群聊 (${createGroupSelectedIds.size})"

            membersListHost.removeAllViews()
            if (filtered.isEmpty()) {
                membersListHost.addView(
                    TextView(context).apply {
                        text = "未找到匹配的联系人"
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
                        HapticsEngine.selectionTick(it)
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
            HapticsEngine.selectionTick(it)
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
        addSectionLabel(overviewCol, "讨论模式")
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
                MiloToast.show(context, "请至少选择 $minMembers 位助手")
                return@setOnClickListener
            }
            HapticsEngine.confirmAction(it)
            hideIme()
            val grp = AppStore.createBotGroup(
                title = createGroupTitle,
                memberBotIds = createGroupSelectedIds.toList(),
                mode = createGroupMode,
            )
            MiloToast.show(context, "已创建「${grp.title}」")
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
                addSectionLabel(detailCol, "角色与职责定义 (SOUL.md)", topDp = 6f)
                val editorCard = makeGroupedCard().apply {
                    setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                }
                val initialSoul = editingSoulDraft ?: bot.soulPrompt
                editingSoulDraft = initialSoul
                val soulInput = EditText(context).apply {
                    setText(initialSoul)
                    setSelection(text?.length ?: 0)
                    hint = "描述这个助手是谁、要帮你解决什么问题、遵循哪些原则…"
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
                        text = "保存"
                        textSize = 15.5f
                        typeface = fontMedium
                        gravity = Gravity.CENTER
                        minimumHeight = dp(46f)
                        setTextColor(p.bgSurface)
                        background = roundedBg(p.textPrimary, dpF(14f))
                        setOnClickListener {
                            HapticsEngine.confirmAction(it)
                            AppStore.updateBotSoulPrompt(bot.id, editingSoulDraft.orEmpty())
                            editingSoulDraft = null
                            MiloToast.show(context, "已保存助手职责")
                            popSubSectionIfNeeded()
                        }
                    },
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)).apply {
                        topMargin = dp(16f)
                    },
                )
            }

            ProfileSection.MODEL_CONFIG -> {
                addSectionLabel(detailCol, "模型、推理与权限", topDp = 6f)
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
                addSectionLabel(detailCol, "自动同步", topDp = 6f)
                val autoCard = makeGroupedCard()
                fun bindAutoSwitchRow(checked: Boolean) {
                    autoCard.removeAllViews()
                    addSwitchRow(
                        card = autoCard,
                        title = "对话中自动更新 MEMORY.md",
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
                            "MEMORY.md · 未保存草稿"
                        } else {
                            "MEMORY.md · ${bot.memoryUpdatedAt}"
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
                            text = "收起"
                            textSize = 13.5f
                            typeface = fontMedium
                            setTextColor(p.textSecondary)
                            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                            background = roundedBg(p.bgElevated, dpF(8f))
                            setOnClickListener {
                                HapticsEngine.selectionTick(it)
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
                        text = if (isEditingMemoryMd) "预览" else "编辑"
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                        setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                        background = roundedBg(p.accentSoft, dpF(8f))
                        setOnClickListener {
                            HapticsEngine.selectionTick(it)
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
                        setText(editingMemoryDraft ?: bot.memoryMarkdown)
                        setSelection(text?.length ?: 0)
                        hint = "# MEMORY.md\n\n## 偏好与准则\n- 记录助手长期记忆与协作规则…"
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
                            text = "保存 MEMORY.md"
                            textSize = 15.5f
                            typeface = fontMedium
                            gravity = Gravity.CENTER
                            minimumHeight = dp(46f)
                            setTextColor(p.bgSurface)
                            background = roundedBg(p.textPrimary, dpF(14f))
                            setOnClickListener {
                                HapticsEngine.confirmAction(it)
                                hideIme()
                                isEditingMemoryMd = false
                                isMemoryRevealed = true
                                val toSave = editingMemoryDraft ?: bot.memoryMarkdown
                                editingMemoryDraft = null
                                AppStore.updateBotMemoryMarkdown(bot.id, toSave)
                                MiloToast.show(context, "已保存 MEMORY.md")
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
                            text = "暂无 MEMORY.md 内容，对话后将自动沉淀，或轻触右上角「编辑」手动编写。"
                            textSize = 14.5f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            setLineSpacing(dpF(4f), 1f)
                            setPadding(0, dp(8f), 0, dp(8f))
                            setOnClickListener {
                                HapticsEngine.selectionTick(it)
                                editingMemoryDraft = "# MEMORY.md\n\n## 偏好与准则\n- "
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
                            MiloToast.show(context, "已复制代码")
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
                            pillText = "轻触打开 MEMORY.md",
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
                                text = "保存 MEMORY.md"
                                textSize = 15.5f
                                typeface = fontMedium
                                gravity = Gravity.CENTER
                                minimumHeight = dp(46f)
                                setTextColor(p.bgSurface)
                                background = roundedBg(p.textPrimary, dpF(14f))
                                setOnClickListener {
                                    HapticsEngine.confirmAction(it)
                                    val toSave = editingMemoryDraft ?: bot.memoryMarkdown
                                    editingMemoryDraft = null
                                    AppStore.updateBotMemoryMarkdown(bot.id, toSave)
                                    MiloToast.show(context, "已保存 MEMORY.md")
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
                val isEnabled = !bot.cronLabel.isNullOrBlank()
                addSectionLabel(detailCol, "主动推送", topDp = 6f)
                val toggleCard = makeGroupedCard()
                addSwitchRow(
                    card = toggleCard,
                    title = "定时汇报",
                    checked = isEnabled,
                ) {
                    val nextCron = if (isEnabled) "" else "每天 18:00 日终总结"
                    AppStore.updateBotProfileConfig(bot.id, cronLabel = nextCron)
                    MiloToast.show(context, if (nextCron.isEmpty()) "已关闭定时汇报" else "已开启：$nextCron")
                }
                detailCol.addView(toggleCard)

                if (isEnabled) {
                    addSectionLabel(detailCol, "推送频率")
                    val presets = buildList {
                        add("每天 09:30 晨间简报")
                        add("每天 18:00 日终总结")
                        add("每 4 小时健康巡检")
                        add("工作日 09:30 晨间拆解")
                        val custom = bot.cronLabel?.trim().orEmpty()
                        if (custom.isNotEmpty() && custom !in this) {
                            add(custom)
                        }
                    }
                    val presetsCard = makeGroupedCard()
                    presets.forEachIndexed { idx, preset ->
                        if (idx > 0) {
                            presetsCard.addView(makeDivider(context, p.border, startMarginDp = 16f))
                        }
                        addSelectionRow(
                            card = presetsCard,
                            title = preset,
                            selected = preset == bot.cronLabel,
                        ) {
                            AppStore.updateBotProfileConfig(bot.id, cronLabel = preset)
                        }
                    }
                    detailCol.addView(presetsCard)
                }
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
            contentDescription = "清空搜索"
            visibility = if (historyQuery.isNotEmpty()) View.VISIBLE else View.GONE
        }
        var resultsLimit = 80
        lateinit var renderResults: () -> Unit

        val searchInput = EditText(context).apply {
            if (historyQuery.isNotEmpty()) setText(historyQuery)
            setSelection(text?.length ?: 0)
            hint = "搜索聊天记录…"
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
            HapticsEngine.selectionTick(it)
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
                                label = "$prefix# 主聊",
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
                                label = "群聊 · ${AppStore.conversationDisplayName(gConv)}",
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
                    HapticsEngine.selectionTick(it)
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
                    buildHistoryChip("全部话题", historyTopicId == null) {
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
                    buildHistoryChip("全部会话", historyBotScopeKey == null) {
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
                    text = if (trimmedQ.isNotEmpty()) "找到 ${items.size} 条相关记录" else "共 ${items.size} 条记录"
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
                        text = if (hasFilterActive) "暂无匹配的聊天记录" else "暂无聊天记录"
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
                            text = "显示更多 (${items.size - visibleItems.size} 条)"
                            textSize = 14f
                            typeface = fontMedium
                            gravity = Gravity.CENTER
                            setTextColor(p.accent)
                            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                            setOnClickListener {
                                HapticsEngine.selectionTick(it)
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
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            contentDescription = "定位到 ${item.senderName} 的消息"
            setOnClickListener {
                HapticsEngine.selectionTick(it)
                hideIme()
                onOpenConversationAtMessage(item.conversationId, item.bubble.id, item.topicId)
            }
        }

        val avatarView: View = if (item.bubble.isFromUser || item.speakerBot == null) {
            TextView(context).apply {
                text = "我"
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
        val contextSuffix = when {
            !showConvContext -> ""
            isInGroupView && !item.topicTitle.isNullOrBlank() -> " · #${item.topicTitle}"
            !isInGroupView && item.isGroupConversation && !item.topicTitle.isNullOrBlank() ->
                " · ${item.conversationTitle} · #${item.topicTitle}"
            !isInGroupView && item.isGroupConversation ->
                " · ${item.conversationTitle}"
            !isInGroupView && hasMultipleDirectConvs ->
                " · ${item.conversationTitle} · #${item.topicTitle ?: "主聊"}"
            !isInGroupView ->
                " · #${item.topicTitle ?: "主聊"}"
            else -> " · ${item.conversationTitle}"
        }
        topLine.addView(
            TextView(context).apply {
                text = "${item.senderName}$contextSuffix"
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
                text = BotTimeFormat.separatorLabel(item.bubble.createdAtMs)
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
                    text = highlightHistoryQuery(item.previewText, query, p.accent)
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
                    contentDescription = "查看 ${att.name}"
                    setOnClickListener {
                        HapticsEngine.selectionTick(it)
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
            fileAtts.isNotEmpty() -> fileAtts.joinToString("、") { "[文件] ${it.name}" }
            item.bubble.runDiffCard != null && !item.previewText.startsWith("[代码变更]") ->
                "[代码变更] ${item.bubble.runDiffCard.summary}"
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
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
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
            val startBlurPx = dpF(18f)
            applyBlurEffectIfSupported(contentView, startBlurPx)
            contentView.alpha = 0.42f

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
                    contentView.alpha = 1f - 0.58f * frac
                    applyBlurEffectIfSupported(contentView, startBlurPx * frac)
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
            setOnClickListener {
                HapticsEngine.selectionTick(it)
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
            setOnClickListener {
                HapticsEngine.selectionTick(it)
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
                        setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
                        contentDescription = "重命名旁聊"
                        setImageDrawable(AppIconDrawable(AppIcon.EDIT, p.textSecondary, dpF(1.75f)))
                        setOnClickListener {
                            HapticsEngine.selectionTick(it)
                            MonochromeDialog.showTextInput(
                                context = context,
                                title = "重命名旁聊",
                                fieldLabel = "旁聊名称",
                                initialText = side.title,
                                hintText = "输入旁聊名称",
                            ) { nextTitle ->
                                AppStore.renameBotSideChat(conv.id, side.id, nextTitle)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(dp(30f), dp(30f)),
                )
                addView(
                    ImageView(context).apply {
                        setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
                        contentDescription = "删除旁聊"
                        setImageDrawable(AppIconDrawable(AppIcon.TRASH, p.danger, dpF(1.75f)))
                        setOnClickListener {
                            HapticsEngine.destructiveWarning(it)
                            MonochromeDialog.showConfirmDestructive(
                                context = context,
                                title = "删除旁聊",
                                message = "确定删除旁聊「# ${side.title}」及其中消息吗？",
                                confirmLabel = "删除",
                            ) {
                                AppStore.deleteBotSideChat(conv.id, side.id)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginStart = dp(2f) },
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
            setOnClickListener {
                HapticsEngine.confirmAction(it)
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
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(minHeightDp)
            setPadding(dp(16f), dp(11f), dp(16f), dp(11f))
            setOnClickListener {
                if (AppStore.hapticsEnabled) {
                    if (!checked) HapticsEngine.confirmAction(it) else HapticsEngine.selectionTick(it)
                }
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
        row.addView(buildTogglePill(checked))
        card.addView(row)
    }

    private fun buildTogglePill(checked: Boolean): View {
        val p = AppStore.palette
        val track = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44f), dp(26f)).apply { marginStart = dp(12f) }
            background = roundedBg(
                fillColor = if (checked) p.accent else p.segmentedTrackBg,
                radiusPx = dpF(13f),
            )
        }
        val thumb = View(context).apply {
            background = roundedBg(
                fillColor = if (checked) p.onAccent else p.textMuted,
                radiusPx = dpF(10f),
            )
            translationX = if (checked) dpF(18f) else 0f
        }
        track.addView(
            thumb,
            FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(3f)
            },
        )
        return track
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
        color = if (isDark) 0x2EFFFFFF else 0x1D0F0F12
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
                intArrayOf(0xEB1A1B23.toInt(), 0xDB14151C.toInt(), 0xEA1C1D26.toInt())
            } else {
                intArrayOf(0xECFFFFFF.toInt(), 0xDAEBF0F7.toInt(), 0xE8F6F8FC.toInt())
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
