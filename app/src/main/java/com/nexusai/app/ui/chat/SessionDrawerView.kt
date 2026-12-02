package com.nexusai.app.ui.chat

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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
import com.nexusai.app.core.ProviderLogoDrawable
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
import com.nexusai.app.model.ScheduledTaskItem
import com.nexusai.app.model.SearchCategory
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog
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
    ) : DrawerRow()

    data class NavDivider(val isDark: Boolean) : DrawerRow()
    data class SectionHeader(val title: String, val badge: String, val isDark: Boolean) : DrawerRow()
    data class ProjectRow(
        val project: ProjectItem,
        val sessionCount: Int,
        val activityState: ActivityIndicatorState = ActivityIndicatorState.NONE,
        val isActive: Boolean,
        val isDark: Boolean,
    ) : DrawerRow()

    data class TaskSearchRow(
        val task: ScheduledTaskItem,
        val isDark: Boolean,
    ) : DrawerRow()

    data class SessionRow(
        val session: ChatSession,
        val scopeTag: String?,
        val hasActiveTask: Boolean,
        val activityState: ActivityIndicatorState = ActivityIndicatorState.NONE,
        val timeLabel: String = session.updatedAt,
        val isActive: Boolean,
        val isDark: Boolean,
    ) : DrawerRow()

    data class EmptyHint(val text: String, val isDark: Boolean) : DrawerRow()
}

/**
 * ChatGPT-style left sidebar drawer:
 * 项目 entry -> 定时任务 entry -> 置顶 -> 聊天,
 * with swapped bottom actions (左: 新建项目 · 右: New), explicit ⋯ buttons & synchronized highlights.
 */
