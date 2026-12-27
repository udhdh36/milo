package com.nexusai.app.ui.chat

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.core.ActivityStatusView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ActivityIndicatorState
import com.nexusai.app.model.ProjectItem
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog

private data class ProjectHubCardItem(
    val project: ProjectItem,
    val sessionCount: Int,
    val activityState: ActivityIndicatorState,
    val isDark: Boolean,
    val isEnglish: Boolean = MiloL10n.isEnglish,
)

/**
 * Dedicated "All Projects" page reached by tapping 「项目」 in the sidebar,
 * showcasing each workspace card, floating bottom search bar, explicit ⋮ menu & 120Hz push.
 */
class ProjectsHubView(context: Context) : FrameLayout(context) {

    var embeddedInWorkspace: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                updateImeAndBottomInsets(currentBottomInset, currentImeBottom)
            }
        }

    private var currentCards: List<ProjectHubCardItem> = emptyList()
    private var currentIsDark: Boolean = false
    private var currentIsEnglish: Boolean = MiloL10n.isEnglish
    private var searchQuery: String = ""
    private var topSafeInsetPx: Int = 0
    private var currentBottomInset: Int = 0
    private var currentImeBottom: Int = 0

    private val recyclerView = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        clipToPadding = false
        clipChildren = false
        itemAnimator = DefaultItemAnimator().apply {
            supportsChangeAnimations = false
            moveDuration = 220L
            addDuration = 180L
            removeDuration = 180L
        }
    }

    private val searchBar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16f), dp(0f), dp(14f), dp(0f))
    }
    private val searchIcon = ImageView(context)
    private val searchInput = EditText(context).apply {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            isAutoHandwritingEnabled = false
        }
        hint = L("搜索", "Search")
        textSize = 15f
        typeface = fontRegular
        background = null
        isSingleLine = true
        setPadding(dp(10f), 0, 0, 0)
    }
    private val clearSearchIcon = ImageView(context)
    private val clearSearchBtn = FrameLayout(context).apply {
        visibility = View.GONE
        addView(clearSearchIcon, LayoutParams(dp(16f), dp(16f), Gravity.CENTER))
    }

    private val emptyBox = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(32f), dp(112f), dp(32f), dp(128f))
        visibility = View.GONE
    }
    private val emptyTitle = TextView(context).apply {
        text = L("暂无项目", "No Projects Yet")
        textSize = 16f
        typeface = fontSemibold
        gravity = Gravity.CENTER
    }
    private val emptyCreateBtn = TextView(context).apply {
        text = L("+ 新建项目", "+ New Project")
        textSize = 14f
        minimumHeight = dp(44f)
        typeface = fontMedium
        gravity = Gravity.CENTER
        setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
        setOnClickListener {
            if (searchQuery.isNotEmpty()) {
                resetSearch()
                return@setOnClickListener
            }
            clearSearchFocusAndHideIme()
            MonochromeDialog.showCreateProject(context) { name, desc ->
                val proj = AppStore.createProject(
                    name = name,
                    subtitle = desc,
                    fromProjectsHub = !embeddedInWorkspace,
                    preserveCurrentDock = embeddedInWorkspace,
                )
                MiloToast.show(context, L("已创建项目「${proj.name}」", "Created project \"${proj.name}\""))
            }
        }
    }

    private val adapter = ProjectsAdapter()

    init {
        emptyBox.addView(emptyTitle)
        emptyBox.addView(
            emptyCreateBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14f) },
        )

        searchBar.addView(searchIcon, LinearLayout.LayoutParams(dp(17f), dp(17f)))
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        clearSearchBtn.contentDescription = L("清空搜索", "Clear search")
        searchBar.addView(clearSearchBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        clearSearchBtn.setOnClickListener {
            searchInput.setText("")
            searchInput.requestFocus()
        }
        searchInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    refresh()
                }
            },
        )

        recyclerView.adapter = adapter
        recyclerView.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        clearSearchFocusAndHideIme()
                    }
                }
            },
        )

        addView(recyclerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(emptyBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(
            searchBar,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(48f), Gravity.BOTTOM).apply {
                marginStart = dp(16f)
                marginEnd = dp(16f)
                bottomMargin = dp(12f)
            },
        )
        refresh()
    }

    fun hasDismissibleSearch(): Boolean =
        searchInput.hasFocus() || searchQuery.isNotEmpty()

    fun resetSearch() {
        if (!searchInput.text.isNullOrEmpty() || searchQuery.isNotEmpty()) {
            searchQuery = ""
            searchInput.setText("")
        }
        clearSearchFocusAndHideIme()
    }

    fun clearSearchFocusAndHideIme(): Boolean {
        val hadFocus = searchInput.hasFocus()
        if (hadFocus) {
            searchInput.clearFocus()
        }
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        return hadFocus
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            updateImeAndBottomInsets(currentBottomInset, currentImeBottom)
        }
    }

    fun updateImeAndBottomInsets(navBottomPx: Int, imeBottomPx: Int) {
        currentBottomInset = navBottomPx
        currentImeBottom = imeBottomPx
        val effectiveBottom = kotlin.math.max(navBottomPx, imeBottomPx)
        val topPad = if (embeddedInWorkspace) dp(4f) else topSafeInsetPx + dp(68f)
        searchBar.translationY = -effectiveBottom.toFloat()
        recyclerView.setPadding(0, topPad, 0, effectiveBottom + dp(76f))
        val emptyTop = when {
            embeddedInWorkspace -> dp(48f)
            imeBottomPx > navBottomPx + dp(60f) -> topSafeInsetPx + dp(68f)
            else -> topSafeInsetPx + dp(112f)
        }
        if (AppStore.projects.isEmpty()) {
            emptyBox.setPadding(dp(32f), topPad, dp(32f), effectiveBottom.coerceAtLeast(dp(104f)))
        } else {
            emptyBox.setPadding(dp(32f), emptyTop, dp(32f), effectiveBottom + dp(84f))
        }
    }

    fun updateBottomPadding(bottomPx: Int) {
        updateImeAndBottomInsets(bottomPx, currentImeBottom)
    }

    fun refresh() {
        val p = AppStore.palette
        setBackgroundColor(p.bgChat)
        searchBar.background = roundedBg(
            fillColor = p.bgSurface,
            radiusPx = dpF(24f),
            strokeWidthPx = dp(0.5f).coerceAtLeast(1),
            strokeColor = p.borderStrong,
        )
        if (!p.isDark) {
            applySoftShadow(searchBar, 6f)
        } else {
            searchBar.elevation = 0f
        }
        searchIcon.setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textMuted, dpF(1.85f)))
        searchInput.hint = L("搜索", "Search")
        searchInput.setTextColor(p.textPrimary)
        searchInput.setHintTextColor(p.textSecondary)
        clearSearchIcon.setImageDrawable(AppIconDrawable(AppIcon.CLEAR_CIRCLE, p.textMuted, dpF(1.8f)))
        clearSearchBtn.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE

        val noProjects = AppStore.projects.isEmpty()
        if (noProjects && (searchInput.hasFocus() || !searchInput.text.isNullOrEmpty())) resetSearch()
        searchBar.visibility = if (noProjects) View.GONE else View.VISIBLE
        updateImeAndBottomInsets(currentBottomInset, currentImeBottom)
        val activeSessions = AppStore.sessions.filter { !it.isArchived && it.parentSessionId == null }
        val q = searchQuery
        val baseProjects = if (q.isEmpty()) {
            AppStore.projects.sortedByDescending { it.isPinned }
        } else {
            AppStore.projects
                .filter {
                    NativePhysicsEngine.fuzzyScore(q, it.name) > 0 ||
                        NativePhysicsEngine.fuzzyScore(q, it.subtitle) > 0
                }
                .sortedByDescending { it.isPinned }
        }
        val isEnglish = MiloL10n.isEnglish
        val newList = baseProjects.map { proj ->
            ProjectHubCardItem(
                project = proj,
                sessionCount = activeSessions.count { it.projectId == proj.id },
                activityState = AppStore.projectActivityState(proj.id),
                isDark = p.isDark,
                isEnglish = isEnglish,
            )
        }
        val oldList = currentCards
        val themeChanged = currentIsDark != p.isDark || currentIsEnglish != isEnglish
        currentIsDark = p.isDark
        currentIsEnglish = isEnglish

        if (newList.isEmpty()) {
            currentCards = emptyList()
            adapter.notifyDataSetChanged()
            recyclerView.visibility = View.GONE
            emptyBox.visibility = View.VISIBLE
            emptyTitle.text = if (q.isEmpty()) L("暂无项目", "No Projects Yet") else L("未找到匹配项目", "No Matching Projects")
            emptyCreateBtn.text = if (q.isEmpty()) L("+ 新建项目", "+ New Project") else L("清除筛选", "Clear filter")
            emptyCreateBtn.visibility = View.VISIBLE
            emptyTitle.setTextColor(p.textPrimary)
            emptyCreateBtn.setTextColor(p.bgSurface)
            emptyCreateBtn.background = roundedBg(p.textPrimary, dpF(16f))
        } else {
            emptyBox.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
            if (themeChanged || oldList.isEmpty()) {
                currentCards = newList
                adapter.notifyDataSetChanged()
            } else {
                val diff = DiffUtil.calculateDiff(ProjectDiffCallback(oldList, newList), true)
                currentCards = newList
                diff.dispatchUpdatesTo(adapter)
            }
        }
    }

    private class ProjectDiffCallback(
        private val oldList: List<ProjectHubCardItem>,
        private val newList: List<ProjectHubCardItem>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldList.size
        override fun getNewListSize(): Int = newList.size

        override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
            oldList[oldPos].project.id == newList[newPos].project.id

        override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
            oldList[oldPos] == newList[newPos]
    }

    private inner class ProjectsAdapter : RecyclerView.Adapter<ProjectsAdapter.Holder>() {

        override fun getItemCount(): Int = currentCards.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(FrameLayout(parent.context))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(currentCards[position])
        }

        inner class Holder(val outer: FrameLayout) : RecyclerView.ViewHolder(outer) {
            private val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14f), dp(14f), dp(6f), dp(14f))
            }
            private val badgeBox = FrameLayout(context)
            private val folderIcon = ImageView(context)
            private val infoCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            private val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            private val nameView = TextView(context).apply {
                textSize = 15.5f
                typeface = fontSemibold
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val activityBadge = ActivityStatusView(context)
            private val pinIcon = ImageView(context)
            private val branchView = TextView(context).apply {
                textSize = 11.5f
                typeface = fontRegular
                maxLines = 1
                maxWidth = dp(96f)
                ellipsize = TextUtils.TruncateAt.END
            }
            private val subtitleView = TextView(context).apply {
                textSize = 13f
                typeface = fontRegular
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val metaView = TextView(context).apply {
                textSize = 11.5f
                typeface = fontRegular
                maxLines = 1
            }
            private val moreIcon = ImageView(context)
            private val moreBtn = FrameLayout(context).apply {
                contentDescription = L("更多操作", "More options")
                addView(moreIcon, FrameLayout.LayoutParams(dp(17f), dp(17f), Gravity.CENTER))
            }

            init {
                outer.layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT,
                )
                outer.clipToPadding = false
                outer.clipChildren = false
                outer.setPadding(dp(16f), dp(5f), dp(16f), dp(5f))

                badgeBox.addView(folderIcon, FrameLayout.LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
                card.addView(badgeBox, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { marginEnd = dp(12f) })

                titleRow.addView(
                    nameView,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                titleRow.addView(
                    activityBadge,
                    LinearLayout.LayoutParams(dp(13.5f), dp(13.5f)).apply { marginStart = dp(6f) },
                )
                titleRow.addView(
                    pinIcon,
                    LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginStart = dp(6f) },
                )
                titleRow.addView(
                    branchView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = dp(6f)
                    },
                )
                infoCol.addView(titleRow)
                infoCol.addView(
                    subtitleView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(3f) },
                )
                infoCol.addView(
                    metaView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(4f) },
                )

                card.addView(infoCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(
                    moreBtn,
                    LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginStart = dp(2f) },
                )

                outer.addView(
                    card,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }

            fun bind(item: ProjectHubCardItem) {
                val p = AppStore.palette
                val proj = item.project
                val baseFill = p.bgSurface
                val pressedFill = if (p.isDark) 0xFF2F2F2F.toInt() else 0xFFEAEAEA.toInt()
                val strokeWidth = dp(0.5f).coerceAtLeast(1)
                val cardBg: GradientDrawable = roundedBg(
                    fillColor = baseFill,
                    radiusPx = dpF(18f),
                    strokeWidthPx = strokeWidth,
                    strokeColor = p.border,
                )
                card.scaleX = 1f
                card.scaleY = 1f
                card.background = cardBg
                if (!p.isDark) {
                    applySoftShadow(card, 3f)
                } else {
                    card.elevation = 0f
                }

                badgeBox.background = roundedBg(
                    ColorUtils.setAlphaComponent(proj.accentColor, if (p.isDark) 44 else 22),
                    dpF(12f),
                )
                folderIcon.setImageDrawable(AppIconDrawable(AppIcon.FOLDER, proj.accentColor, dpF(1.9f)))

                nameView.text = proj.name
                nameView.setTextColor(p.textPrimary)

                activityBadge.bind(item.activityState, p)

                if (proj.isPinned) {
                    pinIcon.visibility = View.VISIBLE
                    pinIcon.setImageDrawable(AppIconDrawable(AppIcon.PIN, p.textSecondary, dpF(1.8f)))
                } else {
                    pinIcon.visibility = View.GONE
                }

                branchView.text = proj.branch
                branchView.visibility = if (proj.branch.isBlank()) View.GONE else View.VISIBLE
                branchView.setTextColor(p.textMuted)

                subtitleView.text = proj.subtitle
                subtitleView.visibility = if (proj.subtitle.isBlank()) View.GONE else View.VISIBLE
                subtitleView.setTextColor(p.textSecondary)

                val statusSuffix = when (item.activityState) {
                    ActivityIndicatorState.RUNNING -> L(" · 进行中", " · Running")
                    ActivityIndicatorState.COMPLETED_DOT -> L(" · 有新完成", " · Completed")
                    ActivityIndicatorState.NEEDS_INPUT -> L(" · 待输入", " · Needs Input")
                    ActivityIndicatorState.FAILED -> L(" · 有异常", " · Error")
                    ActivityIndicatorState.NONE -> ""
                }
                val sessionCountLabel = L(
                    "${item.sessionCount} 个会话",
                    if (item.sessionCount == 1) "1 chat" else "${item.sessionCount} chats",
                )
                metaView.text = if (proj.workspacePath.isNotBlank()) {
                    "$sessionCountLabel · ${proj.workspacePath}$statusSuffix"
                } else {
                    "$sessionCountLabel$statusSuffix"
                }
                metaView.setTextColor(
                    when (item.activityState) {
                        ActivityIndicatorState.RUNNING, ActivityIndicatorState.COMPLETED_DOT -> p.accent
                        ActivityIndicatorState.NEEDS_INPUT -> p.warning
                        ActivityIndicatorState.FAILED -> p.danger
                        ActivityIndicatorState.NONE -> p.textMuted
                    },
                )
                moreIcon.setImageDrawable(AppIconDrawable(AppIcon.MORE_VERTICAL, p.textMuted, dpF(1.8f)))
                card.applyPressFeedback(p, cornerRadiusDp = 18f)
                moreBtn.applyPressFeedback(p, isCircle = true)

                fun openMenu(
                    anchor: View,
                    rawX: Float?,
                    rawY: Float?,
                    isLongPress: Boolean,
                    onDone: (() -> Unit)? = null,
                ): SessionContextMenu.ScrubController? {
                    return SessionContextMenu.showForProject(
                        context = context,
                        anchorView = anchor,
                        rawX = rawX,
                        rawY = rawY,
                        project = proj,
                        onProgress = { progress ->
                            if (card.background === cardBg) {
                                cardBg.setColor(ColorUtils.blendARGB(baseFill, pressedFill, progress))
                                if (isLongPress) {
                                    val s = 1f - 0.012f * progress
                                    card.scaleX = s
                                    card.scaleY = s
                                }
                            }
                        },
                        onDismiss = {
                            if (card.background === cardBg) {
                                cardBg.setColor(baseFill)
                            }
                            card.scaleX = 1f
                            card.scaleY = 1f
                            onDone?.invoke()
                        },
                    )
                }

                moreBtn.setOnClickListener { btn ->
                    openMenu(anchor = btn, rawX = null, rawY = null, isLongPress = false)
                }

                SessionContextMenu.attachRowLongPress(
                    rowView = card,
                    onTap = {
                        AppStore.openProjectOverview(
                            projectId = proj.id,
                            fromProjectsHub = !embeddedInWorkspace,
                            preserveCurrentDock = embeddedInWorkspace,
                        )
                    },
                    onOpenMenu = { rawX, rawY, onMenuDismissed ->
                        openMenu(anchor = card, rawX = rawX, rawY = rawY, isLongPress = true, onDone = onMenuDismissed)
                    },
                )
            }
        }
    }
}
