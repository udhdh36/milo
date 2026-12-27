package com.nexusai.app.ui.chat

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.core.ActivityStatusView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.HostOsLogoDrawable
import com.nexusai.app.core.L
import com.nexusai.app.core.LiquidGlassFrameLayout
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ActivityIndicatorState
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ChatSubPage
import com.nexusai.app.model.ProjectItem
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.DrawerMorphState
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog
import com.nexusai.app.ui.components.QuotaDisplayFormatter
import com.nexusai.app.ui.components.QuotaWindowBarView
import kotlin.math.roundToInt

private sealed class DrawerRow {
    data class NavEntryRow(
        val id: String,
        val icon: AppIcon,
        val title: String,
        val badge: String,
        val activityState: ActivityIndicatorState = ActivityIndicatorState.NONE,
        val isActive: Boolean,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    ) : DrawerRow()

    data class NavDivider(val isDark: Boolean) : DrawerRow()
    data class SectionHeader(
        val title: String,
        val badge: String,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    ) : DrawerRow()
    data class ProjectRow(
        val project: ProjectItem,
        val sessionCount: Int,
        val activityState: ActivityIndicatorState = ActivityIndicatorState.NONE,
        val isActive: Boolean,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    ) : DrawerRow()

    data class SessionRow(
        val session: ChatSession,
        val scopeTag: String?,
        val hasActiveTask: Boolean,
        val activityState: ActivityIndicatorState = ActivityIndicatorState.NONE,
        val timeLabel: String = session.updatedAt,
        val isActive: Boolean,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    ) : DrawerRow()

    data class EmptyHint(
        val text: String,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    ) : DrawerRow()
}

/**
 * ChatGPT-style full-screen frosted sidebar:
 * Airy navigation (项目 · 定时任务) -> 置顶 -> 聊天 over live-blurred backdrop,
 * with bottom floating [新对话] primary pill + [搜索 / 设备 / 用量 / 设置] Liquid Glass capsule.
 */
