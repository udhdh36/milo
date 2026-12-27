package com.nexusai.app.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.AttachmentMediaPreview
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.MiniProgramItem
import com.nexusai.app.model.PinnableTile
import com.nexusai.app.model.PluginExtension
import com.nexusai.app.model.ProjectItem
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
import com.nexusai.app.model.WorkspaceSearchResult
import com.nexusai.app.model.ensureReadableAccentArgb
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.BottomFadeScrimView
import com.nexusai.app.ui.miniprogram.localizedCategory
import com.nexusai.app.ui.miniprogram.localizedName
import com.nexusai.app.ui.miniprogram.localizedSummary

private sealed class GlobalSearchRow {
    data class SectionHeader(
        val title: String,
        val moreCategory: SearchCategory? = null,
        val showClearRecent: Boolean = false,
    ) : GlobalSearchRow()

    data class RecentQueryRow(val query: String) : GlobalSearchRow()
    data class RecentMediaStrip(val items: List<RecentMediaCardItem>) : GlobalSearchRow()
    data class ImageMiniStrip(val items: List<SearchImageHit>) : GlobalSearchRow()
    data class ImageGridPair(val left: SearchImageHit, val right: SearchImageHit?) : GlobalSearchRow()
    data class ChatRow(val session: ChatSession, val snippet: String?, val scopeTag: String?) : GlobalSearchRow()
    data class BotContactRow(val bot: BotContact) : GlobalSearchRow()
    data class BotMessageRow(val hit: SearchBotMessageHit) : GlobalSearchRow()
    data class DocumentRow(val hit: SearchDocumentHit) : GlobalSearchRow()
    data class ProjectRow(val project: ProjectItem, val sessionCount: Int) : GlobalSearchRow()
    data class TaskRow(val task: ScheduledTaskItem) : GlobalSearchRow()
    data class MiniProgramRow(val miniProgram: MiniProgramItem) : GlobalSearchRow()
    data class ToolRow(val hit: SearchToolHit) : GlobalSearchRow()
    data class EmptyState(val category: SearchCategory, val query: String) : GlobalSearchRow()
}

/**
 * Full-screen unified global search overlay anchored to the bottom IME-synced search pill.
 * Supports 9 non-overlapping categories: 全部 / 聊天 / Bot / 图像 / 文档 / 项目 / 任务 / 小程序 / 工具.
 */