class SessionDrawerView(
    context: Context,
    private val onSessionPicked: (ChatSession) -> Unit,
    private val onCloseRequested: () -> Unit,
) : LinearLayout(context) {

    private var searchQuery: String = ""
    private var rows: List<DrawerRow> = emptyList()
    var isSearchModeActive: Boolean = false
        private set
    private var activeSearchCategory: SearchCategory = SearchCategory.ALL
    private var suppressSearchTextTrigger: Boolean = false

    private val searchTopRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val searchContainer = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10f), dp(9f), dp(4f), dp(9f))
    }
    private val searchIcon = ImageView(context)
    private val searchIconSlot = FrameLayout(context).apply {
        addView(searchIcon, FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER))
    }
    private val searchInput = EditText(context).apply {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            isAutoHandwritingEnabled = false
        }
        hint = "搜索"
        textSize = 14f
        typeface = fontRegular
        background = null
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setPadding(dp(10f), 0, dp(4f), 0)
    }
    private val clearSearchIcon = ImageView(context)
    private val clearSearchBtn = FrameLayout(context).apply {
        visibility = View.GONE
        addView(clearSearchIcon, FrameLayout.LayoutParams(dp(15f), dp(15f), Gravity.CENTER))
    }
    private val cancelSearchBtn = TextView(context).apply {
        text = "取消"
        textSize = 13.5f
        typeface = fontMedium
        visibility = View.GONE
        setPadding(dp(10f), dp(6f), dp(4f), dp(6f))
    }
    private val searchCategoryBar = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
    }
    private val categoryPillViews = linkedMapOf<SearchCategory, TextView>()

    private val actionRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val newFreeSessionBtn = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
    }
    private val newProjectBtn = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
    }

    private val recyclerView = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        itemAnimator = DefaultItemAnimator().apply {
            supportsChangeAnimations = false
            moveDuration = 220L
            addDuration = 180L
            removeDuration = 180L
        }
    }

    private val footerDivider = makeDivider(context, 0x12000000)
    private val footerIconBar = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2f), dp(8f), dp(2f), dp(2f))
    }
    private val settingsIcon = ImageView(context)
    private val settingsBtn = FrameLayout(context).apply {
        contentDescription = "设置"
        addView(settingsIcon, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
    }
    private val usageIcon = ImageView(context)
    private val usageBtn = FrameLayout(context).apply {
        contentDescription = "用量"
        addView(usageIcon, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
    }
    private val devicesIcon = ImageView(context)
    private val devicesBtn = FrameLayout(context).apply {
        contentDescription = "设备"
        addView(devicesIcon, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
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

    private var suppressAutoSearchFocusUntilMs = 0L

    init {
        orientation = VERTICAL
        setPadding(dp(14f), dp(16f), dp(14f), dp(12f))
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS

        clearSearchBtn.contentDescription = "清除搜索"
        cancelSearchBtn.contentDescription = "取消搜索"
        newFreeSessionBtn.contentDescription = "新对话"
        newProjectBtn.contentDescription = "新建项目"
        searchContainer.addView(searchIconSlot, LayoutParams(dp(18f), dp(18f)))
        searchContainer.addView(searchInput, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        searchContainer.addView(clearSearchBtn, LayoutParams(dp(40f), dp(40f)))

        searchTopRow.addView(searchContainer, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        searchTopRow.addView(cancelSearchBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(
            searchTopRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            },
        )

        SearchCategory.entries.forEachIndexed { index, category ->
            val pill = TextView(context).apply {
                text = category.label
                textSize = 12.5f
                setPadding(dp(13f), dp(6.5f), dp(13f), dp(6.5f))
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    if (activeSearchCategory != category) {
                        activeSearchCategory = category
                        refresh()
                        recyclerView.scrollToPosition(0)
                    }
                }
            }
            categoryPillViews[category] = pill
            searchCategoryBar.addView(
                pill,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    if (index > 0) marginStart = dp(8f)
                },
            )
        }
        addView(
            searchCategoryBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            },
        )

        clearSearchBtn.setOnClickListener {
            HapticsEngine.selectionTick(it)
            searchInput.setText("")
            searchInput.requestFocus()
        }
        cancelSearchBtn.setOnClickListener {
            HapticsEngine.selectionTick(it)
            exitSearchMode()
        }
        searchContainer.setOnClickListener {
            suppressAutoSearchFocusUntilMs = 0L
            if (!searchInput.hasFocus()) {
                searchInput.requestFocus()
            }
            showIme()
            enterSearchMode()
        }
        searchInput.setOnClickListener {
            suppressAutoSearchFocusUntilMs = 0L
            enterSearchMode()
        }
        searchInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                if (android.os.SystemClock.uptimeMillis() < suppressAutoSearchFocusUntilMs) {
                    searchInput.clearFocus()
                    this@SessionDrawerView.requestFocus()
                } else {
                    enterSearchMode()
                }
            }
        }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideIme()
                true
            } else {
                false
            }
        }

        newFreeSessionBtn.setOnClickListener {
            HapticsEngine.confirmAction(it)
            AppStore.openOrReuseBlankStandaloneSession()
            onCloseRequested()
        }
        newProjectBtn.setOnClickListener {
            HapticsEngine.selectionTick(it)
            showCreateProjectDialog()
        }

        // Swapped left/right at the bottom of the drawer: [新建项目] left, [New] right
        actionRow.addView(
            newProjectBtn,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
        )
        actionRow.addView(
            newFreeSessionBtn,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )

        recyclerView.adapter = adapter
        addView(recyclerView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        addView(
            actionRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f)
                bottomMargin = dp(10f)
            },
        )

        settingsBtn.setOnClickListener {
            HapticsEngine.selectionTick(it)
            AppStore.openSettings()
            onCloseRequested()
        }
        usageBtn.setOnClickListener {
            HapticsEngine.selectionTick(it)
            showUsagePopover(usageBtn)
        }
        devicesBtn.setOnClickListener {
            HapticsEngine.selectionTick(it)
            showDevicesPopover(devicesBtn)
        }

        listOf(devicesBtn, usageBtn, settingsBtn).forEach { iconBtn ->
            val slot = FrameLayout(context)
            slot.addView(iconBtn, FrameLayout.LayoutParams(dp(48f), dp(48f), Gravity.CENTER))
            footerIconBar.addView(slot, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(footerDivider)
        addView(footerIconBar)

        searchInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    if (!suppressSearchTextTrigger && searchQuery.isNotEmpty() && !isSearchModeActive) {
                        enterSearchMode()
                    } else {
                        refresh()
                    }
                }
            },
        )

        refresh()
    }

    private fun showIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun enterSearchMode() {
        if (isSearchModeActive) return
        isSearchModeActive = true
        searchCategoryBar.visibility = View.VISIBLE
        searchCategoryBar.alpha = 0f
        searchCategoryBar.translationY = -dpF(4f)
        searchCategoryBar.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(160L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()
        refresh()
    }

    fun exitSearchMode(): Boolean {
        if (!isSearchModeActive && searchQuery.isEmpty() && !searchInput.hasFocus()) {
            return false
        }
        isSearchModeActive = false
        activeSearchCategory = SearchCategory.ALL
        if (!searchInput.text.isNullOrEmpty()) {
            suppressSearchTextTrigger = true
            searchInput.setText("")
            suppressSearchTextTrigger = false
        }
        searchQuery = ""
        searchInput.clearFocus()
        requestFocus()
        hideIme()
        searchCategoryBar.animate().cancel()
        searchCategoryBar.alpha = 1f
        searchCategoryBar.translationY = 0f
        searchCategoryBar.visibility = View.GONE
        refresh()
        recyclerView.scrollToPosition(0)
        recyclerView.post { recyclerView.scrollToPosition(0) }
        return true
    }

    private fun refreshCategoryPills() {
        val p = AppStore.palette
        val stroke = dp(0.5f).coerceAtLeast(1)
        categoryPillViews.forEach { (category, tv) ->
            val active = category == activeSearchCategory
            tv.typeface = if (active) fontSemibold else fontMedium
            tv.setTextColor(if (active) p.bgSurface else p.textSecondary)
            tv.background = roundedBg(
                fillColor = if (active) p.textPrimary else p.bgElevated,
                radiusPx = dpF(14f),
                strokeWidthPx = if (active) 0 else stroke,
                strokeColor = p.border,
            )
        }
    }

    fun setSystemInsets(topPx: Int, bottomPx: Int) {
        val leftPad = dp(14f)
        val rightPad = dp(14f)
        val topPad = dp(12f) + topPx
        val bottomPad = dp(12f) + bottomPx
        if (paddingLeft != leftPad || paddingTop != topPad || paddingRight != rightPad || paddingBottom != bottomPad) {
            setPadding(leftPad, topPad, rightPad, bottomPad)
        }
    }

    fun refresh() {
        val p = AppStore.palette
        setBackgroundColor(if (p.isDark) p.bgDrawer else p.bgSurface)

        searchContainer.background = roundedBg(p.bgElevated, dpF(16f))
        searchIcon.setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textMuted, dpF(1.8f)))
        searchInput.setTextColor(p.textPrimary)
        searchInput.setHintTextColor(p.textMuted)
        clearSearchIcon.setImageDrawable(AppIconDrawable(AppIcon.CLEAR_CIRCLE, p.textMuted, dpF(1.8f)))
        clearSearchBtn.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
        cancelSearchBtn.setTextColor(p.textSecondary)
        cancelSearchBtn.visibility = if (isSearchModeActive) View.VISIBLE else View.GONE

        searchCategoryBar.visibility = if (isSearchModeActive) View.VISIBLE else View.GONE
        refreshCategoryPills()

        val footerVisibility = if (isSearchModeActive) View.GONE else View.VISIBLE
        actionRow.visibility = footerVisibility
        footerDivider.visibility = footerVisibility
        footerIconBar.visibility = footerVisibility

        footerDivider.setBackgroundColor(p.border)
        val iconStroke = dpF(1.85f)
        settingsIcon.setImageDrawable(AppIconDrawable(AppIcon.SETTINGS, p.textSecondary, iconStroke))
        usageIcon.setImageDrawable(AppIconDrawable(AppIcon.USAGE, p.textSecondary, iconStroke))
        devicesIcon.setImageDrawable(AppIconDrawable(AppIcon.DEVICES, p.textSecondary, iconStroke))

        rebuildActionButtons()
        val oldRows = rows
        val newRows = buildRows()
        val diffResult = DiffUtil.calculateDiff(DrawerDiffCallback(oldRows, newRows), true)
        rows = newRows
        diffResult.dispatchUpdatesTo(adapter)
    }

    private fun rebuildActionButtons() {
        val p = AppStore.palette
        newProjectBtn.removeAllViews()
        newProjectBtn.background = roundedBg(
            fillColor = p.bgElevated,
            radiusPx = dpF(12f),
            strokeWidthPx = dp(0.5f).coerceAtLeast(1),
            strokeColor = p.border,
        )
        newProjectBtn.addView(
            ImageView(context).apply {
                layoutParams = LayoutParams(dp(14f), dp(14f)).apply { marginEnd = dp(5f) }
                setImageDrawable(AppIconDrawable(AppIcon.FOLDER, p.textPrimary, dpF(1.8f)))
            },
        )
        newProjectBtn.addView(
            TextView(context).apply {
                text = "新建项目"
                textSize = 12.5f
                typeface = fontMedium
                setTextColor(p.textPrimary)
            },
        )

        newFreeSessionBtn.removeAllViews()
        newFreeSessionBtn.background = roundedBg(p.textPrimary, dpF(12f))
        newFreeSessionBtn.addView(
            ImageView(context).apply {
                layoutParams = LayoutParams(dp(14f), dp(14f)).apply { marginEnd = dp(5f) }
                setImageDrawable(AppIconDrawable(AppIcon.NEW_CHAT, p.bgSurface, dpF(1.9f)))
            },
        )
        newFreeSessionBtn.addView(
            TextView(context).apply {
                text = "新对话"
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.bgSurface)
            },
        )
    }

    private fun buildRows(): List<DrawerRow> {
        val next = mutableListOf<DrawerRow>()
        val isDark = AppStore.palette.isDark
        val subPage = AppStore.chatSubPage
        val curActiveSess = AppStore.activeSession()
        val effectiveActiveSess = AppStore.parentSessionFor(curActiveSess) ?: curActiveSess
        val activeId = effectiveActiveSess.id
        val viewingProjId = AppStore.viewingProjectId
        val activeSessProjId = if (subPage == ChatSubPage.CHAT) effectiveActiveSess.projectId else null
        val activeSessions = AppStore.sessions.filter { !it.isArchived && it.parentSessionId == null }
        val q = searchQuery
        val nowMs = System.currentTimeMillis()
        fun makeSessionRow(sess: ChatSession, scopeTag: String?): DrawerRow.SessionRow {
            val isRowActive = subPage == ChatSubPage.CHAT && sess.id == activeId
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

        if (!isSearchModeActive && q.isEmpty()) {
            next.add(
                DrawerRow.NavEntryRow(
                    id = "nav_projects",
                    icon = AppIcon.FOLDER,
                    title = "项目",
                    badge = "${AppStore.projects.size}",
                    activityState = AppStore.allProjectsActivityState(),
                    isActive = subPage == ChatSubPage.PROJECTS_HUB,
                    isDark = isDark,
                ),
            )
            val enabledTasks = AppStore.scheduledTasks.count { it.isEnabled }
            next.add(
                DrawerRow.NavEntryRow(
                    id = "nav_tasks",
                    icon = AppIcon.CLOCK,
                    title = "定时任务",
                    badge = if (enabledTasks > 0) "$enabledTasks" else "${AppStore.scheduledTasks.size}",
                    activityState = ActivityIndicatorState.NONE,
                    isActive = subPage == ChatSubPage.SCHEDULED_TASKS,
                    isDark = isDark,
                ),
            )
            next.add(DrawerRow.NavDivider(isDark))

            val pinnedProjects = AppStore.projects.filter { it.isPinned }
            val pinnedChats = activeSessions.filter { it.isPinned }
            val pinnedTotal = pinnedProjects.size + pinnedChats.size
            if (pinnedTotal > 0) {
                next.add(DrawerRow.SectionHeader("置顶", "$pinnedTotal", isDark))
                pinnedProjects.forEach { proj ->
                    val count = activeSessions.count { it.projectId == proj.id }
                    val activePinnedChildShownSeparately =
                        subPage == ChatSubPage.CHAT && activeSessProjId == proj.id && effectiveActiveSess.isPinned
                    val isActive = viewingProjId == proj.id ||
                        (activeSessProjId == proj.id && !activePinnedChildShownSeparately)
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
                        (sess.title != "新对话" && !sess.title.startsWith("独立会话 #")))
            }
            next.add(DrawerRow.SectionHeader("聊天", "${unpinnedStandalone.size}", isDark))
            if (unpinnedStandalone.isEmpty()) {
                next.add(DrawerRow.EmptyHint("暂无历史对话 · 点击下方「新对话」开始", isDark))
            } else {
                unpinnedStandalone.forEach { sess ->
                    next.add(makeSessionRow(sess, null))
                }
            }
        } else {
            val res = AppStore.searchWorkspace(q, activeSearchCategory)
            when (activeSearchCategory) {
                SearchCategory.ALL -> {
                    if (res.projects.isNotEmpty()) {
                        next.add(DrawerRow.SectionHeader("项目", "${res.projects.size}", isDark))
                        res.projects.forEach { proj ->
                            val count = activeSessions.count { it.projectId == proj.id }
                            val isActive = viewingProjId == proj.id || activeSessProjId == proj.id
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
                    }
                    if (res.scheduledTasks.isNotEmpty()) {
                        next.add(DrawerRow.SectionHeader("定时任务", "${res.scheduledTasks.size}", isDark))
                        res.scheduledTasks.forEach { task ->
                            next.add(DrawerRow.TaskSearchRow(task, isDark))
                        }
                    }
                    if (res.sessions.isNotEmpty()) {
                        next.add(DrawerRow.SectionHeader("聊天", "${res.sessions.size}", isDark))
                        res.sessions.forEach { sess ->
                            val projName = sess.projectId?.let { pid ->
                                AppStore.projects.firstOrNull { it.id == pid }?.name
                            }
                            next.add(makeSessionRow(sess, projName))
                        }
                    }
                    if (res.projects.isEmpty() && res.scheduledTasks.isEmpty() && res.sessions.isEmpty()) {
                        next.add(DrawerRow.EmptyHint(if (q.isEmpty()) "暂无内容" else "未找到与「$q」相关的结果", isDark))
                    }
                }
                SearchCategory.PROJECTS -> {
                    next.add(DrawerRow.SectionHeader("项目", "${res.projects.size}", isDark))
                    if (res.projects.isEmpty()) {
                        next.add(DrawerRow.EmptyHint(if (q.isEmpty()) "暂无项目" else "未找到匹配的项目", isDark))
                    } else {
                        res.projects.forEach { proj ->
                            val count = activeSessions.count { it.projectId == proj.id }
                            val isActive = viewingProjId == proj.id || activeSessProjId == proj.id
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
                    }
                }
                SearchCategory.SCHEDULED_TASKS -> {
                    next.add(DrawerRow.SectionHeader("定时任务", "${res.scheduledTasks.size}", isDark))
                    if (res.scheduledTasks.isEmpty()) {
                        next.add(DrawerRow.EmptyHint(if (q.isEmpty()) "暂无定时任务" else "未找到匹配的定时任务", isDark))
                    } else {
                        res.scheduledTasks.forEach { task ->
                            next.add(DrawerRow.TaskSearchRow(task, isDark))
                        }
                    }
                }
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
            Toast.makeText(context, "已创建项目「${proj.name}」", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openFooterPopover(
        anchorBtn: FrameLayout,
        preferredWidthDp: Float,
        onPopoverDismiss: (() -> Unit)? = null,
        contentBuilder: (dismiss: () -> Unit) -> View,
    ) {
        suppressAutoSearchFocusUntilMs = android.os.SystemClock.uptimeMillis() + 600L
        searchInput.clearFocus()
        requestFocus()
        hideIme()
        val p = AppStore.palette
        val highlight: GradientDrawable = roundedBg(p.bgElevated, dpF(12f)).apply { alpha = 0 }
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
                suppressAutoSearchFocusUntilMs = android.os.SystemClock.uptimeMillis() + 450L
                searchInput.clearFocus()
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
                fillColor = if (p.isDark) 0xFF23242D.toInt() else p.bgSurface,
                radiusPx = dpF(20f),
                strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            applySoftShadow(this, 18f)
        }
    }

    private fun showUsagePopover(anchorBtn: FrameLayout) {
        var unsubscribeUsage: (() -> Unit)? = null
        openFooterPopover(
            anchorBtn = anchorBtn,
            preferredWidthDp = 276f,
            onPopoverDismiss = {
                unsubscribeUsage?.invoke()
                unsubscribeUsage = null
            },
        ) { dismiss ->
            val p = AppStore.palette
            val card = buildPopoverCard()
            val activeHost = AppStore.connectedDevices.firstOrNull { it.isCurrent }

            val rowsCol = LinearLayout(context).apply { orientation = VERTICAL }

            fun rebuildUsageRows() {
                rowsCol.removeAllViews()
                val visibleSubs = AppStore.providerSubscriptions.filter { it.authenticated }
                if (visibleSubs.isEmpty()) {
                    rowsCol.addView(
                        TextView(context).apply {
                            text = "当前暂无已登录的订阅通道"
                            textSize = 12f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
                        },
                    )
                    return
                }
                visibleSubs.forEachIndexed { idx, sub ->
                    val itemCol = LinearLayout(context).apply {
                        orientation = VERTICAL
                        setPadding(dp(8f), dp(7f), dp(8f), dp(7f))
                    }
                    val topRow = LinearLayout(context).apply {
                        orientation = HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    topRow.addView(
                        ImageView(context).apply {
                            layoutParams = LayoutParams(dp(15f), dp(15f)).apply { marginEnd = dp(8f) }
                            setImageDrawable(ProviderLogoDrawable(sub.provider, p.textPrimary))
                        },
                    )
                    topRow.addView(
                        TextView(context).apply {
                            text = sub.provider
                            textSize = 13f
                            typeface = fontSemibold
                            setTextColor(p.textPrimary)
                        },
                    )
                    topRow.addView(
                        TextView(context).apply {
                            text = sub.planLabel
                            textSize = 10.5f
                            typeface = fontMedium
                            setTextColor(p.textMuted)
                            setPadding(dp(6f), 0, dp(6f), 0)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                    )
                    val pctColor = when {
                        !sub.authenticated || !sub.isEnabled -> p.textMuted
                        !sub.hasQuotaWindow -> p.accent
                        sub.windowRemainingPercent <= 20 -> p.danger
                        sub.windowRemainingPercent <= 45 -> p.warning
                        else -> p.accent
                    }
                    val hasMultiWindows = sub.authenticated && sub.isEnabled && sub.hasQuotaWindow && sub.quotaWindows.isNotEmpty()
                    if (!hasMultiWindows) {
                        topRow.addView(
                            TextView(context).apply {
                                text = when {
                                    !sub.authenticated -> "未登录"
                                    !sub.isEnabled -> "已停用"
                                    !sub.hasQuotaWindow -> "按需"
                                    else -> "${sub.windowRemainingPercent}%"
                                }
                                textSize = 12f
                                typeface = fontSemibold
                                fontFeatureSettings = "tnum"
                                includeFontPadding = false
                                setTextColor(pctColor)
                            },
                        )
                    }
                    itemCol.addView(topRow)

                    if (hasMultiWindows) {
                        sub.quotaWindows.forEach { win ->
                            val winColor = when {
                                win.remainingPercent <= 20 -> p.danger
                                win.remainingPercent <= 45 -> p.warning
                                else -> p.accent
                            }
                            val winHead = LinearLayout(context).apply {
                                orientation = HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            winHead.addView(
                                TextView(context).apply {
                                    text = win.label
                                    textSize = 11f
                                    typeface = fontMedium
                                    setTextColor(p.textSecondary)
                                },
                                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                            )
                            if (win.resetLabel.isNotBlank()) {
                                winHead.addView(
                                    TextView(context).apply {
                                        text = win.resetLabel
                                        textSize = 10.5f
                                        typeface = fontRegular
                                        setTextColor(p.textMuted)
                                    },
                                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                        marginEnd = dp(6f)
                                    },
                                )
                            }
                            winHead.addView(
                                TextView(context).apply {
                                    text = "${win.remainingPercent}%"
                                    textSize = 11.5f
                                    typeface = fontSemibold
                                    fontFeatureSettings = "tnum"
                                    includeFontPadding = false
                                    setTextColor(winColor)
                                },
                            )
                            itemCol.addView(
                                winHead,
                                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                    topMargin = dp(5f)
                                },
                            )

                            val winTrack = LinearLayout(context).apply {
                                orientation = HORIZONTAL
                                background = roundedBg(p.bgElevated, dpF(3f))
                            }
                            val winPct = win.remainingPercent.coerceIn(0, 100).toFloat()
                            if (winPct > 0f) {
                                winTrack.addView(
                                    View(context).apply { background = roundedBg(winColor, dpF(3f)) },
                                    LayoutParams(0, LayoutParams.MATCH_PARENT, winPct),
                                )
                            }
                            if (100f - winPct > 0f) {
                                winTrack.addView(
                                    View(context),
                                    LayoutParams(0, LayoutParams.MATCH_PARENT, 100f - winPct),
                                )
                            }
                            itemCol.addView(
                                winTrack,
                                LayoutParams(LayoutParams.MATCH_PARENT, dp(4.5f)).apply {
                                    topMargin = dp(3f)
                                    bottomMargin = dp(2f)
                                },
                            )
                        }
                    } else {
                        val barTrack = LinearLayout(context).apply {
                            orientation = HORIZONTAL
                            background = roundedBg(p.bgElevated, dpF(3f))
                        }
                        val pct = when {
                            !sub.authenticated || !sub.isEnabled -> 0f
                            !sub.hasQuotaWindow -> 100f
                            else -> sub.windowRemainingPercent.coerceIn(0, 100).toFloat()
                        }
                        if (pct > 0f) {
                            barTrack.addView(
                                View(context).apply { background = roundedBg(pctColor, dpF(3f)) },
                                LayoutParams(0, LayoutParams.MATCH_PARENT, pct),
                            )
                        }
                        if (100f - pct > 0f) {
                            barTrack.addView(
                                View(context),
                                LayoutParams(0, LayoutParams.MATCH_PARENT, 100f - pct),
                            )
                        }
                        itemCol.addView(
                            barTrack,
                            LayoutParams(LayoutParams.MATCH_PARENT, dp(4.5f)).apply {
                                topMargin = dp(5f)
                                bottomMargin = dp(4f)
                            },
                        )
                        itemCol.addView(
                            TextView(context).apply {
                                text = sub.windowResetLabel
                                textSize = 11f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                            },
                        )
                    }
                    rowsCol.addView(itemCol)
                    if (idx < visibleSubs.lastIndex) {
                        rowsCol.addView(makeDivider(context, p.border, startMarginDp = 8f))
                    }
                }
            }

            val headerRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8f), dp(4f), dp(8f), dp(10f))
            }
            headerRow.addView(
                TextView(context).apply {
                    text = "用量"
                    textSize = 14.5f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
            )
            headerRow.addView(
                TextView(context).apply {
                    text = activeHost?.name ?: "主机"
                    textSize = 10.5f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                    background = roundedBg(p.bgElevated, dpF(8f))
                    setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
                    maxLines = 1
                    maxWidth = dp(116f)
                    ellipsize = TextUtils.TruncateAt.END
                },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(7f)
                },
            )
            headerRow.addView(View(context), LayoutParams(0, 1, 1f))

            val refreshIcon = ImageView(context).apply {
                layoutParams = LayoutParams(dp(13f), dp(13f)).apply { marginEnd = dp(4f) }
                setImageDrawable(AppIconDrawable(AppIcon.REFRESH, p.accent, dpF(1.9f)))
            }
            val refreshBtn = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(
                    ColorUtils.setAlphaComponent(p.accent, if (p.isDark) 34 else 20),
                    dpF(9f),
                )
                setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                setOnClickListener {
                    HapticsEngine.confirmAction(it)
                    refreshIcon.animate().cancel()
                    refreshIcon.rotation = 0f
                    refreshIcon.animate().rotationBy(360f).setDuration(360L).start()
                    Toast.makeText(context, "正在同步订阅用量…", Toast.LENGTH_SHORT).show()
                    AppStore.refreshHostSubscriptionsAsync { ok, count ->
                        post {
                            rebuildUsageRows()
                            val msg = if (ok) "已同步 $count 条订阅用量" else "未能连接宿主机，当前显示本地缓存"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            refreshBtn.addView(refreshIcon)
            refreshBtn.addView(
                TextView(context).apply {
                    text = "刷新"
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.accent)
                },
            )
            headerRow.addView(refreshBtn)
            card.addView(headerRow)

            rebuildUsageRows()
            unsubscribeUsage = AppStore.subscribe {
                card.post { rebuildUsageRows() }
            }
            val usageScroll = object : ScrollView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val capped = MeasureSpec.makeMeasureSpec(dp(340f), MeasureSpec.AT_MOST)
                    super.onMeasure(widthMeasureSpec, capped)
                }
            }.apply {
                isVerticalScrollBarEnabled = true
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(14f))
                addView(rowsCol)
            }
            card.addView(usageScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

            card.addView(makeDivider(context, p.border, startMarginDp = 8f))
            val manageRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8f), dp(10f), dp(8f), dp(6f))
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    dismiss()
                    AppStore.openSettings(SettingsRoute.SUBSCRIPTIONS)
                    onCloseRequested()
                }
            }
            manageRow.addView(
                TextView(context).apply {
                    text = "进入完整设置管理"
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.accent)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            manageRow.addView(
                ImageView(context).apply {
                    layoutParams = LayoutParams(dp(14f), dp(14f))
                    setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.accent, dpF(1.9f)))
                },
            )
            card.addView(manageRow)

            card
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
                    text = "主机"
                    textSize = 14.5f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            headerRow.addView(
                TextView(context).apply {
                    text = "+ 添加电脑"
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.accent)
                    background = roundedBg(
                        ColorUtils.setAlphaComponent(p.accent, if (p.isDark) 34 else 20),
                        dpF(9f),
                    )
                    setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                    setOnClickListener {
                        HapticsEngine.selectionTick(it)
                        dismiss()
                        MonochromeDialog.showManualAddressDialog(context) { endpoint ->
                            MiloToast.show(context, "正在连接…")
                            AppStore.connectHostOrOffer(
                                hostOrUrl = endpoint,
                                onPendingApproval = { hostName ->
                                    MiloToast.show(context, "请在电脑「$hostName」上点「允许」")
                                },
                            ) { _, msg ->
                                MiloToast.show(context, msg)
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
                        setOnClickListener {
                            if (AppStore.selectHostDevice(dev.id)) {
                                HapticsEngine.confirmAction(it)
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
                        text = dev.statusLabel
                        textSize = 11.5f
                        typeface = fontRegular
                        fontFeatureSettings = "tnum"
                        setTextColor(
                            when {
                                dev.isCurrent -> p.accent
                                dev.statusLabel.startsWith("秒切就绪") -> 0xFF10B981.toInt()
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
                        text = if (dev.isCurrent) "当前" else "切换"
                        textSize = 10.5f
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
                    setOnClickListener {
                        HapticsEngine.destructiveWarning(it)
                        dismiss()
                        MonochromeDialog.showConfirmDestructive(
                            context = context,
                            title = "移除其他电脑",
                            message = "将移除除当前外已保存的其他电脑记录。",
                            confirmLabel = "移除",
                        ) {
                            val removed = AppStore.signOutOtherDevices()
                            Toast.makeText(context, "已移除 $removed 台其他电脑", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                signOutRow.addView(
                    TextView(context).apply {
                        text = "移除其他电脑"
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
                    HapticsEngine.selectionTick(it)
                    dismiss()
                    AppStore.openSettings(SettingsRoute.HOSTS)
                    onCloseRequested()
                }
            }
            manageHostRow.addView(
                TextView(context).apply {
                    text = "连接设置"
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
                o is DrawerRow.TaskSearchRow && n is DrawerRow.TaskSearchRow -> o.task.id == n.task.id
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
            is DrawerRow.TaskSearchRow -> 4
            is DrawerRow.SessionRow -> 5
            is DrawerRow.EmptyHint -> 6
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                0 -> NavEntryHolder(LinearLayout(parent.context))
                1 -> NavDividerHolder(FrameLayout(parent.context))
                2 -> SectionHolder(LinearLayout(parent.context))
                3 -> ProjectHolder(LinearLayout(parent.context))
                4 -> TaskSearchHolder(LinearLayout(parent.context))
                5 -> SessionHolder(LinearLayout(parent.context))
                else -> EmptyHolder(TextView(parent.context))
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is DrawerRow.NavEntryRow -> (holder as NavEntryHolder).bind(row)
                is DrawerRow.NavDivider -> (holder as NavDividerHolder).bind()
                is DrawerRow.SectionHeader -> (holder as SectionHolder).bind(row)
                is DrawerRow.ProjectRow -> (holder as ProjectHolder).bind(row)
                is DrawerRow.TaskSearchRow -> (holder as TaskSearchHolder).bind(row)
                is DrawerRow.SessionRow -> (holder as SessionHolder).bind(row)
                is DrawerRow.EmptyHint -> (holder as EmptyHolder).bind(row)
            }
        }
    }

    private inner class NavEntryHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val iconView = ImageView(context)
        private val titleView = TextView(context).apply {
            textSize = 14.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val activityBadge = ActivityStatusView(context)
        private val badgeView = TextView(context).apply {
            textSize = 11.5f
            typeface = fontRegular
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        private val chevronView = ImageView(context)
        private val chevronSlot = FrameLayout(context).apply {
            addView(chevronView, FrameLayout.LayoutParams(dp(15f), dp(15f), Gravity.CENTER))
        }

        init {
            root.orientation = HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(2f)
            }
            root.setPadding(dp(10f), dp(10.5f), dp(4f), dp(10.5f))

            root.addView(iconView, LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(10f) })
            root.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            root.addView(
                activityBadge,
                LayoutParams(dp(12.5f), dp(12.5f)).apply { marginStart = dp(6f) },
            )
            root.addView(
                badgeView,
                LayoutParams(dp(20f), LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(6f)
                    marginEnd = dp(2f)
                },
            )
            root.addView(chevronSlot, LayoutParams(dp(28f), dp(28f)))
        }

        fun bind(row: DrawerRow.NavEntryRow) {
            val p = AppStore.palette
            root.background = if (row.isActive) roundedBg(p.bgElevated, dpF(11f)) else null
            iconView.setImageDrawable(AppIconDrawable(row.icon, p.textPrimary, dpF(1.85f)))
            titleView.text = row.title
            titleView.typeface = if (row.isActive) fontSemibold else fontMedium
            titleView.setTextColor(p.textPrimary)
            activityBadge.bind(row.activityState, p)
            badgeView.text = row.badge
            badgeView.setTextColor(p.textMuted)
            chevronView.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.8f)))

            root.setOnClickListener {
                HapticsEngine.selectionTick(it)
                if (row.id == "nav_projects") {
                    AppStore.openProjectsHub()
                } else if (row.id == "nav_tasks") {
                    AppStore.openScheduledTasks()
                }
            }
        }
    }

    private inner class NavDividerHolder(val root: FrameLayout) : RecyclerView.ViewHolder(root) {
        private val line = View(context)

        init {
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            root.setPadding(dp(10f), dp(6f), dp(10f), dp(2f))
            root.addView(line, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)))
        }

        fun bind() {
            line.setBackgroundColor(AppStore.palette.border)
        }
    }

    private inner class TaskSearchHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val iconView = ImageView(context)
        private val titleView = TextView(context).apply {
            textSize = 14f
            typeface = fontMedium
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val metaView = TextView(context).apply {
            textSize = 11f
            typeface = fontRegular
            maxLines = 1
        }
        private val col = LinearLayout(context).apply { orientation = VERTICAL }

        init {
            root.orientation = HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(2f)
            }
            root.setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
            col.addView(titleView)
            col.addView(metaView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2f) })
            root.addView(iconView, LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(10f) })
            root.addView(col, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }

        fun bind(row: DrawerRow.TaskSearchRow) {
            val p = AppStore.palette
            val task = row.task
            iconView.setImageDrawable(
                AppIconDrawable(AppIcon.CLOCK, if (task.isEnabled) p.accent else p.textMuted, dpF(1.8f)),
            )
            titleView.text = task.title
            titleView.setTextColor(p.textPrimary)
            val timePart = if (task.cadence == com.nexusai.app.model.TaskRepeatCadence.FOUR_HOURS) {
                ""
            } else {
                " · ${task.timeLabel}"
            }
            metaView.text = "${task.cadence.label}$timePart · ${if (task.isEnabled) "已启用" else "已暂停"}"
            metaView.setTextColor(p.textMuted)
            root.setOnClickListener {
                HapticsEngine.selectionTick(it)
                if (isSearchModeActive) {
                    searchInput.clearFocus()
                    requestFocus()
                    hideIme()
                }
                AppStore.openScheduledTasks()
            }
        }
    }

    private inner class SectionHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val titleView = TextView(context).apply {
            textSize = 11.5f
            typeface = fontMedium
        }
        private val badgeView = TextView(context).apply {
            textSize = 11.5f
            typeface = fontRegular
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        init {
            root.orientation = HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            root.setPadding(dp(10f), dp(14f), dp(4f), dp(6f))
            root.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            root.addView(
                badgeView,
                LayoutParams(dp(20f), LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(30f)
                },
            )
        }

        fun bind(row: DrawerRow.SectionHeader) {
            val p = AppStore.palette
            titleView.text = row.title
            titleView.setTextColor(p.textMuted)
            badgeView.text = row.badge
            badgeView.setTextColor(p.textMuted)
        }
    }

    private inner class ProjectHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        private val folderView = ImageView(context)
        private val nameView = TextView(context).apply {
            textSize = 14.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val activityBadge = ActivityStatusView(context)
        private val pinIcon = ImageView(context)
        private val countView = TextView(context).apply {
            textSize = 11.5f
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
                bottomMargin = dp(2f)
            }
            root.setPadding(dp(10f), dp(9.5f), dp(4f), dp(9.5f))

            root.addView(folderView, LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(10f) })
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
                LayoutParams(dp(20f), LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(2f)
                },
            )
            root.addView(moreBtn, LayoutParams(dp(28f), dp(28f)))
        }

        fun bind(row: DrawerRow.ProjectRow) {
            val p = AppStore.palette
            val proj = row.project
            root.scaleX = 1f
            root.scaleY = 1f
            root.background = if (row.isActive) roundedBg(p.bgElevated, dpF(11f)) else null
            folderView.setImageDrawable(AppIconDrawable(AppIcon.FOLDER, proj.accentColor, dpF(1.85f)))
            nameView.text = proj.name
            nameView.typeface = if (row.isActive) fontMedium else fontRegular
            nameView.setTextColor(if (row.isActive) p.textPrimary else p.textSecondary)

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
                val baseColor = p.bgElevated
                val highlight: GradientDrawable = roundedBg(baseColor, dpF(11f)).apply {
                    if (!row.isActive) alpha = 0
                }
                root.background = highlight
                val pressedColor = if (p.isDark) 0xFF2B2C38.toInt() else 0xFFE3E4EC.toInt()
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
                            root.background = if (row.isActive) roundedBg(p.bgElevated, dpF(11f)) else null
                        }
                        root.scaleX = 1f
                        root.scaleY = 1f
                        onDone?.invoke()
                    },
                )
            }

            moreBtn.setOnClickListener { btn ->
                HapticsEngine.selectionTick(btn)
                openMenu(anchor = btn, rawX = null, rawY = null, isLongPress = false)
            }

            SessionContextMenu.attachRowLongPress(
                rowView = root,
                onTap = {
                    if (isSearchModeActive) {
                        searchInput.clearFocus()
                        requestFocus()
                        hideIme()
                    }
                    AppStore.openProjectOverview(proj.id, fromProjectsHub = false)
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
            textSize = 14f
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
            textSize = 11f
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
                bottomMargin = dp(2f)
            }
            root.setPadding(dp(10f), dp(9f), dp(4f), dp(9f))

            textCol.addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            textCol.addView(
                metaView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2f)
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
                LayoutParams(dp(28f), dp(28f)),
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
            root.background = if (row.isActive) roundedBg(p.bgElevated, dpF(11f)) else null

            titleView.text = sess.title
            titleView.typeface = if (row.isActive) fontMedium else fontRegular
            titleView.setTextColor(if (row.isActive) p.textPrimary else p.textSecondary)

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
            val forkPrefix = if (sess.forkedFromLabel != null) "分叉 · " else ""
            val draftClean = sess.draftText.replace('\n', ' ').trim()
            if (draftClean.isNotEmpty()) {
                metaView.text = "${scopePrefix}草稿 · $draftClean"
                metaView.setTextColor(p.accent)
            } else {
                metaView.text = "$scopePrefix$forkPrefix${row.timeLabel}"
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
                val baseColor = p.bgElevated
                val highlight: GradientDrawable = roundedBg(baseColor, dpF(11f)).apply {
                    if (!row.isActive) alpha = 0
                }
                root.background = highlight
                val pressedColor = if (p.isDark) 0xFF2B2C38.toInt() else 0xFFE3E4EC.toInt()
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
                            root.background = if (row.isActive) roundedBg(p.bgElevated, dpF(11f)) else null
                        }
                        root.scaleX = 1f
                        root.scaleY = 1f
                        onDone?.invoke()
                    },
                )
            }

            moreBtn.setOnClickListener { btn ->
                HapticsEngine.selectionTick(btn)
                openMenu(anchor = btn, rawX = null, rawY = null, isLongPress = false)
            }

            SessionContextMenu.attachRowLongPress(
                rowView = root,
                onTap = {
                    val activeQuery = searchQuery
                    if (isSearchModeActive) {
                        searchInput.clearFocus()
                        requestFocus()
                        hideIme()
                        if (activeQuery.isNotBlank() && sess.messages.any { msg ->
                                msg.text.contains(activeQuery, ignoreCase = true) ||
                                    (msg.codeSnippet?.contains(activeQuery, ignoreCase = true) == true)
                            }
                        ) {
                            AppStore.pendingInChatSearchQuery = activeQuery
                        }
                    }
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
            textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            textView.typeface = fontRegular
            textView.setPadding(dp(10f), dp(6f), dp(10f), dp(8f))
        }

        fun bind(row: DrawerRow.EmptyHint) {
            textView.text = row.text
            textView.setTextColor(AppStore.palette.textMuted)
        }
    }
}