class SessionDrawerView(
    context: Context,
    private val onSessionPicked: (ChatSession) -> Unit,
    private val onCloseRequested: () -> Unit,
    private val onOpenGlobalSearch: () -> Unit = {},
) : LinearLayout(context) {

    private var rows: List<DrawerRow> = emptyList()
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var lastFooterAlpha: Float = 1f
    private var lastFooterTy: Float = 0f

    private val rootStage = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }

    private val recyclerView = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        clipToPadding = false
        clipChildren = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        itemAnimator = DefaultItemAnimator().apply {
            supportsChangeAnimations = false
            moveDuration = 220L
            addDuration = 180L
            removeDuration = 180L
        }
    }

    private val drawerTopScrimView = TopFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
        maxAlpha = 0.96f
        alpha = 0f
    }

    private val drawerBottomScrimView = BottomFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
        featherHeightDp = 46f
        maxAlpha = 1f
    }

    private val floatingFooterRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val newFreeSessionBtn = object : LinearLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> animate().scaleX(0.95f).scaleY(0.95f).setDuration(80L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
            return super.dispatchTouchEvent(ev)
        }
    }.apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(20f), dp(12f), dp(22f), dp(12f))
        minimumHeight = dp(48f)
    }

    private val floatingUtilityPill = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4f), dp(2f), dp(4f), dp(2f))
        clipChildren = false
        clipToPadding = false
    }
    private val searchTriggerIcon = ImageView(context)
    private val searchTriggerBtn = LiquidGlassFrameLayout(context).apply {
        contentDescription = L("搜索", "Search")
        addView(searchTriggerIcon, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
    }
    private val devicesIcon = ImageView(context)
    private val devicesBtn = LiquidGlassFrameLayout(context).apply {
        contentDescription = L("设备", "Devices")
        addView(devicesIcon, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
    }
    private val usageIcon = ImageView(context)
    private val usageBtn = LiquidGlassFrameLayout(context).apply {
        contentDescription = L("用量", "Usage")
        addView(usageIcon, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
    }
    private val settingsIcon = ImageView(context)
    private val settingsBtn = LiquidGlassFrameLayout(context).apply {
        contentDescription = L("设置", "Settings")
        addView(settingsIcon, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
    }

    private val adapter = DrawerAdapter()
    private val timeTickRunnable = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || !isShown) return
            refresh()
            postDelayed(this, 30_000L)
        }
    }

    private fun updateTimeTickerState() {
        removeCallbacks(timeTickRunnable)
        if (isAttachedToWindow && isShown) {
            postDelayed(timeTickRunnable, 30_000L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateTimeTickerState()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(timeTickRunnable)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateTimeTickerState()
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.TRANSPARENT)
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS

        newFreeSessionBtn.contentDescription = L("新对话", "New Chat")

        newFreeSessionBtn.setOnClickListener {
            AppStore.openOrReuseBlankStandaloneSession()
            onCloseRequested()
        }

        searchTriggerBtn.setOnClickListener {
            onOpenGlobalSearch()
        }
        devicesBtn.setOnClickListener {
            showDevicesPopover(devicesBtn)
        }
        usageBtn.setOnClickListener {
            showUsagePopover(usageBtn)
        }
        settingsBtn.setOnClickListener {
            AppStore.openSettings()
            onCloseRequested()
        }

        listOf(searchTriggerBtn, devicesBtn, usageBtn, settingsBtn).forEach { iconBtn ->
            floatingUtilityPill.addView(iconBtn, LayoutParams(dp(44f), dp(44f)))
        }

        floatingFooterRow.addView(
            newFreeSessionBtn,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(48f)),
        )
        floatingFooterRow.addView(View(context), LayoutParams(0, 1, 1f))
        floatingFooterRow.addView(
            floatingUtilityPill,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(48f)),
        )

        recyclerView.adapter = adapter
        recyclerView.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    syncTopScrimFade()
                }
            },
        )
        rootStage.addView(
            recyclerView,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        rootStage.addView(
            drawerTopScrimView,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(88f), Gravity.TOP),
        )
        rootStage.addView(
            drawerBottomScrimView,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        rootStage.addView(
            floatingFooterRow,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
        )
        rootStage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncBottomScrimAnchor()
        }
        addView(rootStage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        applyInnerLayoutInsets()
        refresh()
    }

    internal fun applyMorphProgress(state: DrawerMorphState) {
        lastFooterAlpha = state.footerAlpha
        lastFooterTy = state.footerTranslationY
        val reduceMotion = !ValueAnimator.areAnimatorsEnabled()
        val bloomScale = if (reduceMotion) 1f else 0.96f + 0.04f * state.footerAlpha
        drawerBottomScrimView.alpha = state.footerAlpha
        floatingFooterRow.alpha = state.footerAlpha
        floatingFooterRow.scaleX = bloomScale
        floatingFooterRow.scaleY = bloomScale
        floatingFooterRow.translationY = state.footerTranslationY
    }

    private fun hideIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    private fun syncTopScrimFade() {
        drawerTopScrimView.visibility = View.VISIBLE
        val scrollOffset = recyclerView.computeVerticalScrollOffset().toFloat()
        val fadeSpan = dpF(24f).coerceAtLeast(1f)
        drawerTopScrimView.alpha = (scrollOffset / fadeSpan).coerceIn(0f, 1f)
    }

    private fun syncBottomScrimAnchor() {
        val h = rootStage.height
        if (h <= 0) return
        val footerH = floatingFooterRow.height.takeIf { it > 0 } ?: dp(48f)
        val anchor = h - bottomInsetPx - dpF(14f) - footerH + dpF(6f)
        drawerBottomScrimView.updateAnchorTop(anchor)
    }

    private fun applyInnerLayoutInsets() {
        val sidePad = dp(20f)

        // Size top fade scrim so status bar stays 100% protected (topSolidPx <= 45% of scrim height)
        // with a silky C² optical feather below it whenever the list scrolls up.
        val topScrimH = maxOf((topInsetPx * 2.3f).roundToInt(), topInsetPx + dp(52f))
        (drawerTopScrimView.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            if (lp.height != topScrimH) {
                lp.height = topScrimH
                drawerTopScrimView.layoutParams = lp
            }
        }
        drawerTopScrimView.topSolidPx = topInsetPx.toFloat()

        val listTopPad = topInsetPx + dp(26f)
        val listBottomPad = bottomInsetPx + dp(94f)
        if (recyclerView.paddingLeft != sidePad ||
            recyclerView.paddingTop != listTopPad ||
            recyclerView.paddingRight != sidePad ||
            recyclerView.paddingBottom != listBottomPad
        ) {
            recyclerView.setPadding(sidePad, listTopPad, sidePad, listBottomPad)
        }

        (floatingFooterRow.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val targetBottom = bottomInsetPx + dp(14f)
            if (lp.bottomMargin != targetBottom || lp.marginStart != sidePad || lp.marginEnd != sidePad) {
                lp.bottomMargin = targetBottom
                lp.marginStart = sidePad
                lp.marginEnd = sidePad
                floatingFooterRow.layoutParams = lp
            }
        }
        syncTopScrimFade()
        syncBottomScrimAnchor()
    }

    fun setSystemInsets(topPx: Int, bottomPx: Int) {
        if (topInsetPx != topPx || bottomInsetPx != bottomPx) {
            topInsetPx = topPx
            bottomInsetPx = bottomPx
            applyInnerLayoutInsets()
        }
    }

    private var lastDrawerChromeSig = Long.MIN_VALUE

    fun refresh() {
        val p = AppStore.palette
        val chromeSig = (if (p.isDark) 1L else 0L) or
            ((if (MiloL10n.isEnglish) 1L else 0L) shl 1) or
            ((p.accent.toLong() and 0xFFFFFFFFL) shl 2) or
            ((p.textPrimary.toLong() and 0xFFFFFFFFL) shl 34)
        if (chromeSig != lastDrawerChromeSig) {
            lastDrawerChromeSig = chromeSig
            setBackgroundColor(Color.TRANSPARENT)
            val frostedBase = if (p.isDark) 0xFF171717.toInt() else 0xFFF9F9F9.toInt()
            drawerTopScrimView.baseColor = frostedBase
            drawerBottomScrimView.baseColor = frostedBase
            drawerBottomScrimView.visibility = View.VISIBLE

            val pillStroke = dp(0.75f).coerceAtLeast(1)
            val glassPillFill = if (p.isDark) 0xE62C2C2C.toInt() else 0xF5FFFFFF.toInt()
            val glassPillRim = if (p.isDark) 0x24FFFFFF else 0x10000000

            newFreeSessionBtn.contentDescription = L("新对话", "New Chat")
            searchTriggerBtn.contentDescription = L("搜索", "Search")
            settingsBtn.contentDescription = L("设置", "Settings")
            usageBtn.contentDescription = L("用量", "Usage")
            devicesBtn.contentDescription = L("设备", "Devices")

            floatingUtilityPill.background = roundedBg(
                fillColor = glassPillFill,
                radiusPx = dpF(24f),
                strokeWidthPx = pillStroke,
                strokeColor = glassPillRim,
            )
            applySoftShadow(floatingUtilityPill, 10f)
            val iconStroke = dpF(1.9f)
            searchTriggerIcon.setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textPrimary, iconStroke))
            devicesIcon.setImageDrawable(AppIconDrawable(AppIcon.DEVICES, p.textPrimary, iconStroke))
            usageIcon.setImageDrawable(AppIconDrawable(AppIcon.USAGE, p.textPrimary, iconStroke))
            settingsIcon.setImageDrawable(AppIconDrawable(AppIcon.SETTINGS, p.textPrimary, iconStroke))

            rebuildActionButtons()
        }
        syncTopScrimFade()
        val bloomScale = if (!ValueAnimator.areAnimatorsEnabled()) 1f else 0.96f + 0.04f * lastFooterAlpha
        drawerBottomScrimView.alpha = lastFooterAlpha
        floatingFooterRow.visibility = View.VISIBLE
        floatingFooterRow.alpha = lastFooterAlpha
        floatingFooterRow.scaleX = bloomScale
        floatingFooterRow.scaleY = bloomScale
        floatingFooterRow.translationY = lastFooterTy

        val oldRows = rows
        val newRows = buildRows()
        val diffResult = DiffUtil.calculateDiff(DrawerDiffCallback(oldRows, newRows), true)
        rows = newRows
        diffResult.dispatchUpdatesTo(adapter)
    }

    private fun rebuildActionButtons() {
        val p = AppStore.palette
        newFreeSessionBtn.removeAllViews()
        newFreeSessionBtn.background = roundedBg(p.accent, dpF(24f))
        applySoftShadow(newFreeSessionBtn, 10f)
        newFreeSessionBtn.addView(
            ImageView(context).apply {
                layoutParams = LayoutParams(dp(17f), dp(17f)).apply { marginEnd = dp(7f) }
                setImageDrawable(AppIconDrawable(AppIcon.NEW_CHAT, p.onAccent, dpF(1.75f)))
            },
        )
        newFreeSessionBtn.addView(
            TextView(context).apply {
                text = L("新对话", "New Chat")
                textSize = 14.5f
                typeface = fontSemibold
                setTextColor(p.onAccent)
            },
        )
    }

    private fun buildRows(): List<DrawerRow> {
        val next = mutableListOf<DrawerRow>()
        val isDark = AppStore.palette.isDark
        val subPage = AppStore.chatSubPage
        val activeDockId = AppStore.activeDockId
        val onChatDock = activeDockId == AppStore.CORE_CHAT_ID
        val curActiveSess = AppStore.activeSession()
        val effectiveActiveSess = AppStore.parentSessionFor(curActiveSess) ?: curActiveSess
        val activeId = effectiveActiveSess.id
        val viewingProjId = AppStore.viewingProjectId
        val activeSessProjId = if (onChatDock && subPage == ChatSubPage.CHAT) effectiveActiveSess.projectId else null
        val activeSessions = AppStore.sessions.filter { !it.isArchived && it.parentSessionId == null }
        val nowMs = System.currentTimeMillis()
        fun makeSessionRow(sess: ChatSession, scopeTag: String?): DrawerRow.SessionRow {
            val isRowActive = onChatDock && subPage == ChatSubPage.CHAT && sess.id == activeId
            val hasTask = AppStore.scheduledTasks.any { it.sessionId == sess.id && it.isEnabled }
            val rawState = AppStore.sessionActivityState(sess)
            val safeState = if (isRowActive && rawState == ActivityIndicatorState.COMPLETED_DOT) {
                ActivityIndicatorState.NONE
            } else {
                rawState
            }
            return DrawerRow.SessionRow(
                session = sess,
                scopeTag = scopeTag,
                hasActiveTask = hasTask,
                activityState = safeState,
                timeLabel = AppStore.displaySessionUpdatedAt(sess, nowMs),
                isActive = isRowActive,
                isDark = isDark,
            )
        }

        next.add(
            DrawerRow.NavEntryRow(
                id = "nav_projects",
                icon = AppIcon.FOLDER,
                title = L("项目", "Projects"),
                badge = "${AppStore.projects.size}",
                activityState = AppStore.allProjectsActivityState(),
                isActive = (onChatDock && subPage == ChatSubPage.PROJECTS_HUB) || activeDockId == "dock_feat_projects",
                isDark = isDark,
            ),
        )
        val enabledTasks = AppStore.scheduledTasks.count { it.isEnabled }
        next.add(
            DrawerRow.NavEntryRow(
                id = "nav_tasks",
                icon = AppIcon.CLOCK,
                title = L("定时任务", "Scheduled Tasks"),
                badge = if (enabledTasks > 0) "$enabledTasks" else "${AppStore.scheduledTasks.size}",
                activityState = ActivityIndicatorState.NONE,
                isActive = (onChatDock && subPage == ChatSubPage.SCHEDULED_TASKS) || activeDockId == "dock_feat_scheduled_tasks",
                isDark = isDark,
            ),
        )
        next.add(DrawerRow.NavDivider(isDark))

        val pinnedProjects = AppStore.projects.filter { it.isPinned }
        val pinnedChats = activeSessions.filter { it.isPinned }
        val pinnedTotal = pinnedProjects.size + pinnedChats.size
        if (pinnedTotal > 0) {
            next.add(DrawerRow.SectionHeader(L("置顶", "Pinned"), "$pinnedTotal", isDark))
            pinnedProjects.forEach { proj ->
                val count = activeSessions.count { it.projectId == proj.id }
                val activePinnedChildShownSeparately =
                    onChatDock && subPage == ChatSubPage.CHAT && activeSessProjId == proj.id && effectiveActiveSess.isPinned
                val isActive = viewingProjId == proj.id ||
                    (activeSessProjId == proj.id && !activePinnedChildShownSeparately) ||
                    activeDockId == "dock_${proj.id}"
                next.add(
                    DrawerRow.ProjectRow(
                        project = proj,
                        sessionCount = count,
                        activityState = AppStore.projectActivityState(proj.id),
                        isActive = isActive,
                        isDark = isDark,
                    ),
                )
            }
            pinnedChats.forEach { sess ->
                val projName = sess.projectId?.let { pid ->
                    AppStore.projects.firstOrNull { it.id == pid }?.name
                }
                next.add(makeSessionRow(sess, projName))
            }
        }

        val unpinnedStandalone = activeSessions.filter { sess ->
            sess.projectId == null && !sess.isPinned &&
                !(sess.messages.isEmpty() && AppStore.scheduledTasks.any { t -> t.sessionId == sess.id }) &&
                (sess.messages.isNotEmpty() || sess.draftText.isNotBlank() ||
                    (sess.title != "新对话" && sess.title != "New Chat" && !sess.title.startsWith("独立会话 #")))
        }
        next.add(DrawerRow.SectionHeader(L("聊天", "Chats"), "${unpinnedStandalone.size}", isDark))
        if (unpinnedStandalone.isEmpty()) {
            next.add(
                DrawerRow.EmptyHint(
                    L("暂无历史对话 · 点击下方「新对话」开始", "No chat history yet · Tap \"New Chat\" below to start"),
                    isDark,
                ),
            )
        } else {
            unpinnedStandalone.forEach { sess ->
                next.add(makeSessionRow(sess, null))
            }
        }
        return next
    }

    private fun showCreateProjectDialog() {
        MonochromeDialog.showCreateProject(context) { name, description ->
            val proj = AppStore.createProject(
                name = name,
                subtitle = description,
                fromProjectsHub = false,
            )
            MiloToast.show(context, L("已创建项目「${proj.name}」", "Created project \"${proj.name}\""))
        }
    }

    private fun openFooterPopover(
        anchorBtn: FrameLayout,
        preferredWidthDp: Float,
        onPopoverDismiss: (() -> Unit)? = null,
        contentBuilder: (dismiss: () -> Unit) -> View,
    ) {
        requestFocus()
        hideIme()
        anchorBtn.animate().cancel()
        val p = AppStore.palette
        val highlightFill = ColorUtils.setAlphaComponent(p.textPrimary, if (p.isDark) 28 else 16)
        val highlight: GradientDrawable = roundedBg(highlightFill, dpF(22f)).apply { alpha = 0 }
        anchorBtn.background = highlight
        AnchoredPopover.show(
            context = context,
            anchorView = anchorBtn,
            preferredWidthDp = preferredWidthDp,
            onProgress = { progress ->
                if (anchorBtn.background === highlight) {
                    highlight.alpha = (progress * 255f).roundToInt().coerceIn(0, 255)
                    val s = 1f - 0.05f * progress
                    anchorBtn.scaleX = s
                    anchorBtn.scaleY = s
                }
            },
            onDismiss = {
                requestFocus()
                if (anchorBtn.background === highlight) {
                    anchorBtn.background = null
                }
                anchorBtn.scaleX = 1f
                anchorBtn.scaleY = 1f
                onPopoverDismiss?.invoke()
            },
            contentBuilder = contentBuilder,
        )
    }

    private fun buildPopoverCard(): LinearLayout {
        val p = AppStore.palette
        return LinearLayout(context).apply {
            orientation = VERTICAL
            background = roundedBg(
                fillColor = p.bgSurface,
                radiusPx = dpF(MiloRadius.LG),
                strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            applySoftShadow(this, 18f, p.isDark)
        }
    }

    private fun showUsagePopover(anchorBtn: FrameLayout) {
        var unsubscribeUsage: (() -> Unit)? = null
        openFooterPopover(
            anchorBtn = anchorBtn,
            preferredWidthDp = 304f,
            onPopoverDismiss = {
                unsubscribeUsage?.invoke()
                unsubscribeUsage = null
            },
        ) { dismiss ->
            val p = AppStore.palette
            val card = buildPopoverCard().apply {
                setPadding(dp(14f), dp(14f), dp(14f), dp(8f))
            }
            val activeHost = AppStore.connectedDevices.firstOrNull { it.isCurrent }

            val rowsCol = LinearLayout(context).apply { orientation = VERTICAL }

            fun rebuildUsageRows() {
                rowsCol.removeAllViews()
                val visibleSubs = AppStore.providerSubscriptions.filter { it.authenticated }
                if (visibleSubs.isEmpty()) {
                    rowsCol.addView(
                        TextView(context).apply {
                            text = L("暂无已登录订阅", "No signed-in subscriptions")
                            textSize = 13f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            setPadding(dp(2f), dp(10f), dp(2f), dp(10f))
                        },
                    )
                    return
                }
                visibleSubs.forEachIndexed { idx, sub ->
                    val itemCol = LinearLayout(context).apply {
                        orientation = VERTICAL
                        alpha = if (sub.isEnabled) 1f else 0.56f
                    }
                    val topRow = LinearLayout(context).apply {
                        orientation = HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    topRow.addView(
                        ImageView(context).apply {
                            layoutParams = LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(8f) }
                            setImageDrawable(ProviderLogoDrawable(sub.provider, p.textPrimary))
                        },
                    )
                    topRow.addView(
                        TextView(context).apply {
                            text = sub.provider
                            textSize = 14.5f
                            typeface = fontSemibold
                            includeFontPadding = false
                            setTextColor(p.textPrimary)
                        },
                    )
                    val tierLabel = QuotaDisplayFormatter.compactPlanTier(sub.provider, sub.planLabel)
                    if (tierLabel.isNotEmpty()) {
                        topRow.addView(
                            TextView(context).apply {
                                text = tierLabel
                                textSize = 13f
                                typeface = fontRegular
                                includeFontPadding = false
                                setTextColor(p.textMuted)
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            },
                            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                marginStart = dp(6f)
                            },
                        )
                    }
                    topRow.addView(View(context), LayoutParams(0, 1, 1f))

                    val showWindowBars = sub.isEnabled && sub.hasQuotaWindow
                    if (!showWindowBars) {
                        val summaryText = when {
                            !sub.isEnabled -> L("已停用", "Disabled")
                            sub.usageStats != null -> {
                                val m = sub.usageStats.month
                                val tok = "${QuotaDisplayFormatter.compactTokens(m.tokens)} Tokens"
                                if (m.costUsd > 0.0 || sub.provider == "DeepSeek") {
                                    "$tok · ${QuotaDisplayFormatter.compactCostUSD(m.costUsd)}"
                                } else {
                                    tok
                                }
                            }
                            else -> L("按需", "On-Demand")
                        }
                        topRow.addView(
                            TextView(context).apply {
                                text = summaryText
                                textSize = 13f
                                typeface = fontRegular
                                fontFeatureSettings = "tnum"
                                includeFontPadding = false
                                setTextColor(p.textMuted)
                            },
                        )
                    }
                    itemCol.addView(topRow)

                    if (showWindowBars) {
                        if (sub.quotaWindows.isNotEmpty()) {
                            sub.quotaWindows.forEachIndexed { winIdx, win ->
                                val bar = QuotaWindowBarView(
                                    context = context,
                                    palette = p,
                                    label = QuotaDisplayFormatter.compactWindowLabel(win.id, win.label),
                                    resetLabel = QuotaDisplayFormatter.compactResetCountdown(win.resetLabel),
                                    remainingPercent = win.remainingPercent,
                                    isEnabled = true,
                                    heightDp = 36f,
                                )
                                itemCol.addView(
                                    bar,
                                    LayoutParams(LayoutParams.MATCH_PARENT, dp(36f)).apply {
                                        topMargin = if (winIdx == 0) dp(8f) else dp(6f)
                                    },
                                )
                            }
                        } else {
                            val bar = QuotaWindowBarView(
                                context = context,
                                palette = p,
                                label = L("额度", "Quota"),
                                resetLabel = QuotaDisplayFormatter.compactResetCountdown(sub.windowResetLabel),
                                remainingPercent = sub.windowRemainingPercent,
                                isEnabled = true,
                                heightDp = 36f,
                            )
                            itemCol.addView(
                                bar,
                                LayoutParams(LayoutParams.MATCH_PARENT, dp(36f)).apply {
                                    topMargin = dp(8f)
                                },
                            )
                        }
                    }

                    rowsCol.addView(
                        itemCol,
                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            if (idx > 0) topMargin = dp(14f)
                        },
                    )
                }
            }

            val headerRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2f), 0, 0, dp(10f))
            }
            headerRow.addView(
                TextView(context).apply {
                    text = L("用量", "Usage")
                    textSize = 17f
                    typeface = fontSemibold
                    includeFontPadding = false
                    setTextColor(p.textPrimary)
                },
            )
            val hostTitle = activeHost?.name?.trim().orEmpty()
            if (hostTitle.isNotEmpty()) {
                headerRow.addView(
                    TextView(context).apply {
                        text = hostTitle
                        textSize = 12f
                        typeface = fontRegular
                        includeFontPadding = false
                        setTextColor(p.textMuted)
                        maxLines = 1
                        maxWidth = dp(128f)
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(8f)
                    },
                )
            }
            headerRow.addView(View(context), LayoutParams(0, 1, 1f))

            val refreshIcon = ImageView(context).apply {
                layoutParams = FrameLayout.LayoutParams(dp(17f), dp(17f), Gravity.CENTER)
                setImageDrawable(AppIconDrawable(AppIcon.REFRESH, p.textSecondary, dpF(1.85f)))
            }
            val refreshBtn = FrameLayout(context).apply {
                contentDescription = L("刷新用量", "Refresh usage")
                applyPressFeedback(p, isCircle = true)
                setOnClickListener {
                    refreshIcon.animate().cancel()
                    refreshIcon.rotation = 0f
                    refreshIcon.animate().rotationBy(360f).setDuration(360L).setInterpolator(MiloMotion.EASE_OUT).start()
                    MiloToast.show(context, L("正在同步订阅用量…", "Syncing subscription usage…"))
                    AppStore.refreshHostSubscriptionsAsync { ok, count ->
                        post {
                            rebuildUsageRows()
                            val msg = if (ok) {
                                L("已同步 $count 条订阅用量", "Synced $count subscription${if (count == 1) "" else "s"}")
                            } else {
                                L("未能连接宿主机，当前显示本地缓存", "Unable to reach host; showing local cache")
                            }
                            MiloToast.show(context, msg)
                        }
                    }
                }
            }
            refreshBtn.addView(refreshIcon)
            headerRow.addView(refreshBtn, LayoutParams(dp(44f), dp(44f)))
            card.addView(headerRow)

            rebuildUsageRows()
            unsubscribeUsage = AppStore.subscribe {
                card.post { rebuildUsageRows() }
            }
            val usageScroll = object : ScrollView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val capped = MeasureSpec.makeMeasureSpec(dp(440f), MeasureSpec.AT_MOST)
                    super.onMeasure(widthMeasureSpec, capped)
                }
            }.apply {
                isVerticalScrollBarEnabled = true
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(12f))
                addView(rowsCol)
            }
            card.addView(usageScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

            card.addView(
                makeDivider(context, p.border, startMarginDp = 0f),
                LayoutParams(LayoutParams.MATCH_PARENT, dp(1f)).apply {
                    topMargin = dp(12f)
                },
            )
            val manageRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(44f)
                setPadding(dp(2f), dp(10f), dp(2f), dp(6f))
                applyPressFeedback(p, cornerRadiusDp = 10f)
                setOnClickListener {
                    dismiss()
                    AppStore.openSettings(SettingsRoute.SUBSCRIPTIONS)
                    onCloseRequested()
                }
            }
            manageRow.addView(
                TextView(context).apply {
                    text = L("设置与管理", "Settings & Accounts")
                    textSize = 13.5f
                    typeface = fontRegular
                    includeFontPadding = false
                    setTextColor(p.textSecondary)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            manageRow.addView(
                ImageView(context).apply {
                    layoutParams = LayoutParams(dp(14f), dp(14f))
                    setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.85f)))
                },
            )
            card.addView(manageRow)

            card
        }
    }

    private fun localizeDeviceStatus(raw: String): String {
        if (!MiloL10n.isEnglish) return raw
        return raw.split(" · ").joinToString(" · ") { part ->
            when (val t = part.trim()) {
                "秒切就绪" -> "Instant Switch"
                "已缓存" -> "Cached"
                "已配对" -> "Paired"
                "在线" -> "Online"
                "离线" -> "Offline"
                "当前连接" -> "Connected"
                else -> MiloL10n.localize(t)
            }
        }
    }

    private fun showDevicesPopover(anchorBtn: FrameLayout) {
        openFooterPopover(anchorBtn, 280f) { dismiss ->
            val p = AppStore.palette
            val card = buildPopoverCard()

            val headerRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8f), dp(4f), dp(8f), dp(10f))
            }
            headerRow.addView(
                TextView(context).apply {
                    text = L("主机", "Hosts")
                    textSize = 14.5f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            headerRow.addView(
                TextView(context).apply {
                    text = L("+ 添加电脑", "+ Add Computer")
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.accent)
                    background = roundedBg(
                        ColorUtils.setAlphaComponent(p.accent, if (p.isDark) 34 else 20),
                        dpF(9f),
                    )
                    setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                    applyPressFeedback(p, cornerRadiusDp = 9f)
                    setOnClickListener {
                        dismiss()
                        MonochromeDialog.showManualAddressDialog(context) { endpoint ->
                            MiloToast.show(context, L("正在连接…", "Connecting…"))
                            AppStore.connectHostOrOffer(
                                hostOrUrl = endpoint,
                                onPendingApproval = { hostName ->
                                    MiloToast.show(context, L("请在电脑「$hostName」上点「允许」", "Click \"Allow\" on \"$hostName\""))
                                },
                            ) { _, msg ->
                                MiloToast.show(context, MiloL10n.localize(msg))
                            }
                        }
                    }
                },
            )
            card.addView(headerRow)

            val devicesCol = LinearLayout(context).apply { orientation = VERTICAL }
            AppStore.connectedDevices.forEach { dev ->
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8f), dp(9f), dp(8f), dp(9f))
                    if (dev.isCurrent) {
                        background = roundedBg(p.accentSoft, dpF(11f))
                    } else {
                        applyPressFeedback(p, cornerRadiusDp = 11f)
                        setOnClickListener {
                            if (AppStore.selectHostDevice(dev.id)) {
                                dismiss()
                            }
                        }
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(11f) }
                        setImageDrawable(
                            HostOsLogoDrawable(
                                dev.osKind,
                                if (dev.isCurrent) p.accent else p.textPrimary,
                            ),
                        )
                    },
                )
                val infoCol = LinearLayout(context).apply { orientation = VERTICAL }
                infoCol.addView(
                    TextView(context).apply {
                        text = dev.name
                        textSize = 14f
                        typeface = if (dev.isCurrent) fontSemibold else fontMedium
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
                infoCol.addView(
                    TextView(context).apply {
                        text = localizeDeviceStatus(dev.statusLabel)
                        textSize = 11.5f
                        typeface = fontRegular
                        fontFeatureSettings = "tnum"
                        setTextColor(
                            when {
                                dev.isCurrent -> p.accent
                                dev.statusLabel.startsWith("秒切就绪") -> p.success
                                else -> p.textMuted
                            },
                        )
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
                row.addView(infoCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                row.addView(
                    TextView(context).apply {
                        text = if (dev.isCurrent) L("当前", "Current") else L("切换", "Switch")
                        textSize = MiloTypography.BADGE
                        typeface = fontMedium
                        setTextColor(if (dev.isCurrent) p.accent else p.textMuted)
                        if (dev.isCurrent) {
                            background = roundedBg(
                                ColorUtils.setAlphaComponent(p.accent, if (p.isDark) 38 else 22),
                                dpF(8f),
                            )
                        }
                        setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
                    },
                )
                devicesCol.addView(row)
            }
            val devicesScroll = object : ScrollView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val capped = MeasureSpec.makeMeasureSpec(dp(220f), MeasureSpec.AT_MOST)
                    super.onMeasure(widthMeasureSpec, capped)
                }
            }.apply {
                isVerticalScrollBarEnabled = false
                addView(devicesCol)
            }
            card.addView(devicesScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

            if (AppStore.connectedDevices.any { !it.isCurrent }) {
                card.addView(
                    View(context).apply { setBackgroundColor(p.border) },
                    LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)).apply {
                        topMargin = dp(4f)
                        bottomMargin = dp(4f)
                    },
                )
                val signOutRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8f), dp(9f), dp(8f), dp(9f))
                    applyPressFeedback(p, cornerRadiusDp = 10f)
                    setOnClickListener {
                        HapticsEngine.destructiveWarning(it)
                        dismiss()
                        MonochromeDialog.showConfirmDestructive(
                            context = context,
                            title = L("移除其他电脑", "Remove Other Computers"),
                            message = L("将移除除当前外已保存的其他电脑记录。", "Saved computers other than the current one will be removed."),
                            confirmLabel = L("移除", "Remove"),
                        ) {
                            val removed = AppStore.signOutOtherDevices()
                            MiloToast.show(
                                context,
                                L(
                                    "已移除 $removed 台其他电脑",
                                    "Removed $removed other computer${if (removed == 1) "" else "s"}",
                                ),
                            )
                        }
                    }
                }
                signOutRow.addView(
                    TextView(context).apply {
                        text = L("移除其他电脑", "Remove Other Computers")
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(p.danger)
                    },
                )
                card.addView(signOutRow)
            }

            card.addView(
                View(context).apply { setBackgroundColor(p.border) },
                LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)).apply {
                    topMargin = dp(4f)
                    bottomMargin = dp(4f)
                },
            )
            val manageHostRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8f), dp(9f), dp(8f), dp(6f))
                setOnClickListener {
                    dismiss()
                    AppStore.openSettings(SettingsRoute.HOSTS)
                    onCloseRequested()
                }
            }
            manageHostRow.addView(
                TextView(context).apply {
                    text = L("连接设置", "Connection Settings")
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.accent)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            manageHostRow.addView(
                ImageView(context).apply {
                    layoutParams = LayoutParams(dp(14f), dp(14f))
                    setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.accent, dpF(1.9f)))
                },
            )
            card.addView(manageHostRow)

            card
        }
    }

    private class DrawerDiffCallback(
        private val oldList: List<DrawerRow>,
        private val newList: List<DrawerRow>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldList.size
        override fun getNewListSize(): Int = newList.size

        override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
            val o = oldList[oldPos]
            val n = newList[newPos]
            return when {
                o is DrawerRow.NavEntryRow && n is DrawerRow.NavEntryRow -> o.id == n.id
                o is DrawerRow.NavDivider && n is DrawerRow.NavDivider -> true
                o is DrawerRow.SectionHeader && n is DrawerRow.SectionHeader -> o.title == n.title
                o is DrawerRow.ProjectRow && n is DrawerRow.ProjectRow -> o.project.id == n.project.id
                o is DrawerRow.SessionRow && n is DrawerRow.SessionRow -> o.session.id == n.session.id
                o is DrawerRow.EmptyHint && n is DrawerRow.EmptyHint -> o.text == n.text
                else -> false
            }
        }

        override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
            oldList[oldPos] == newList[newPos]
    }

    private inner class DrawerAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is DrawerRow.NavEntryRow -> 0
            is DrawerRow.NavDivider -> 1
            is DrawerRow.SectionHeader -> 2
            is DrawerRow.ProjectRow -> 3
            is DrawerRow.SessionRow -> 4
            is DrawerRow.EmptyHint -> 5
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                0 -> NavEntryHolder(LinearLayout(parent.context))
                1 -> NavDividerHolder(FrameLayout(parent.context))
                2 -> SectionHolder(LinearLayout(parent.context))
                3 -> ProjectHolder(LinearLayout(parent.context))
                4 -> SessionHolder(LinearLayout(parent.context))
                else -> EmptyHolder(TextView(parent.context))
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is DrawerRow.NavEntryRow -> (holder as NavEntryHolder).bind(row)
                is DrawerRow.NavDivider -> (holder as NavDividerHolder).bind()
                is DrawerRow.SectionHeader -> (holder as SectionHolder).bind(row)
                is DrawerRow.ProjectRow -> (holder as ProjectHolder).bind(row)
                is DrawerRow.SessionRow -> (holder as SessionHolder).bind(row)
                is DrawerRow.EmptyHint -> (holder as EmptyHolder).bind(row)
            }
        }
    }

    private fun activeRowHighlightColor(): Int {
        return AppStore.palette.bgHover
    }

    private fun activeRowBackground(): GradientDrawable {
        val p = AppStore.palette
        val stroke = dp(0.5f).coerceAtLeast(1)
        return roundedBg(
            fillColor = activeRowHighlightColor(),
            radiusPx = dpF(15f),
            strokeWidthPx = stroke,
            strokeColor = if (p.isDark) 0x20FFFFFF else 0x66FFFFFF,
        )
    }

    private fun pressedRowHighlightColor(): Int {
        return AppStore.palette.bgPressed
    }

    private inner class NavEntryHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val iconView = ImageView(context)
        private val titleView = TextView(context).apply {
            textSize = 16.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val activityBadge = ActivityStatusView(context)
        private val badgeView = TextView(context).apply {
            textSize = 12f
            typeface = fontRegular
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        private val quickCreateIcon = ImageView(context)
        private val quickCreateBubble = FrameLayout(context).apply {
            addView(quickCreateIcon, FrameLayout.LayoutParams(dp(14f), dp(14f), Gravity.CENTER))
        }
        private val quickCreateBtn = FrameLayout(context).apply {
            visibility = View.GONE
            addView(quickCreateBubble, FrameLayout.LayoutParams(dp(30f), dp(30f), Gravity.CENTER))
        }
        private val chevronView = ImageView(context)
        private val chevronSlot = FrameLayout(context).apply {
            addView(chevronView, FrameLayout.LayoutParams(dp(15f), dp(15f), Gravity.CENTER))
        }

        init {
            root.orientation = HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4f)
            }
            root.setPadding(dp(10f), dp(10f), dp(4f), dp(10f))

            root.addView(iconView, LayoutParams(dp(21f), dp(21f)).apply { marginEnd = dp(14f) })
            root.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            root.addView(
                quickCreateBtn,
                LayoutParams(dp(44f), dp(44f)),
            )
            root.addView(
                activityBadge,
                LayoutParams(dp(12.5f), dp(12.5f)).apply { marginStart = dp(4f) },
            )
            root.addView(
                badgeView,
                LayoutParams(dp(22f), LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(6f)
                    marginEnd = dp(2f)
                },
            )
            root.addView(chevronSlot, LayoutParams(dp(28f), dp(28f)))
        }

        fun bind(row: DrawerRow.NavEntryRow) {
            val p = AppStore.palette
            root.background = if (row.isActive) activeRowBackground() else null
            root.applyPressFeedback(p, cornerRadiusDp = 15f)
            iconView.setImageDrawable(AppIconDrawable(row.icon, p.textPrimary, dpF(1.9f)))
            titleView.text = row.title
            titleView.typeface = if (row.isActive) fontSemibold else fontMedium
            titleView.setTextColor(p.textPrimary)
            activityBadge.bind(row.activityState, p)
            badgeView.text = row.badge
            badgeView.setTextColor(p.textMuted)
            chevronView.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.8f)))

            if (row.id == "nav_projects") {
                quickCreateBtn.visibility = View.VISIBLE
                quickCreateBtn.contentDescription = L("新建项目", "New Project")
                quickCreateBtn.applyPressFeedback(p, isCircle = true)
                quickCreateBubble.background = roundedBg(
                    ColorUtils.setAlphaComponent(p.textPrimary, if (p.isDark) 20 else 12),
                    dpF(15f),
                )
                quickCreateIcon.setImageDrawable(AppIconDrawable(AppIcon.PLUS, p.textPrimary, dpF(1.9f)))
                quickCreateBtn.setOnClickListener { btn ->
                    showCreateProjectDialog()
                }
            } else {
                quickCreateBtn.visibility = View.GONE
                quickCreateBtn.setOnClickListener(null)
            }

            root.setOnClickListener {
                if (row.id == "nav_projects") {
                    if (AppStore.activeDockId == "dock_feat_projects") {
                        onCloseRequested()
                    } else {
                        AppStore.openProjectsHub()
                    }
                } else if (row.id == "nav_tasks") {
                    if (AppStore.activeDockId == "dock_feat_scheduled_tasks") {
                        onCloseRequested()
                    } else {
                        AppStore.openScheduledTasks()
                    }
                }
            }
        }
    }

    private inner class NavDividerHolder(val root: FrameLayout) : RecyclerView.ViewHolder(root) {
        private val line = View(context)

        init {
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            root.setPadding(dp(10f), dp(8f), dp(10f), dp(4f))
            root.addView(line, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)))
        }

        fun bind() {
            val p = AppStore.palette
            line.setBackgroundColor(ColorUtils.setAlphaComponent(p.textPrimary, if (p.isDark) 18 else 14))
        }
    }

    private inner class SectionHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val titleView = TextView(context).apply {
            textSize = 13f
            typeface = fontMedium
        }
        private val badgeView = TextView(context).apply {
            textSize = 12f
            typeface = fontRegular
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        init {
            root.orientation = HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            root.setPadding(dp(10f), dp(18f), dp(4f), dp(8f))
            root.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            root.addView(
                badgeView,
                LayoutParams(dp(22f), LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(30f)
                },
            )
        }

        fun bind(row: DrawerRow.SectionHeader) {
            val p = AppStore.palette
            titleView.text = row.title
            titleView.setTextColor(p.textSecondary)
            badgeView.text = row.badge
            badgeView.setTextColor(p.textMuted)
        }
    }

    private inner class ProjectHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val folderView = ImageView(context)
        private val nameView = TextView(context).apply {
            textSize = 15.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val activityBadge = ActivityStatusView(context)
        private val pinIcon = ImageView(context)
        private val countView = TextView(context).apply {
            textSize = 12f
            typeface = fontRegular
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        private val moreIcon = ImageView(context)
        private val moreBtn = FrameLayout(context).apply {
            addView(moreIcon, FrameLayout.LayoutParams(dp(15f), dp(15f), Gravity.CENTER))
        }

        init {
            root.orientation = HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(3f)
            }
            root.setPadding(dp(10f), dp(4f), dp(2f), dp(4f))

            root.addView(folderView, LayoutParams(dp(19f), dp(19f)).apply { marginEnd = dp(12f) })
            root.addView(nameView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            root.addView(
                activityBadge,
                LayoutParams(dp(12.5f), dp(12.5f)).apply {
                    marginStart = dp(6f)
                },
            )
            root.addView(
                pinIcon,
                LayoutParams(dp(13f), dp(13f)).apply {
                    marginStart = dp(6f)
                    marginEnd = dp(5f)
                },
            )
            root.addView(
                countView,
                LayoutParams(dp(22f), LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(2f)
                },
            )
            root.addView(moreBtn, LayoutParams(dp(44f), dp(44f)))
        }

        fun bind(row: DrawerRow.ProjectRow) {
            val p = AppStore.palette
            val proj = row.project
            root.scaleX = 1f
            root.scaleY = 1f
            root.background = if (row.isActive) activeRowBackground() else null
            root.applyPressFeedback(p, cornerRadiusDp = 15f)
            moreBtn.applyPressFeedback(p, isCircle = true)
            folderView.setImageDrawable(AppIconDrawable(AppIcon.FOLDER, proj.accentColor, dpF(1.85f)))
            nameView.text = proj.name
            nameView.typeface = if (row.isActive) fontSemibold else fontRegular
            nameView.setTextColor(p.textPrimary)

            activityBadge.bind(row.activityState, p)

            if (proj.isPinned) {
                pinIcon.visibility = View.VISIBLE
                pinIcon.setImageDrawable(AppIconDrawable(AppIcon.PIN, p.textMuted, dpF(1.8f)))
            } else {
                pinIcon.visibility = View.GONE
            }

            countView.text = if (row.sessionCount > 0) "${row.sessionCount}" else ""
            countView.setTextColor(p.textMuted)
            moreIcon.setImageDrawable(AppIconDrawable(AppIcon.MORE_VERTICAL, p.textMuted, dpF(1.8f)))

            fun openMenu(
                anchor: View,
                rawX: Float?,
                rawY: Float?,
                isLongPress: Boolean,
                onDone: (() -> Unit)? = null,
            ): SessionContextMenu.ScrubController? {
                val baseColor = activeRowHighlightColor()
                val highlight: GradientDrawable = roundedBg(baseColor, dpF(14f)).apply {
                    if (!row.isActive) alpha = 0
                }
                root.background = highlight
                val pressedColor = pressedRowHighlightColor()
                return SessionContextMenu.showForProject(
                    context = context,
                    anchorView = anchor,
                    rawX = rawX,
                    rawY = rawY,
                    project = proj,
                    onProgress = { progress ->
                        if (root.background === highlight) {
                            if (row.isActive) {
                                highlight.setColor(ColorUtils.blendARGB(baseColor, pressedColor, progress))
                            } else {
                                highlight.alpha = (progress * 255f).roundToInt().coerceIn(0, 255)
                            }
                            if (isLongPress) {
                                val s = 1f - 0.012f * progress
                                root.scaleX = s
                                root.scaleY = s
                            }
                        }
                    },
                    onDismiss = {
                        if (root.background === highlight) {
                            root.background = if (row.isActive) activeRowBackground() else null
                        }
                        root.scaleX = 1f
                        root.scaleY = 1f
                        onDone?.invoke()
                    },
                )
            }

            moreBtn.setOnClickListener { btn ->
                openMenu(anchor = btn, rawX = null, rawY = null, isLongPress = false)
            }

            SessionContextMenu.attachRowLongPress(
                rowView = root,
                onTap = {
                    if (AppStore.activeDockId == "dock_${proj.id}") {
                        onCloseRequested()
                    } else {
                        AppStore.openProjectOverview(proj.id, fromProjectsHub = false)
                    }
                },
                onOpenMenu = { rawX, rawY, onMenuDismissed ->
                    openMenu(anchor = root, rawX = rawX, rawY = rawY, isLongPress = true, onDone = onMenuDismissed)
                },
            )
        }
    }

    private inner class SessionHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val textCol = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        private val titleView = TextView(context).apply {
            textSize = 15.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val actionsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        private val activityBadge = ActivityStatusView(context)
        private val taskIcon = ImageView(context)
        private val pinIcon = ImageView(context)
        private val lockIcon = ImageView(context)
        private val lockSlot = FrameLayout(context).apply {
            addView(
                lockIcon,
                FrameLayout.LayoutParams(dp(13f), dp(13f), Gravity.END or Gravity.CENTER_VERTICAL),
            )
        }
        private val metaView = TextView(context).apply {
            textSize = 11.5f
            typeface = fontRegular
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val moreIcon = ImageView(context)
        private val moreBtn = FrameLayout(context).apply {
            addView(moreIcon, FrameLayout.LayoutParams(dp(15f), dp(15f), Gravity.CENTER))
        }

        init {
            root.orientation = HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(3f)
            }
            root.setPadding(dp(10f), dp(4f), dp(2f), dp(4f))

            textCol.addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            textCol.addView(
                metaView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2.5f)
                },
            )

            actionsRow.addView(
                activityBadge,
                LayoutParams(dp(12.5f), dp(12.5f)).apply { marginEnd = dp(5f) },
            )
            actionsRow.addView(
                taskIcon,
                LayoutParams(dp(13f), dp(13f)).apply { marginEnd = dp(5f) },
            )
            actionsRow.addView(
                pinIcon,
                LayoutParams(dp(13f), dp(13f)).apply { marginEnd = dp(5f) },
            )
            actionsRow.addView(
                lockSlot,
                LayoutParams(dp(20f), dp(13f)).apply { marginEnd = dp(2f) },
            )
            actionsRow.addView(
                moreBtn,
                LayoutParams(dp(44f), dp(44f)),
            )

            root.addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            root.addView(
                actionsRow,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(6f)
                },
            )
        }

        fun bind(row: DrawerRow.SessionRow) {
            val p = AppStore.palette
            val sess = row.session
            root.scaleX = 1f
            root.scaleY = 1f
            root.background = if (row.isActive) activeRowBackground() else null
            root.applyPressFeedback(p, cornerRadiusDp = 15f)
            moreBtn.applyPressFeedback(p, isCircle = true)

            titleView.text = sess.title
            titleView.typeface = if (row.isActive) fontSemibold else fontRegular
            titleView.setTextColor(p.textPrimary)

            activityBadge.bind(row.activityState, p)

            if (row.hasActiveTask) {
                taskIcon.visibility = View.VISIBLE
                taskIcon.setImageDrawable(AppIconDrawable(AppIcon.CLOCK, p.accent, dpF(1.8f)))
            } else {
                taskIcon.visibility = View.GONE
            }

            if (sess.isPinned) {
                pinIcon.visibility = View.VISIBLE
                pinIcon.setImageDrawable(AppIconDrawable(AppIcon.PIN, p.textMuted, dpF(1.8f)))
            } else if (row.hasActiveTask) {
                pinIcon.visibility = View.INVISIBLE
            } else {
                pinIcon.visibility = View.GONE
            }

            if (sess.isLocked) {
                lockSlot.visibility = View.VISIBLE
                lockIcon.setImageDrawable(AppIconDrawable(AppIcon.LOCK, p.textMuted, dpF(1.8f)))
            } else if (sess.isPinned || row.hasActiveTask) {
                lockSlot.visibility = View.INVISIBLE
            } else {
                lockSlot.visibility = View.GONE
            }

            val scopePrefix = row.scopeTag?.let { "$it · " } ?: ""
            val forkPrefix = if (sess.forkedFromLabel != null) L("分叉 · ", "Fork · ") else ""
            val draftClean = sess.draftText.replace('\n', ' ').trim()
            if (draftClean.isNotEmpty()) {
                metaView.text = "$scopePrefix${L("草稿 · ", "Draft · ")}$draftClean"
                metaView.setTextColor(p.accent)
            } else {
                metaView.text = "$scopePrefix$forkPrefix${MiloL10n.localize(row.timeLabel)}"
                metaView.setTextColor(p.textMuted)
            }
            moreIcon.setImageDrawable(AppIconDrawable(AppIcon.MORE_VERTICAL, p.textMuted, dpF(1.8f)))

            fun openMenu(
                anchor: View,
                rawX: Float?,
                rawY: Float?,
                isLongPress: Boolean,
                onDone: (() -> Unit)? = null,
            ): SessionContextMenu.ScrubController? {
                val baseColor = activeRowHighlightColor()
                val highlight: GradientDrawable = roundedBg(baseColor, dpF(14f)).apply {
                    if (!row.isActive) alpha = 0
                }
                root.background = highlight
                val pressedColor = pressedRowHighlightColor()
                return SessionContextMenu.showForDrawerSession(
                    context = context,
                    anchorView = anchor,
                    rawX = rawX,
                    rawY = rawY,
                    session = sess,
                    onProgress = { progress ->
                        if (root.background === highlight) {
                            if (row.isActive) {
                                highlight.setColor(ColorUtils.blendARGB(baseColor, pressedColor, progress))
                            } else {
                                highlight.alpha = (progress * 255f).roundToInt().coerceIn(0, 255)
                            }
                            if (isLongPress) {
                                val s = 1f - 0.012f * progress
                                root.scaleX = s
                                root.scaleY = s
                            }
                        }
                    },
                    onDismiss = {
                        if (root.background === highlight) {
                            root.background = if (row.isActive) activeRowBackground() else null
                        }
                        root.scaleX = 1f
                        root.scaleY = 1f
                        onDone?.invoke()
                    },
                )
            }

            moreBtn.setOnClickListener { btn ->
                openMenu(anchor = btn, rawX = null, rawY = null, isLongPress = false)
            }

            SessionContextMenu.attachRowLongPress(
                rowView = root,
                onTap = {
                    onSessionPicked(sess)
                    if (sess.projectId == null) {
                        onCloseRequested()
                    }
                },
                onOpenMenu = { rawX, rawY, onMenuDismissed ->
                    openMenu(anchor = root, rawX = rawX, rawY = rawY, isLongPress = true, onDone = onMenuDismissed)
                },
            )
        }
    }

    private inner class EmptyHolder(val textView: TextView) : RecyclerView.ViewHolder(textView) {
        init {
            textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            textView.typeface = fontRegular
            textView.setPadding(dp(10f), dp(8f), dp(10f), dp(10f))
        }

        fun bind(row: DrawerRow.EmptyHint) {
            textView.text = row.text
            textView.setTextColor(AppStore.palette.textMuted)
        }
    }
}