class GlobalSearchOverlayView(
    context: Context,
    private val onDismissed: () -> Unit,
    private val onResultNavigated: () -> Unit = {},
    private val onOpenCreateProject: () -> Unit,
    private val onOpenCreateTask: () -> Unit,
    private val onOpenPluginVault: () -> Unit,
) : FrameLayout(context) {

    var isOpen: Boolean = false
        private set

    private var topSafeInsetPx = 0
    private var navBottomInsetPx = 0
    private var imeBottomInsetPx = 0

    private var queryText: String = ""
    private var activeCategory: SearchCategory = SearchCategory.ALL
    private var filterOptions: SearchFilterOptions = SearchFilterOptions()
    private var lastSearchResult: WorkspaceSearchResult = WorkspaceSearchResult()
    private var rows: List<GlobalSearchRow> = emptyList()
    private var suppressTextWatcher = false

    private val searchGeneration = AtomicInteger(0)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingSearchRunnable: Runnable? = null

    private companion object {
        private const val SEARCH_DEBOUNCE_MS = 120L
        private val searchExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "milo-global-search").apply { isDaemon = true }
        }
    }

    // Top Category Bar (visible only when query is non-empty)
    private val topCategoryBar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        clipChildren = false
        clipToPadding = false
    }
    private val filterBtnIcon = ImageView(context)
    private val filterActiveDot = View(context).apply {
        visibility = View.GONE
    }
    private val filterBtn = FrameLayout(context).apply {
        isClickable = true
        isFocusable = true
        contentDescription = L("筛选", "Filter")
        addView(filterBtnIcon, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        addView(
            filterActiveDot,
            LayoutParams(dp(6.5f), dp(6.5f), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(8f)
                marginEnd = dp(8f)
            },
        )
    }
    private val categoryStripRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val categoryScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipToPadding = false
        addView(categoryStripRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }
    private val categoryTabViews = linkedMapOf<SearchCategory, TextView>()
    private val topBarDivider = View(context)

    // Results List
    private val recyclerView = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        clipToPadding = false
        clipChildren = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        itemAnimator = null
    }

    // Bottom Scrim + Floating Input Bar (sits right above keyboard)
    private val bottomScrim = BottomFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
        featherHeightDp = 32f
        maxAlpha = 1f
    }
    private val bottomBarRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val inputPill = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(15f), 0, dp(6f), 0)
    }
    private val inputSearchIcon = ImageView(context)
    private val searchInput = EditText(context).apply {
        if (Build.VERSION.SDK_INT >= 34) {
            isAutoHandwritingEnabled = false
        }
        hint = L("搜索", "Search")
        textSize = 15.5f
        typeface = fontRegular
        background = null
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setPadding(dp(10f), 0, dp(4f), 0)
    }
    private val clearInputIcon = ImageView(context)
    private val clearInputBtn = FrameLayout(context).apply {
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        contentDescription = L("清空搜索", "Clear search")
        addView(clearInputIcon, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
    }
    private val closeIcon = ImageView(context)
    private val closeBtn = FrameLayout(context).apply {
        isClickable = true
        isFocusable = true
        contentDescription = L("关闭搜索", "Close search")
        addView(closeIcon, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
    }

    private val adapter = SearchAdapter()

    init {
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        clipChildren = false
        clipToPadding = false

        SearchCategory.entries.forEachIndexed { idx, cat ->
            val tab = TextView(context).apply {
                text = cat.label
                textSize = 14f
                setPadding(dp(13f), dp(7f), dp(13f), dp(7f))
                setOnClickListener {
                    selectCategory(cat)
                }
            }
            categoryTabViews[cat] = tab
            categoryStripRow.addView(
                tab,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) marginStart = dp(4f)
                },
            )
        }

        topCategoryBar.addView(
            filterBtn,
            LinearLayout.LayoutParams(dp(40f), dp(38f)).apply {
                marginStart = dp(10f)
                marginEnd = dp(4f)
            },
        )
        topCategoryBar.addView(
            categoryScroll,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        categoryStripRow.setPadding(0, 0, dp(16f), 0)

        inputPill.addView(inputSearchIcon, LinearLayout.LayoutParams(dp(18f), dp(18f)))
        inputPill.addView(searchInput, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        inputPill.addView(clearInputBtn, LinearLayout.LayoutParams(dp(36f), dp(36f)))

        bottomBarRow.addView(inputPill, LinearLayout.LayoutParams(0, dp(48f), 1f))
        bottomBarRow.addView(
            closeBtn,
            LinearLayout.LayoutParams(dp(48f), dp(48f)).apply { marginStart = dp(10f) },
        )

        recyclerView.adapter = adapter
        recyclerView.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING && searchInput.hasFocus()) {
                        hideIme()
                    }
                }
            },
        )

        addView(recyclerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(topCategoryBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
        addView(topBarDivider, LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1), Gravity.TOP))
        addView(bottomScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(
            bottomBarRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                marginStart = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
                marginEnd = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
            },
        )

        filterBtn.setOnClickListener {
            showFilterPopover()
        }
        clearInputBtn.setOnClickListener {
            searchInput.setText("")
            searchInput.requestFocus()
            showIme()
        }
        closeBtn.setOnClickListener {
            close(animate = true)
        }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                if (queryText.isNotBlank()) {
                    AppStore.recordRecentSearch(queryText)
                }
                hideIme()
                true
            } else {
                false
            }
        }
        searchInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (suppressTextWatcher) return
                    queryText = s?.toString()?.trim().orEmpty()
                    scheduleAsyncRefresh(
                        debounceMs = if (queryText.isEmpty()) 0L else SEARCH_DEBOUNCE_MS,
                        scrollToTop = true,
                    )
                }
            },
        )

        topCategoryBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyLayoutInsets()
        }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncBottomScrimAnchor()
        }
        applyTheme()
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            applyLayoutInsets()
        }
    }

    fun onImeFrame(imeBottomPx: Int, navBottomPx: Int) {
        val changed = imeBottomInsetPx != imeBottomPx || navBottomInsetPx != navBottomPx
        imeBottomInsetPx = imeBottomPx
        navBottomInsetPx = navBottomPx
        if (changed || isOpen) {
            applyBottomBarPosition()
            applyLayoutInsets()
        }
    }

    fun open(initialQuery: String = "", initialCategory: SearchCategory = SearchCategory.ALL) {
        AnchoredPopover.dismissAll()
        val wasOpen = isOpen
        isOpen = true
        activeCategory = initialCategory
        filterOptions = SearchFilterOptions()
        suppressTextWatcher = true
        searchInput.setText(initialQuery)
        searchInput.setSelection(initialQuery.length)
        suppressTextWatcher = false
        queryText = initialQuery.trim()

        visibility = View.VISIBLE
        applyTheme()
        applyBottomBarPosition()
        refresh()
        recyclerView.scrollToPosition(0)

        if (!wasOpen) {
            animate().cancel()
            alpha = 0f
            translationY = dpF(14f)
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(MiloMotion.STANDARD_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .withEndAction {
                    alpha = 1f
                    translationY = 0f
                }
                .start()
        }
        searchInput.post {
            if (!isOpen) return@post
            searchInput.requestFocus()
            showIme()
        }
    }

    fun close(animate: Boolean = true): Boolean {
        if (!isOpen && visibility != View.VISIBLE) return false
        isOpen = false
        cancelPendingSearch()
        AnchoredPopover.dismissAll()
        hideIme()
        searchInput.clearFocus()
        animate().cancel()
        if (animate) {
            animate()
                .alpha(0f)
                .translationY(dpF(10f))
                .setDuration(MiloMotion.QUICK_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .withEndAction {
                    if (!isOpen) {
                        visibility = View.GONE
                        alpha = 1f
                        translationY = 0f
                        onDismissed()
                    }
                }
                .start()
        } else {
            visibility = View.GONE
            alpha = 1f
            translationY = 0f
            onDismissed()
        }
        return true
    }

    private fun selectCategory(cat: SearchCategory) {
        if (activeCategory == cat) return
        activeCategory = cat
        refresh()
        recyclerView.scrollToPosition(0)
        scrollActiveCategoryIntoView()
    }

    private fun scrollActiveCategoryIntoView() {
        val tab = categoryTabViews[activeCategory] ?: return
        categoryScroll.post {
            val targetX = (tab.left - (categoryScroll.width - tab.width) / 2).coerceAtLeast(0)
            categoryScroll.smoothScrollTo(targetX, 0)
        }
    }

    private fun showIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideIme() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun applyBottomBarPosition() {
        val bottomFloor = maxOf(imeBottomInsetPx, navBottomInsetPx)
        val lift = bottomFloor + dpF(10f)
        bottomBarRow.translationY = -lift
        syncBottomScrimAnchor()
    }

    private fun syncBottomScrimAnchor() {
        val h = height
        if (h <= 0) return
        val barH = bottomBarRow.height.takeIf { it > 0 } ?: dp(48f)
        val anchor = h + bottomBarRow.translationY - barH - dpF(6f)
        bottomScrim.updateAnchorTop(anchor)
    }

    private fun applyLayoutInsets() {
        val showCats = queryText.isNotEmpty()
        topCategoryBar.setPadding(0, topSafeInsetPx + dp(6f), 0, dp(8f))
        val topBarH = if (showCats) {
            topCategoryBar.height.takeIf { it > 0 } ?: (topSafeInsetPx + dp(52f))
        } else {
            topSafeInsetPx + dp(12f)
        }
        (topBarDivider.layoutParams as? LayoutParams)?.let { lp ->
            if (lp.topMargin != topBarH) {
                lp.topMargin = topBarH
                topBarDivider.layoutParams = lp
            }
        }
        topBarDivider.visibility = if (showCats) View.VISIBLE else View.GONE

        val bottomPad = maxOf(imeBottomInsetPx, navBottomInsetPx) + dp(78f)
        if (recyclerView.paddingTop != topBarH || recyclerView.paddingBottom != bottomPad) {
            recyclerView.setPadding(0, topBarH, 0, bottomPad)
        }
    }

    fun applyTheme() {
        val p = AppStore.palette
        setBackgroundColor(p.bgChat)
        topCategoryBar.setBackgroundColor(p.bgChat)
        topBarDivider.setBackgroundColor(p.border)
        bottomScrim.baseColor = p.bgChat

        val stroke = dp(0.75f).coerceAtLeast(1)
        val pillStroke = p.borderStrong
        inputPill.background = roundedBg(
            fillColor = p.composerBg,
            radiusPx = dpF(24f),
            strokeWidthPx = stroke,
            strokeColor = pillStroke,
        )
        applySoftShadow(inputPill, 8f)
        inputSearchIcon.setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textMuted, dpF(1.9f)))
        searchInput.hint = L("搜索", "Search")
        searchInput.setTextColor(p.textPrimary)
        searchInput.setHintTextColor(p.textMuted)
        clearInputIcon.setImageDrawable(AppIconDrawable(AppIcon.CLEAR_CIRCLE, p.textMuted, dpF(1.8f)))
        clearInputBtn.contentDescription = L("清空搜索", "Clear search")
        clearInputBtn.applyPressFeedback(p, isCircle = true)

        closeBtn.background = roundedBg(
            fillColor = p.composerBg,
            radiusPx = dpF(24f),
            strokeWidthPx = stroke,
            strokeColor = pillStroke,
        )
        applySoftShadow(closeBtn, 8f)
        closeBtn.applyPressFeedback(p, isCircle = true)
        closeIcon.setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textPrimary, dpF(1.95f)))
        closeBtn.contentDescription = L("关闭搜索", "Close search")

        filterBtn.contentDescription = L("筛选", "Filter")
        filterBtn.applyPressFeedback(p, isCircle = true)
        filterBtnIcon.setImageDrawable(FilterSlidersDrawable(p.textSecondary, dpF(1.8f)))
        filterActiveDot.background = roundedBg(p.accent, dpF(4f))

        refreshCategoryTabs()
    }

    private fun refreshCategoryTabs() {
        val p = AppStore.palette
        categoryTabViews.forEach { (cat, tv) ->
            val selected = cat == activeCategory
            tv.text = cat.label
            tv.typeface = if (selected) fontSemibold else fontMedium
            tv.setTextColor(if (selected) p.textPrimary else p.textSecondary)
            tv.background = if (selected) {
                roundedBg(p.bgElevated, dpF(18f))
            } else {
                null
            }
            tv.applyPressFeedback(p, cornerRadiusDp = 18f)
        }
        filterActiveDot.visibility = if (filterOptions.hasActiveFilterFor(activeCategory)) View.VISIBLE else View.GONE
    }

    private fun cancelPendingSearch() {
        pendingSearchRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSearchRunnable = null
        searchGeneration.incrementAndGet()
    }

    override fun onDetachedFromWindow() {
        cancelPendingSearch()
        super.onDetachedFromWindow()
    }

    fun refresh() {
        scheduleAsyncRefresh(debounceMs = 0L, scrollToTop = false)
    }

    private fun scheduleAsyncRefresh(debounceMs: Long, scrollToTop: Boolean) {
        if (!isOpen && visibility != View.VISIBLE) return
        applyTheme()
        val hasQuery = queryText.isNotEmpty()
        clearInputBtn.visibility = if (hasQuery) View.VISIBLE else View.GONE
        topCategoryBar.visibility = if (hasQuery) View.VISIBLE else View.GONE
        applyLayoutInsets()

        pendingSearchRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSearchRunnable = null
        val gen = searchGeneration.incrementAndGet()
        val q = queryText
        val cat = activeCategory
        val filters = filterOptions

        val dispatch = Runnable {
            pendingSearchRunnable = null
            if (!isOpen || searchGeneration.get() != gen) return@Runnable
            val corpus = AppStore.captureSearchCorpusSnapshot()
            searchExecutor.execute {
                if (searchGeneration.get() != gen) return@execute
                val (res, computedRows) = buildRowsFromCorpus(q, cat, filters, corpus)
                if (searchGeneration.get() != gen) return@execute
                mainHandler.post {
                    if (!isOpen || searchGeneration.get() != gen) return@post
                    if (res != null) lastSearchResult = res
                    rows = computedRows
                    adapter.notifyDataSetChanged()
                    if (scrollToTop) {
                        recyclerView.scrollToPosition(0)
                    }
                }
            }
        }
        if (debounceMs > 0L) {
            pendingSearchRunnable = dispatch
            mainHandler.postDelayed(dispatch, debounceMs)
        } else {
            dispatch.run()
        }
    }

    private fun buildRowsFromCorpus(
        q: String,
        cat: SearchCategory,
        filters: SearchFilterOptions,
        corpus: AppStore.SearchCorpusSnapshot,
    ): Pair<WorkspaceSearchResult?, List<GlobalSearchRow>> {
        val next = mutableListOf<GlobalSearchRow>()
        val projectNameById = HashMap<String, String>(corpus.projects.size)
        for (proj in corpus.projects) {
            projectNameById[proj.id] = proj.name
        }
        if (q.isEmpty()) {
            val recents = corpus.recentSearches
            if (recents.isNotEmpty()) {
                next.add(GlobalSearchRow.SectionHeader(L("最近搜索", "Recent Searches"), showClearRecent = true))
                recents.take(6).forEach { next.add(GlobalSearchRow.RecentQueryRow(it)) }
            }
            val recentFiles = AppStore.recentMediaAndFiles(limit = 10, corpus = corpus)
            if (recentFiles.isNotEmpty()) {
                next.add(GlobalSearchRow.SectionHeader(L("最近的文件", "Recent Files")))
                next.add(GlobalSearchRow.RecentMediaStrip(recentFiles))
            }
            if (recents.isEmpty() && recentFiles.isEmpty()) {
                val recentChats = AppStore.searchWorkspace("", SearchCategory.CHATS, filters, corpus).sessions.take(5)
                if (recentChats.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(L("最近对话", "Recent Chats")))
                    recentChats.forEach { sess ->
                        val projName = sess.projectId?.let { projectNameById[it] }
                        val lastText = corpus.sessionMessages[sess.id]?.lastOrNull { it.text.isNotBlank() }?.text
                        next.add(GlobalSearchRow.ChatRow(sess, lastText, projName))
                    }
                }
            }
            return null to next
        }

        val res = AppStore.searchWorkspace(q, cat, filters, corpus)

        if (res.isEmpty) {
            next.add(GlobalSearchRow.EmptyState(cat, q))
            return res to next
        }

        val projectSessionCounts = HashMap<String, Int>(corpus.projects.size)
        for (sess in corpus.sessions) {
            val pid = sess.projectId
            if (!sess.isArchived && sess.parentSessionId == null && pid != null) {
                projectSessionCounts[pid] = (projectSessionCounts[pid] ?: 0) + 1
            }
        }
        fun projectSessionCount(projId: String): Int = projectSessionCounts[projId] ?: 0

        when (cat) {
            SearchCategory.ALL -> {
                if (res.sessions.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(SearchCategory.CHATS.label, moreCategory = if (res.sessions.size > 3) SearchCategory.CHATS else null))
                    res.sessions.take(3).forEach { sess ->
                        val projName = sess.projectId?.let { projectNameById[it] }
                        next.add(GlobalSearchRow.ChatRow(sess, res.sessionSnippets[sess.id], projName))
                    }
                }
                if (res.bots.isNotEmpty() || res.botMessages.isNotEmpty()) {
                    val more = if (res.bots.size + res.botMessages.size > 4) SearchCategory.BOTS else null
                    next.add(GlobalSearchRow.SectionHeader(SearchCategory.BOTS.label, moreCategory = more))
                    res.bots.take(2).forEach { next.add(GlobalSearchRow.BotContactRow(it)) }
                    res.botMessages.take(2).forEach { next.add(GlobalSearchRow.BotMessageRow(it)) }
                }
                if (res.images.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(SearchCategory.IMAGES.label, moreCategory = if (res.images.size > 3) SearchCategory.IMAGES else null))
                    next.add(GlobalSearchRow.ImageMiniStrip(res.images.take(3)))
                }
                if (res.documents.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(SearchCategory.DOCUMENTS.label, moreCategory = if (res.documents.size > 3) SearchCategory.DOCUMENTS else null))
                    res.documents.take(3).forEach { next.add(GlobalSearchRow.DocumentRow(it)) }
                }
                if (res.projects.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(SearchCategory.PROJECTS.label, moreCategory = if (res.projects.size > 3) SearchCategory.PROJECTS else null))
                    res.projects.take(3).forEach { next.add(GlobalSearchRow.ProjectRow(it, projectSessionCount(it.id))) }
                }
                if (res.scheduledTasks.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(SearchCategory.TASKS.label, moreCategory = if (res.scheduledTasks.size > 3) SearchCategory.TASKS else null))
                    res.scheduledTasks.take(3).forEach { next.add(GlobalSearchRow.TaskRow(it)) }
                }
                if (res.miniPrograms.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(SearchCategory.MINI_PROGRAMS.label, moreCategory = if (res.miniPrograms.size > 3) SearchCategory.MINI_PROGRAMS else null))
                    res.miniPrograms.take(3).forEach { next.add(GlobalSearchRow.MiniProgramRow(it)) }
                }
                if (res.tools.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(SearchCategory.TOOLS.label, moreCategory = if (res.tools.size > 3) SearchCategory.TOOLS else null))
                    res.tools.take(3).forEach { next.add(GlobalSearchRow.ToolRow(it)) }
                }
            }
            SearchCategory.CHATS -> {
                res.sessions.forEach { sess ->
                    val projName = sess.projectId?.let { projectNameById[it] }
                    next.add(GlobalSearchRow.ChatRow(sess, res.sessionSnippets[sess.id], projName))
                }
            }
            SearchCategory.BOTS -> {
                if (res.bots.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(L("Bot 队友", "Bot Teammates")))
                    res.bots.forEach { next.add(GlobalSearchRow.BotContactRow(it)) }
                }
                if (res.botMessages.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(L("聊天记录", "Chat Messages")))
                    res.botMessages.forEach { next.add(GlobalSearchRow.BotMessageRow(it)) }
                }
            }
            SearchCategory.IMAGES -> {
                res.images.chunked(2).forEach { pair ->
                    next.add(GlobalSearchRow.ImageGridPair(pair[0], pair.getOrNull(1)))
                }
            }
            SearchCategory.DOCUMENTS -> {
                res.documents.forEach { next.add(GlobalSearchRow.DocumentRow(it)) }
            }
            SearchCategory.PROJECTS -> {
                res.projects.forEach { next.add(GlobalSearchRow.ProjectRow(it, projectSessionCount(it.id))) }
            }
            SearchCategory.TASKS -> {
                res.scheduledTasks.forEach { next.add(GlobalSearchRow.TaskRow(it)) }
            }
            SearchCategory.MINI_PROGRAMS -> {
                res.miniPrograms.forEach { next.add(GlobalSearchRow.MiniProgramRow(it)) }
            }
            SearchCategory.TOOLS -> {
                val studios = res.tools.filter { it.kind == SearchToolKind.STUDIO }
                val plugs = res.tools.filter { it.kind == SearchToolKind.PLUGIN }
                if (studios.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(L("工作台", "Studios")))
                    studios.forEach { next.add(GlobalSearchRow.ToolRow(it)) }
                }
                if (plugs.isNotEmpty()) {
                    next.add(GlobalSearchRow.SectionHeader(L("扩展插件", "Plugins")))
                    plugs.forEach { next.add(GlobalSearchRow.ToolRow(it)) }
                }
            }
        }
        return res to next
    }

    private fun showFilterPopover() {
        hideIme()
        AnchoredPopover.show(
            context = context,
            anchorView = filterBtn,
            preferredWidthDp = 224f,
        ) { dismiss ->
            val p = AppStore.palette
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(
                    fillColor = p.bgSurface,
                    radiusPx = dpF(MiloRadius.LG),
                    strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                    strokeColor = p.borderStrong,
                )
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                applySoftShadow(this, 16f)
            }

            fun addOption(label: String, selected: Boolean, onClick: () -> Unit) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                    if (selected) {
                        background = roundedBg(p.bgElevated, dpF(11f))
                    }
                    applyPressFeedback(p, cornerRadiusDp = 11f)
                    setOnClickListener {
                        onClick()
                        dismiss()
                        refresh()
                    }
                }
                row.addView(
                    TextView(context).apply {
                        text = label
                        textSize = 14f
                        typeface = if (selected) fontSemibold else fontRegular
                        setTextColor(p.textPrimary)
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                )
                if (selected) {
                    row.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f))
                            setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.accent, dpF(2.1f)))
                        },
                    )
                }
                card.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }

            when (activeCategory) {
                SearchCategory.IMAGES -> {
                    addOption(L("全部图像", "All Images"), filterOptions.imageScope == SearchImageScopeFilter.ALL) {
                        filterOptions = filterOptions.copy(imageScope = SearchImageScopeFilter.ALL)
                    }
                    addOption(L("仅 AI 绘画", "AI Drawings Only"), filterOptions.imageScope == SearchImageScopeFilter.STUDIO_ONLY) {
                        filterOptions = filterOptions.copy(imageScope = SearchImageScopeFilter.STUDIO_ONLY)
                    }
                    addOption(L("仅对话图片", "Chat & Bot Images"), filterOptions.imageScope == SearchImageScopeFilter.CONVERSATION_ONLY) {
                        filterOptions = filterOptions.copy(imageScope = SearchImageScopeFilter.CONVERSATION_ONLY)
                    }
                }
                SearchCategory.BOTS -> {
                    addOption(L("全部 Bot 结果", "All Bot Results"), filterOptions.botScope == SearchBotScopeFilter.ALL) {
                        filterOptions = filterOptions.copy(botScope = SearchBotScopeFilter.ALL)
                    }
                    addOption(L("仅 Bot 队友", "Bot Teammates Only"), filterOptions.botScope == SearchBotScopeFilter.CONTACTS_ONLY) {
                        filterOptions = filterOptions.copy(botScope = SearchBotScopeFilter.CONTACTS_ONLY)
                    }
                    addOption(L("仅聊天记录", "Messages Only"), filterOptions.botScope == SearchBotScopeFilter.MESSAGES_ONLY) {
                        filterOptions = filterOptions.copy(botScope = SearchBotScopeFilter.MESSAGES_ONLY)
                    }
                }
                SearchCategory.TOOLS -> {
                    addOption(L("全部工具", "All Tools"), filterOptions.toolScope == SearchToolScopeFilter.ALL) {
                        filterOptions = filterOptions.copy(toolScope = SearchToolScopeFilter.ALL)
                    }
                    addOption(L("仅工作台", "Studios Only"), filterOptions.toolScope == SearchToolScopeFilter.STUDIOS_ONLY) {
                        filterOptions = filterOptions.copy(toolScope = SearchToolScopeFilter.STUDIOS_ONLY)
                    }
                    addOption(L("仅已启用插件", "Enabled Plugins Only"), filterOptions.toolScope == SearchToolScopeFilter.ENABLED_PLUGINS_ONLY) {
                        filterOptions = filterOptions.copy(toolScope = SearchToolScopeFilter.ENABLED_PLUGINS_ONLY)
                    }
                }
                else -> {
                    addOption(L("包含已归档对话", "Include Archived Chats"), filterOptions.includeArchivedChats) {
                        filterOptions = filterOptions.copy(includeArchivedChats = !filterOptions.includeArchivedChats)
                    }
                    if (filterOptions != SearchFilterOptions()) {
                        card.addView(makeDivider(context, p.border, startMarginDp = 8f))
                        addOption(L("重置全部筛选", "Reset All Filters"), false) {
                            filterOptions = SearchFilterOptions()
                        }
                    }
                }
            }
            card
        }
    }

    private fun commitSearchQueryIfNeeded() {
        if (queryText.isNotBlank()) {
            AppStore.recordRecentSearch(queryText)
        }
    }

    private fun openImageHit(hit: SearchImageHit, siblings: List<SearchImageHit>) {
        commitSearchQueryIfNeeded()
        hideIme()
        val list = siblings.ifEmpty { listOf(hit) }
        val atts = list.map { it.attachment }
        val idx = list.indexOfFirst { it.id == hit.id }.coerceAtLeast(0)
        AttachmentMediaPreview.showFullScreenViewer(context, atts, idx)
    }

    private fun openDocumentHit(hit: SearchDocumentHit) {
        commitSearchQueryIfNeeded()
        val att = hit.attachment
        if (att != null) {
            hideIme()
            AttachmentMediaPreview.openOrPreviewAttachment(context, att)
            return
        }
        close(animate = false)
        onResultNavigated()
        when {
            hit.sessionId != null -> AppStore.selectSession(hit.sessionId, allowArchived = true)
            hit.botConversationId != null -> AppStore.openBotConversation(
                conversationId = hit.botConversationId,
                targetTopicId = hit.botTopicId,
                highlightBubbleId = hit.botBubbleId,
            )
        }
    }

    private fun openToolHit(hit: SearchToolHit) {
        commitSearchQueryIfNeeded()
        when (hit.kind) {
            SearchToolKind.STUDIO -> {
                val tile = hit.tile ?: return
                close(animate = false)
                onResultNavigated()
                if (AppStore.isTilePinned(tile)) {
                    AppStore.selectDockItem("dock_${tile.targetId}")
                } else {
                    AppStore.openPanelFeaturePreview(tile)
                }
            }
            SearchToolKind.PLUGIN -> {
                val pl = hit.plugin ?: return
                AppStore.togglePlugin(pl.id)
                val updated = AppStore.plugins.firstOrNull { it.id == pl.id }?.isEnabled == true
                val label = MiloL10n.localize(pl.name)
                MiloToast.show(
                    context,
                    if (updated) L("已启用「$label」", "Enabled \"$label\"") else L("已停用「$label」", "Disabled \"$label\""),
                )
                refresh()
            }
        }
    }

    private fun handleEmptyStateCta(category: SearchCategory, query: String) {
        close(animate = false)
        onResultNavigated()
        when (category) {
            SearchCategory.IMAGES -> {
                AppStore.openDrawingStudioWithPrompt(query)
            }
            SearchCategory.BOTS -> {
                AppStore.openCreateBotPage()
            }
            SearchCategory.PROJECTS -> {
                onOpenCreateProject()
            }
            SearchCategory.TASKS -> {
                onOpenCreateTask()
            }
            SearchCategory.MINI_PROGRAMS -> {
                AppStore.pinnableTiles.firstOrNull { it.targetId == "feat_miniprograms" }?.let { tile ->
                    if (AppStore.isTilePinned(tile)) AppStore.selectDockItem("dock_${tile.targetId}")
                    else AppStore.openPanelFeaturePreview(tile)
                }
            }
            SearchCategory.TOOLS -> {
                onOpenPluginVault()
            }
            else -> {
                AppStore.openOrReuseBlankStandaloneSession()
            }
        }
    }

    private inner class SearchAdapter : RecyclerView.Adapter<SearchViewHolder>() {
        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is GlobalSearchRow.SectionHeader -> 1
            is GlobalSearchRow.RecentQueryRow -> 2
            is GlobalSearchRow.RecentMediaStrip -> 3
            is GlobalSearchRow.ImageMiniStrip -> 4
            is GlobalSearchRow.ImageGridPair -> 5
            is GlobalSearchRow.ChatRow -> 6
            is GlobalSearchRow.BotContactRow -> 7
            is GlobalSearchRow.BotMessageRow -> 8
            is GlobalSearchRow.DocumentRow -> 9
            is GlobalSearchRow.ProjectRow -> 10
            is GlobalSearchRow.TaskRow -> 11
            is GlobalSearchRow.MiniProgramRow -> 12
            is GlobalSearchRow.ToolRow -> 13
            is GlobalSearchRow.EmptyState -> 14
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SearchViewHolder {
            val host = FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            return SearchViewHolder(host)
        }

        override fun onBindViewHolder(holder: SearchViewHolder, position: Int) {
            val host = holder.host
            host.removeAllViews()
            when (val row = rows[position]) {
                is GlobalSearchRow.SectionHeader -> host.addView(buildSectionHeader(row))
                is GlobalSearchRow.RecentQueryRow -> host.addView(buildRecentQueryRow(row))
                is GlobalSearchRow.RecentMediaStrip -> host.addView(buildRecentMediaStrip(row.items))
                is GlobalSearchRow.ImageMiniStrip -> host.addView(buildImageMiniStrip(row.items))
                is GlobalSearchRow.ImageGridPair -> host.addView(buildImageGridPair(row))
                is GlobalSearchRow.ChatRow -> host.addView(buildChatRow(row))
                is GlobalSearchRow.BotContactRow -> host.addView(buildBotContactRow(row.bot))
                is GlobalSearchRow.BotMessageRow -> host.addView(buildBotMessageRow(row.hit))
                is GlobalSearchRow.DocumentRow -> host.addView(buildDocumentRow(row.hit))
                is GlobalSearchRow.ProjectRow -> host.addView(buildProjectRow(row.project, row.sessionCount))
                is GlobalSearchRow.TaskRow -> host.addView(buildTaskRow(row.task))
                is GlobalSearchRow.MiniProgramRow -> host.addView(buildMiniProgramRow(row.miniProgram))
                is GlobalSearchRow.ToolRow -> host.addView(buildToolRow(row.hit))
                is GlobalSearchRow.EmptyState -> host.addView(buildEmptyState(row.category, row.query))
            }
        }
    }

    private class SearchViewHolder(val host: FrameLayout) : RecyclerView.ViewHolder(host)

    private fun buildSectionHeader(row: GlobalSearchRow.SectionHeader): View {
        val p = AppStore.palette
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(14f), dp(16f), dp(6f))
        }
        bar.addView(
            TextView(context).apply {
                text = row.title
                textSize = 13f
                typeface = fontSemibold
                setTextColor(p.textMuted)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        if (row.moreCategory != null) {
            bar.addView(
                TextView(context).apply {
                    text = L("全部 ›", "All ›")
                    textSize = 12.5f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                    setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
                    applyPressFeedback(p, cornerRadiusDp = 8f)
                    setOnClickListener {
                        selectCategory(row.moreCategory)
                    }
                },
            )
        } else if (row.showClearRecent) {
            bar.addView(
                TextView(context).apply {
                    text = L("清除", "Clear")
                    textSize = 12.5f
                    typeface = fontMedium
                    setTextColor(p.textMuted)
                    setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
                    applyPressFeedback(p, cornerRadiusDp = 8f)
                    setOnClickListener {
                        AppStore.clearRecentSearches()
                        refresh()
                    }
                },
            )
        }
        return bar
    }

    private fun buildRecentQueryRow(row: GlobalSearchRow.RecentQueryRow): View {
        val p = AppStore.palette
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(10f), dp(12f), dp(10f))
            applyPressFeedback(p)
            setOnClickListener {
                searchInput.setText(row.query)
                searchInput.setSelection(row.query.length)
            }
        }
        container.addView(
            ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(13f) }
                setImageDrawable(AppIconDrawable(AppIcon.CLOCK, p.textMuted, dpF(1.75f)))
            },
        )
        container.addView(
            TextView(context).apply {
                text = row.query
                textSize = 15f
                typeface = fontRegular
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        container.addView(
            FrameLayout(context).apply {
                contentDescription = L("移除最近搜索", "Remove recent search")
                addView(
                    ImageView(context).apply {
                        setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textMuted, dpF(1.7f)))
                    },
                    LayoutParams(dp(14f), dp(14f), Gravity.CENTER),
                )
                applyPressFeedback(p, isCircle = true)
                setOnClickListener {
                    AppStore.removeRecentSearch(row.query)
                    refresh()
                }
            },
            LinearLayout.LayoutParams(dp(36f), dp(36f)),
        )
        return container
    }

    private fun buildRecentMediaStrip(items: List<RecentMediaCardItem>): View {
        val p = AppStore.palette
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16f), dp(4f), dp(16f), dp(8f))
        }
        val allImageHits = items.filterIsInstance<RecentMediaCardItem.ImageCard>().map { it.hit }
        val cardSize = dp(108f)
        items.forEachIndexed { idx, item ->
            val card = FrameLayout(context).apply {
                background = roundedBg(p.bgElevated, dpF(16f), dp(0.5f).coerceAtLeast(1), p.border)
                clipToOutline = true
                applyPressFeedback(p, cornerRadiusDp = 16f, onDarkSurface = item is RecentMediaCardItem.ImageCard)
            }
            when (item) {
                is RecentMediaCardItem.ImageCard -> {
                    val iv = ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    }
                    card.addView(iv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    AttachmentMediaPreview.bindThumbnail(iv, item.hit.attachment, cardSize, cardSize)
                    val tag = if (item.hit.source == SearchImageSource.STUDIO_ARTWORK) L("AI 绘画", "AI Art") else L("图像", "Image")
                    card.addView(
                        TextView(context).apply {
                            text = tag
                            textSize = MiloTypography.BADGE
                            typeface = fontMedium
                            setTextColor(Color.WHITE)
                            setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
                            background = roundedBg(0x88000000.toInt(), dpF(9f))
                        },
                        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                            marginStart = dp(7f)
                            bottomMargin = dp(7f)
                        },
                    )
                    card.setOnClickListener {
                        openImageHit(item.hit, allImageHits)
                    }
                }
                is RecentMediaCardItem.DocumentCard -> {
                    val col = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(11f), dp(10f), dp(11f), dp(10f))
                    }
                    col.addView(
                        TextView(context).apply {
                            text = item.hit.title
                            textSize = 12.5f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f),
                    )
                    col.addView(
                        TextView(context).apply {
                            text = item.hit.extensionBadge
                            textSize = MiloTypography.BADGE
                            typeface = fontSemibold
                            setTextColor(Color.WHITE)
                            setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
                            background = roundedBg(documentBadgeColor(item.hit.extensionBadge), dpF(7f))
                        },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
                    )
                    card.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    card.setOnClickListener {
                        openDocumentHit(item.hit)
                    }
                }
            }
            row.addView(
                card,
                LinearLayout.LayoutParams(cardSize, cardSize).apply {
                    if (idx > 0) marginStart = dp(10f)
                },
            )
        }
        return HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun buildImageMiniStrip(items: List<SearchImageHit>): View {
        val p = AppStore.palette
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16f), dp(4f), dp(16f), dp(8f))
        }
        val tileH = dp(108f)
        items.forEachIndexed { idx, hit ->
            val card = FrameLayout(context).apply {
                background = roundedBg(p.bgElevated, dpF(14f))
                clipToOutline = true
                applyPressFeedback(p, cornerRadiusDp = 14f, onDarkSurface = true)
                setOnClickListener {
                    openImageHit(hit, lastSearchResult.images)
                }
            }
            val iv = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            card.addView(iv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            AttachmentMediaPreview.bindThumbnail(iv, hit.attachment, tileH, tileH)
            card.addView(
                TextView(context).apply {
                    text = imageSourceBadgeLabel(hit.source)
                    textSize = MiloTypography.BADGE
                    typeface = fontMedium
                    setTextColor(Color.WHITE)
                    setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
                    background = roundedBg(0x88000000.toInt(), dpF(8f))
                },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                    marginStart = dp(6f)
                    bottomMargin = dp(6f)
                },
            )
            row.addView(
                card,
                LinearLayout.LayoutParams(0, tileH, 1f).apply {
                    if (idx > 0) marginStart = dp(8f)
                },
            )
        }
        repeat((3 - items.size).coerceAtLeast(0)) {
            row.addView(
                View(context),
                LinearLayout.LayoutParams(0, tileH, 1f).apply { marginStart = dp(8f) },
            )
        }
        return row
    }

    private fun buildImageGridPair(pair: GlobalSearchRow.ImageGridPair): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14f), dp(5f), dp(14f), dp(5f))
        }
        val tileH = ((resources.displayMetrics.widthPixels - dp(38f)) / 2f).toInt().coerceIn(dp(150f), dp(220f))
        row.addView(
            buildImageGridTile(pair.left, tileH),
            LinearLayout.LayoutParams(0, tileH, 1f),
        )
        if (pair.right != null) {
            row.addView(
                buildImageGridTile(pair.right, tileH),
                LinearLayout.LayoutParams(0, tileH, 1f).apply { marginStart = dp(10f) },
            )
        } else {
            row.addView(
                View(context),
                LinearLayout.LayoutParams(0, tileH, 1f).apply { marginStart = dp(10f) },
            )
        }
        return row
    }

    private fun buildImageGridTile(hit: SearchImageHit, sizePx: Int): View {
        val p = AppStore.palette
        val card = FrameLayout(context).apply {
            background = roundedBg(p.bgElevated, dpF(16f))
            clipToOutline = true
            applyPressFeedback(p, cornerRadiusDp = 16f, onDarkSurface = true)
            setOnClickListener {
                openImageHit(hit, lastSearchResult.images)
            }
        }
        val iv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        card.addView(iv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        AttachmentMediaPreview.bindThumbnail(iv, hit.attachment, sizePx, sizePx)

        val scrim = View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xB8000000.toInt(), 0x00000000),
            )
        }
        card.addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, dp(74f), Gravity.BOTTOM))

        val metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f), dp(6f), dp(10f), dp(9f))
        }
        metaCol.addView(
            TextView(context).apply {
                text = imageSourceBadgeLabel(hit.source)
                textSize = MiloTypography.BADGE
                typeface = fontSemibold
                setTextColor(Color.WHITE)
                setPadding(dp(6.5f), dp(2f), dp(6.5f), dp(2f))
                background = roundedBg(0x66000000, dpF(8f))
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4f)
            },
        )
        metaCol.addView(
            TextView(context).apply {
                text = hit.title
                textSize = 12f
                typeface = fontMedium
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
        )
        card.addView(metaCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        return card
    }

    private fun buildStandardRow(
        leading: View,
        title: String,
        subtitle: String?,
        badge: String? = null,
        onClick: () -> Unit,
    ): View {
        val p = AppStore.palette
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            applyPressFeedback(p)
            setOnClickListener {
                onClick()
            }
        }
        row.addView(leading, LinearLayout.LayoutParams(dp(38f), dp(38f)).apply { marginEnd = dp(12f) })
        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(
            TextView(context).apply {
                text = title
                textSize = 15f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
        )
        if (!subtitle.isNullOrBlank()) {
            textCol.addView(
                TextView(context).apply {
                    text = subtitle
                    textSize = 12.5f
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2.5f)
                },
            )
        }
        row.addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (!badge.isNullOrBlank()) {
            row.addView(
                TextView(context).apply {
                    text = badge
                    textSize = 11f
                    typeface = fontMedium
                    setTextColor(p.textMuted)
                    setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
                    background = roundedBg(p.bgElevated, dpF(10f))
                    maxLines = 1
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8f)
                },
            )
        }
        return row
    }

    private fun makeIconLeading(icon: AppIcon, tint: Int? = null, bgTint: Int? = null): View {
        val p = AppStore.palette
        return FrameLayout(context).apply {
            background = roundedBg(bgTint ?: p.bgElevated, dpF(12f))
            addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(icon, tint ?: p.textPrimary, dpF(1.85f)))
                },
                LayoutParams(dp(18f), dp(18f), Gravity.CENTER),
            )
        }
    }

    private fun buildChatRow(row: GlobalSearchRow.ChatRow): View {
        val sess = row.session
        val badge = when {
            sess.isArchived -> L("已归档", "Archived")
            !row.scopeTag.isNullOrBlank() -> row.scopeTag
            else -> AppStore.displaySessionUpdatedAt(sess)
        }
        val sub = row.snippet?.takeIf { it.isNotBlank() } ?: sess.modelName
        return buildStandardRow(
            leading = makeIconLeading(AppIcon.CHAT),
            title = sess.title.ifBlank { L("新对话", "New Chat") },
            subtitle = sub,
            badge = badge,
        ) {
            val activeQ = queryText
            commitSearchQueryIfNeeded()
            if (activeQ.isNotBlank() && sess.messages.any { msg ->
                    msg.text.contains(activeQ, ignoreCase = true) ||
                        (msg.codeSnippet?.contains(activeQ, ignoreCase = true) == true)
                }
            ) {
                AppStore.setPendingInChatSearch(sess.id, activeQ)
            }
            close(animate = false)
            onResultNavigated()
            AppStore.selectSession(sess.id, allowArchived = true)
        }
    }

    private fun buildBotContactRow(bot: BotContact): View {
        val avatar = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageDrawable(BotAvatarDrawable(bot.avatarStyle, bot.avatarColor).apply { compactReadabilityBoost = true })
        }
        val subtitle = listOfNotNull(
            MiloL10n.localize(bot.roleTag).takeIf { it.isNotBlank() },
            bot.handle.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        return buildStandardRow(
            leading = avatar,
            title = MiloL10n.localize(bot.name),
            subtitle = subtitle.ifBlank { bot.model },
            badge = bot.roleKind.badge,
        ) {
            commitSearchQueryIfNeeded()
            close(animate = false)
            onResultNavigated()
            AppStore.openBotChat(bot.id)
        }
    }

    private fun buildBotMessageRow(hit: SearchBotMessageHit): View {
        val leading: View = if (hit.speakerBot != null) {
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                setImageDrawable(BotAvatarDrawable(hit.speakerBot.avatarStyle, hit.speakerBot.avatarColor).apply { compactReadabilityBoost = true })
            }
        } else {
            makeIconLeading(if (hit.isGroup) AppIcon.USERS else AppIcon.BOT)
        }
        val scope = hit.topicTitle?.let { " · #$it" }
            ?: hit.sideChatTitle?.let { " · #$it" }
            ?: ""
        val title = "${hit.conversationTitle}$scope"
        val sub = "${hit.senderName}: ${hit.snippet}"
        val badgeLabel = com.nexusai.app.core.SessionTimeFormatter.formatMessageTimestamp(
            rawTimestamp = hit.timestamp,
            createdAtMs = hit.createdAtMs,
            id = hit.bubbleId,
        )
        return buildStandardRow(
            leading = leading,
            title = title,
            subtitle = sub,
            badge = badgeLabel.takeIf { it.isNotBlank() },
        ) {
            commitSearchQueryIfNeeded()
            close(animate = false)
            onResultNavigated()
            AppStore.openBotConversation(
                conversationId = hit.conversationId,
                targetTopicId = hit.topicId ?: hit.sideChatId,
                highlightBubbleId = hit.bubbleId,
            )
        }
    }

    private fun buildDocumentRow(hit: SearchDocumentHit): View {
        val badgeColor = documentBadgeColor(hit.extensionBadge)
        val softBg = ColorUtils.setAlphaComponent(badgeColor, if (AppStore.palette.isDark) 42 else 24)
        val icon = if (hit.diffPath != null) AppIcon.CODE else AppIcon.FILE
        return buildStandardRow(
            leading = makeIconLeading(icon, tint = badgeColor, bgTint = softBg),
            title = hit.title,
            subtitle = hit.subtitle,
            badge = hit.extensionBadge,
        ) {
            openDocumentHit(hit)
        }
    }

    private fun buildProjectRow(project: ProjectItem, sessionCount: Int): View {
        val p = AppStore.palette
        val tint = ensureReadableAccentArgb(project.accentColor, p.isDark)
        val softBg = ColorUtils.setAlphaComponent(tint, if (p.isDark) 42 else 22)
        val sub = listOfNotNull(
            project.branch.takeIf { it.isNotBlank() },
            project.subtitle.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        return buildStandardRow(
            leading = makeIconLeading(AppIcon.FOLDER, tint = tint, bgTint = softBg),
            title = project.name,
            subtitle = sub.ifBlank { L("$sessionCount 个会话", "$sessionCount chats") },
            badge = L("$sessionCount 会话", "$sessionCount"),
        ) {
            commitSearchQueryIfNeeded()
            close(animate = false)
            onResultNavigated()
            AppStore.openProjectOverview(project.id, fromProjectsHub = false)
        }
    }

    private fun buildTaskRow(task: ScheduledTaskItem): View {
        val sub = "${task.cadence.label} · ${task.timeLabel} · ${MiloL10n.localize(task.nextRunLabel)}"
        return buildStandardRow(
            leading = makeIconLeading(AppIcon.CLOCK),
            title = task.title,
            subtitle = sub,
            badge = if (task.isEnabled) L("运行中", "Active") else L("已暂停", "Paused"),
        ) {
            commitSearchQueryIfNeeded()
            close(animate = false)
            onResultNavigated()
            val linked = AppStore.sessions.firstOrNull { it.id == task.sessionId && !it.isArchived }
            if (linked != null) {
                AppStore.selectSession(linked.id)
            } else {
                AppStore.openScheduledTasks()
            }
        }
    }

    private fun buildMiniProgramRow(mp: MiniProgramItem): View {
        val p = AppStore.palette
        val tint = ensureReadableAccentArgb(mp.accentColor, p.isDark)
        val softBg = ColorUtils.setAlphaComponent(tint, if (p.isDark) 42 else 22)
        return buildStandardRow(
            leading = makeIconLeading(mp.icon, tint = tint, bgTint = softBg),
            title = mp.localizedName(),
            subtitle = mp.localizedSummary(),
            badge = mp.localizedCategory(),
        ) {
            commitSearchQueryIfNeeded()
            close(animate = false)
            onResultNavigated()
            AppStore.openMiniProgram(mp)
        }
    }

    private fun buildToolRow(hit: SearchToolHit): View {
        val p = AppStore.palette
        val tint = ensureReadableAccentArgb(hit.accentColor, p.isDark)
        val softBg = ColorUtils.setAlphaComponent(tint, if (p.isDark) 42 else 22)
        return buildStandardRow(
            leading = makeIconLeading(hit.icon, tint = tint, bgTint = softBg),
            title = hit.title,
            subtitle = hit.subtitle,
            badge = hit.badge,
        ) {
            openToolHit(hit)
        }
    }

    private fun buildEmptyState(category: SearchCategory, query: String): View {
        val p = AppStore.palette
        val (icon, ctaLabel) = when (category) {
            SearchCategory.IMAGES -> AppIcon.IMAGE to L("去绘画", "Open Drawing")
            SearchCategory.BOTS -> AppIcon.BOT to L("新建 Bot", "New Bot")
            SearchCategory.DOCUMENTS -> AppIcon.FILE to L("新对话", "New Chat")
            SearchCategory.PROJECTS -> AppIcon.FOLDER to L("新建项目", "New Project")
            SearchCategory.TASKS -> AppIcon.CLOCK to L("新建任务", "New Task")
            SearchCategory.MINI_PROGRAMS -> AppIcon.MINI_PROGRAM to L("查看小程序", "Mini Apps")
            SearchCategory.TOOLS -> AppIcon.PLUGIN to L("查看扩展插件", "Plugins")
            else -> AppIcon.CHAT to L("新对话", "New Chat")
        }

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28f), dp(84f), dp(28f), dp(48f))

            addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { bottomMargin = dp(12f) }
                    setImageDrawable(AppIconDrawable(icon, p.textMuted, dpF(1.8f)))
                },
            )
            addView(
                TextView(context).apply {
                    text = L("未找到与 “$query” 相关的结果", "No results for \"$query\"")
                    textSize = 14.5f
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                    gravity = Gravity.CENTER
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(18f)
                },
            )
            addView(
                TextView(context).apply {
                    text = ctaLabel
                    textSize = 14.5f
                    typeface = fontSemibold
                    setTextColor(p.bgSurface)
                    gravity = Gravity.CENTER
                    setPadding(dp(24f), dp(11f), dp(24f), dp(11f))
                    background = roundedBg(p.textPrimary, dpF(22f))
                    setOnClickListener {
                        handleEmptyStateCta(category, query)
                    }
                },
            )
        }
    }

    private fun imageSourceBadgeLabel(source: SearchImageSource): String = when (source) {
        SearchImageSource.STUDIO_ARTWORK -> L("AI 绘画", "AI Art")
        SearchImageSource.CHAT_ATTACHMENT -> L("聊天图片", "Chat")
        SearchImageSource.BOT_ATTACHMENT -> L("Bot 图片", "Bot")
    }

    private fun documentBadgeColor(ext: String): Int = when (ext.uppercase()) {
        "PDF" -> 0xFFE53935.toInt()
        "MD", "TXT" -> 0xFF2563EB.toInt()
        "JSON", "YAML", "YML", "XML" -> 0xFF0F766E.toInt()
        "KT", "JAVA", "SWIFT", "GO", "RS", "TS", "JS", "PY" -> 0xFF6D28D9.toInt()
        "VIDEO", "MP4", "MOV" -> 0xFFD97706.toInt()
        else -> 0xFF475569.toInt()
    }

    private class FilterSlidersDrawable(
        color: Int,
        strokePx: Float,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = strokePx
            strokeCap = Paint.Cap.ROUND
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            val left = b.left.toFloat()
            val top = b.top.toFloat()
            canvas.drawLine(left + w * 0.16f, top + h * 0.28f, left + w * 0.84f, top + h * 0.28f, paint)
            canvas.drawLine(left + w * 0.28f, top + h * 0.52f, left + w * 0.72f, top + h * 0.52f, paint)
            canvas.drawLine(left + w * 0.40f, top + h * 0.76f, left + w * 0.60f, top + h * 0.76f, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
