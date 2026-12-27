package com.nexusai.app.ui.chat

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.core.ActivityStatusView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ActivityIndicatorState
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.PinnableKind
import com.nexusai.app.model.PinnableTile
import com.nexusai.app.model.ProjectItem
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog
import kotlin.math.roundToInt

private sealed class ProjectListRow {
    data class SubtitleHeader(val projectId: String, val subtitle: String) : ProjectListRow()
    data class SessionRow(
        val session: ChatSession,
        val hasActiveTask: Boolean,
        val activityState: ActivityIndicatorState,
        val displayTime: String,
        val isLast: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    ) : ProjectListRow()
}

/**
 * Clean Codex / T3 Code style Project Overview screen displaying project notes & all sessions
 * inside a project with synchronized highlights, explicit ⋯ buttons, & LRA long-press menus.
 */
class ProjectOverviewView(
    context: Context,
    private val onCollapseComposer: () -> Unit,
) : FrameLayout(context) {

    var embeddedInWorkspace: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                updateBottomPadding(lastBottomPx)
            }
        }

    private var currentRows: List<ProjectListRow> = emptyList()
    private var currentIsDark: Boolean = false
    private var currentIsEnglish: Boolean = MiloL10n.isEnglish
    private var topSafeInsetPx: Int = 0
    private var lastBottomPx: Int = 0

    private val sessionsRecycler = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        clipToPadding = false
        itemAnimator = DefaultItemAnimator().apply {
            supportsChangeAnimations = false
            moveDuration = 220L
            addDuration = 180L
            removeDuration = 180L
        }
    }

    private val emptySessionsView = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 14f
        typeface = fontRegular
        setLineSpacing(dpF(5f), 1f)
        setPadding(dp(32f), dp(96f), dp(32f), dp(148f))
    }

    private val adapter = ProjectSessionsAdapter()

    init {
        sessionsRecycler.adapter = adapter
        sessionsRecycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        onCollapseComposer()
                    }
                }
            },
        )
        emptySessionsView.setOnClickListener { onCollapseComposer() }

        addView(sessionsRecycler, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(emptySessionsView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            emptySessionsView.setPadding(dp(32f), topPx + dp(96f), dp(32f), dp(148f))
            updateBottomPadding(lastBottomPx)
        }
    }

    fun updateBottomPadding(bottomPx: Int) {
        lastBottomPx = bottomPx
        val safeBottom = bottomPx.coerceAtLeast(if (embeddedInWorkspace) dp(24f) else dp(128f))
        val topPad = if (embeddedInWorkspace) dp(4f) else topSafeInsetPx + dp(68f)
        sessionsRecycler.setPadding(0, topPad, 0, safeBottom)
        if (embeddedInWorkspace) {
            emptySessionsView.setPadding(dp(32f), dp(56f), dp(32f), safeBottom + dp(24f))
        }
    }

    fun bind(project: ProjectItem) {
        val p = AppStore.palette
        setBackgroundColor(p.bgChat)
        val sessions = AppStore.sessions
            .filter { it.projectId == project.id && !it.isArchived && it.parentSessionId == null }
            .sortedByDescending { it.isPinned }
        val nowMs = System.currentTimeMillis()
        val isEnglish = MiloL10n.isEnglish
        val newRows = buildList {
            if (project.subtitle.isNotBlank()) {
                add(ProjectListRow.SubtitleHeader(project.id, project.subtitle))
            }
            sessions.forEachIndexed { idx, sess ->
                val hasTask = AppStore.scheduledTasks.any { it.sessionId == sess.id && it.isEnabled }
                add(
                    ProjectListRow.SessionRow(
                        session = sess,
                        hasActiveTask = hasTask,
                        activityState = AppStore.sessionActivityState(sess),
                        displayTime = AppStore.displaySessionUpdatedAt(sess, nowMs),
                        isLast = idx == sessions.lastIndex,
                        isEnglish = isEnglish,
                    ),
                )
            }
        }
        val oldRows = currentRows
        val themeChanged = currentIsDark != p.isDark || currentIsEnglish != isEnglish
        currentIsDark = p.isDark
        currentIsEnglish = isEnglish

        if (sessions.isEmpty()) {
            currentRows = emptyList()
            adapter.notifyDataSetChanged()
            sessionsRecycler.visibility = View.GONE
            emptySessionsView.visibility = View.VISIBLE
            val subPrefix = if (project.subtitle.isNotBlank()) "${project.subtitle}\n\n" else ""
            emptySessionsView.text = L(
                "${subPrefix}暂无会话",
                "${subPrefix}No chats yet",
            )
            emptySessionsView.setTextColor(p.textMuted)
        } else {
            emptySessionsView.visibility = View.GONE
            sessionsRecycler.visibility = View.VISIBLE
            if (themeChanged || oldRows.isEmpty()) {
                currentRows = newRows
                adapter.notifyDataSetChanged()
            } else {
                val diff = DiffUtil.calculateDiff(ProjectListDiffCallback(oldRows, newRows), true)
                currentRows = newRows
                diff.dispatchUpdatesTo(adapter)
            }
        }
    }

    private class ProjectListDiffCallback(
        private val oldList: List<ProjectListRow>,
        private val newList: List<ProjectListRow>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldList.size
        override fun getNewListSize(): Int = newList.size

        override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
            val o = oldList[oldPos]
            val n = newList[newPos]
            return when {
                o is ProjectListRow.SubtitleHeader && n is ProjectListRow.SubtitleHeader ->
                    o.projectId == n.projectId
                o is ProjectListRow.SessionRow && n is ProjectListRow.SessionRow ->
                    o.session.id == n.session.id
                else -> false
            }
        }

        override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
            val o = oldList[oldPos]
            val n = newList[newPos]
            return when {
                o is ProjectListRow.SubtitleHeader && n is ProjectListRow.SubtitleHeader ->
                    o.subtitle == n.subtitle
                o is ProjectListRow.SessionRow && n is ProjectListRow.SessionRow -> {
                    val os = o.session
                    val ns = n.session
                    o.isLast == n.isLast &&
                        o.isEnglish == n.isEnglish &&
                        o.hasActiveTask == n.hasActiveTask &&
                        o.activityState == n.activityState &&
                        o.displayTime == n.displayTime &&
                        os.title == ns.title &&
                        os.updatedAt == ns.updatedAt &&
                        os.isPinned == ns.isPinned &&
                        os.isLocked == ns.isLocked &&
                        os.forkedFromLabel == ns.forkedFromLabel &&
                        os.messageSeq == ns.messageSeq &&
                        os.renderRevision == ns.renderRevision &&
                        os.draftText == ns.draftText &&
                        os.messages.size == ns.messages.size &&
                        os.messages.lastOrNull()?.text == ns.messages.lastOrNull()?.text
                }
                else -> false
            }
        }
    }

    private inner class ProjectSessionsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int = when (currentRows[position]) {
            is ProjectListRow.SubtitleHeader -> 0
            is ProjectListRow.SessionRow -> 1
        }

        override fun getItemCount(): Int = currentRows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                0 -> SubtitleHolder(LinearLayout(parent.context))
                else -> SessionHolder(LinearLayout(parent.context))
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = currentRows[position]) {
                is ProjectListRow.SubtitleHeader -> (holder as SubtitleHolder).bind(row.subtitle)
                is ProjectListRow.SessionRow -> (holder as SessionHolder).bind(
                    session = row.session,
                    hasActiveTask = row.hasActiveTask,
                    activityState = row.activityState,
                    displayTime = row.displayTime,
                    isLast = row.isLast,
                )
            }
        }

        inner class SubtitleHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            private val subtitleText = TextView(context).apply {
                textSize = 13f
                typeface = fontRegular
                setLineSpacing(dpF(3.5f), 1f)
            }
            private val divider = View(context)

            init {
                root.orientation = LinearLayout.VERTICAL
                root.layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT,
                )
                root.addView(
                    subtitleText,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        setMargins(dp(18f), dp(4f), dp(18f), dp(12f))
                    },
                )
                root.addView(
                    divider,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(0.5f).coerceAtLeast(1),
                    ).apply {
                        marginStart = dp(18f)
                        marginEnd = dp(18f)
                    },
                )
            }

            fun bind(subtitle: String) {
                val p = AppStore.palette
                subtitleText.text = subtitle
                subtitleText.setTextColor(p.textMuted)
                divider.setBackgroundColor(p.border)
            }
        }

        inner class SessionHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            private val rowContainer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(13f), dp(4f), dp(13f))
            }
            private val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            private val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            private val titleView = TextView(context).apply {
                textSize = 15.5f
                typeface = fontMedium
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val activityBadge = ActivityStatusView(context)
            private val taskIcon = ImageView(context)
            private val pinIcon = ImageView(context)
            private val lockIcon = ImageView(context)
            private val timeView = TextView(context).apply {
                textSize = 11.5f
                typeface = fontRegular
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                maxLines = 1
            }
            private val previewView = TextView(context).apply {
                textSize = 13.5f
                typeface = fontRegular
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val moreIcon = ImageView(context)
            private val moreBtn = FrameLayout(context).apply {
                addView(moreIcon, LayoutParams(dp(17f), dp(17f), Gravity.CENTER))
            }
            private val divider = View(context)

            init {
                root.orientation = LinearLayout.VERTICAL
                root.layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT,
                )

                headerRow.addView(
                    titleView,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                headerRow.addView(
                    activityBadge,
                    LinearLayout.LayoutParams(dp(12.5f), dp(12.5f)).apply { marginStart = dp(6f) },
                )
                headerRow.addView(
                    taskIcon,
                    LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginStart = dp(6f) },
                )
                headerRow.addView(
                    pinIcon,
                    LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginStart = dp(5f) },
                )
                headerRow.addView(
                    lockIcon,
                    LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginStart = dp(5f) },
                )
                headerRow.addView(
                    timeView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = dp(8f)
                    },
                )
                textCol.addView(headerRow)
                textCol.addView(
                    previewView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = dp(4f)
                    },
                )

                rowContainer.addView(
                    textCol,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                rowContainer.addView(
                    moreBtn,
                    LinearLayout.LayoutParams(dp(44f), dp(44f)).apply {
                        marginStart = dp(2f)
                    },
                )

                root.addView(
                    rowContainer,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = dp(8f)
                        marginEnd = dp(8f)
                    },
                )
                root.addView(
                    divider,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(0.5f).coerceAtLeast(1),
                    ).apply {
                        marginStart = dp(18f)
                        marginEnd = dp(18f)
                    },
                )
            }

            fun bind(
                session: ChatSession,
                hasActiveTask: Boolean,
                activityState: ActivityIndicatorState,
                displayTime: String,
                isLast: Boolean,
            ) {
                val p = AppStore.palette
                rowContainer.background = null
                root.scaleX = 1f
                root.scaleY = 1f
                titleView.text = session.title
                titleView.setTextColor(p.textPrimary)

                activityBadge.bind(activityState, p)

                if (hasActiveTask) {
                    taskIcon.visibility = View.VISIBLE
                    taskIcon.setImageDrawable(AppIconDrawable(AppIcon.CLOCK, p.accent, dpF(1.8f)))
                } else {
                    taskIcon.visibility = View.GONE
                }
                if (session.isPinned) {
                    pinIcon.visibility = View.VISIBLE
                    pinIcon.setImageDrawable(AppIconDrawable(AppIcon.PIN, p.textSecondary, dpF(1.8f)))
                } else {
                    pinIcon.visibility = View.GONE
                }
                if (session.isLocked) {
                    lockIcon.visibility = View.VISIBLE
                    lockIcon.setImageDrawable(AppIconDrawable(AppIcon.LOCK, p.textMuted, dpF(1.8f)))
                } else {
                    lockIcon.visibility = View.GONE
                }

                timeView.text = MiloL10n.localize(displayTime)
                timeView.setTextColor(p.textMuted)

                val draftClean = com.nexusai.app.model.compactSingleLinePreview(session.draftText, maxChars = 240)
                if (draftClean.isNotEmpty()) {
                    previewView.text = L("草稿 · $draftClean", "Draft · $draftClean")
                    previewView.setTextColor(p.accent)
                } else {
                    val rawLast = com.nexusai.app.model.compactSingleLinePreview(
                        session.messages.lastOrNull()?.text.orEmpty(),
                        maxChars = 240,
                    )
                    previewView.text = when {
                        session.forkedFromLabel == null -> rawLast
                        rawLast.isEmpty() -> L("分叉", "Fork")
                        else -> L("分叉 · $rawLast", "Fork · $rawLast")
                    }
                    previewView.setTextColor(p.textMuted)
                }
                previewView.visibility = if (previewView.text.isBlank()) View.GONE else View.VISIBLE
                moreIcon.setImageDrawable(AppIconDrawable(AppIcon.MORE_VERTICAL, p.textMuted, dpF(1.8f)))
                root.applyPressFeedback(p, cornerRadiusDp = 12f)
                moreBtn.applyPressFeedback(p, isCircle = true)

                divider.setBackgroundColor(p.border)
                divider.visibility = if (isLast) View.GONE else View.VISIBLE

                fun openMenu(
                    anchor: View,
                    rawX: Float?,
                    rawY: Float?,
                    isLongPress: Boolean,
                    onDone: (() -> Unit)? = null,
                ): SessionContextMenu.ScrubController? {
                    val fillColor = if (p.isDark) 0x1AFFFFFF else 0x0E000000
                    val highlight: GradientDrawable = roundedBg(fillColor, dpF(12f)).apply {
                        alpha = 0
                    }
                    rowContainer.background = highlight
                    return SessionContextMenu.showForProjectSession(
                        context = context,
                        anchorView = anchor,
                        rawX = rawX,
                        rawY = rawY,
                        session = session,
                        onProgress = { progress ->
                            if (rowContainer.background === highlight) {
                                highlight.alpha = (progress * 255f).roundToInt().coerceIn(0, 255)
                                if (isLongPress) {
                                    val s = 1f - 0.010f * progress
                                    root.scaleX = s
                                    root.scaleY = s
                                }
                            }
                        },
                        onDismiss = {
                            if (rowContainer.background === highlight) {
                                rowContainer.background = null
                            }
                            root.scaleX = 1f
                            root.scaleY = 1f
                            onDone?.invoke()
                        },
                    )
                }

                moreBtn.setOnClickListener { btn ->
                    onCollapseComposer()
                    openMenu(anchor = btn, rawX = null, rawY = null, isLongPress = false)
                }

                SessionContextMenu.attachRowLongPress(
                    rowView = root,
                    onTap = {
                        onCollapseComposer()
                        AppStore.selectSession(session.id)
                    },
                    onOpenMenu = { rawX, rawY, onMenuDismissed ->
                        openMenu(anchor = root, rawX = rawX, rawY = rawY, isLongPress = true, onDone = onMenuDismissed)
                    },
                )
            }
        }
    }

    companion object {
        fun showEditProjectDialog(context: Context, project: ProjectItem) {
            MonochromeDialog.showEditProject(context, project)
        }
    }
}

/**
 * Anchored spring popover opened from the top-right ⋮ action inside a Project Overview screen.
 */
object ProjectOptionsSheet {

    fun show(context: Context, anchorView: View, project: ProjectItem, onDismiss: (() -> Unit)? = null) {
        AnchoredPopover.show(
            context = context,
            anchorView = anchorView,
            preferredWidthDp = 260f,
            onDismiss = onDismiss,
        ) { dismissPopover ->
            val p = AppStore.palette
            val rootCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(
                    fillColor = p.bgSurface,
                    radiusPx = context.dpF(MiloRadius.LG),
                    strokeWidthPx = context.dp(0.5f).coerceAtLeast(1),
                    strokeColor = p.borderStrong,
                )
                setPadding(context.dp(8f), context.dp(8f), context.dp(8f), context.dp(8f))
            }
            applySoftShadow(rootCard, 18f)

            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(10f), context.dp(8f), context.dp(10f), context.dp(10f))
            }
            header.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)).apply {
                        marginEnd = context.dp(8f)
                    }
                    setImageDrawable(AppIconDrawable(AppIcon.FOLDER, project.accentColor, context.dpF(1.9f)))
                },
            )
            header.addView(
                TextView(context).apply {
                    text = "${project.name} · ${project.branch}"
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.textMuted)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            rootCard.addView(header)
            rootCard.addView(makeDivider(context, p.border))

            val optionsCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            val optionsScroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = true
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(
                    optionsCol,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            rootCard.addView(
                optionsScroll,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ),
            )

            fun addOption(icon: AppIcon, title: String, isDestructive: Boolean = false, onClick: () -> Unit) {
                val tint = if (isDestructive) p.danger else p.textPrimary
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(10f), context.dp(11.5f), context.dp(10f), context.dp(11.5f))
                    applyPressFeedback(p, cornerRadiusDp = 10f)
                    setOnClickListener {
                        if (isDestructive) {
                            HapticsEngine.destructiveWarning(it)
                        }
                        dismissPopover()
                        onClick()
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)).apply {
                            marginEnd = context.dp(12f)
                        }
                        setImageDrawable(AppIconDrawable(icon, tint, context.dpF(1.85f)))
                    },
                )
                row.addView(
                    TextView(context).apply {
                        text = title
                        textSize = 14.5f
                        typeface = if (isDestructive) fontMedium else fontRegular
                        setTextColor(tint)
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                optionsCol.addView(row)
            }

            addOption(
                icon = if (project.isPinned) AppIcon.UNPIN else AppIcon.PIN,
                title = if (project.isPinned) L("取消置顶项目", "Unpin Project") else L("置顶项目", "Pin Project"),
            ) {
                val pinned = AppStore.toggleProjectPinned(project.id)
                MiloToast.show(
                    context,
                    if (pinned) L("已置顶项目「${project.name}」", "Pinned project \"${project.name}\"") else L("已取消置顶", "Unpinned"),
                )
            }

            val isDocked = AppStore.dockItems.any { it.targetId == project.id }
            addOption(
                icon = AppIcon.PANEL,
                title = if (isDocked) L("从底栏移出", "Remove from Dock") else L("固定项目到底栏", "Pin Project to Dock"),
            ) {
                if (isDocked) {
                    AppStore.unpinDockItem("dock_${project.id}")
                    MiloToast.show(context, L("已从底栏移除「${project.name}」", "Removed \"${project.name}\" from dock"))
                } else {
                    val tile = PinnableTile(
                        id = "tile_${project.id}",
                        title = project.name,
                        subtitle = project.subtitle,
                        badge = L("项目", "Project"),
                        icon = AppIcon.FOLDER,
                        accentColor = project.accentColor,
                        kind = PinnableKind.PROJECT,
                        targetId = project.id,
                    )
                    val ok = AppStore.pinTileToDock(tile, AppStore.dockItems.size)
                    MiloToast.show(
                        context,
                        if (ok) {
                            L("已固定「${project.name}」到底栏", "Pinned \"${project.name}\" to dock")
                        } else {
                            L("底栏已满（最多 ${AppStore.MAX_DOCK_ITEMS} 项）", "Dock is full (max ${AppStore.MAX_DOCK_ITEMS} items)")
                        },
                    )
                }
            }

            addOption(
                icon = AppIcon.FORK,
                title = L("Git 状态 · 提交与推送", "Git Status · Commit & Push"),
            ) {
                MonochromeDialog.showProjectGitDialog(context, project)
            }

            addOption(
                icon = AppIcon.PLAY,
                title = L("工作区脚本与服务", "Workspace Scripts & Services"),
            ) {
                MonochromeDialog.showProjectScriptsDialog(context, project)
            }

            addOption(
                icon = AppIcon.CODE,
                title = L("宿主机终端命令", "Host Terminal Command"),
            ) {
                MonochromeDialog.showProjectTerminalDialog(context, project)
            }

            addOption(
                icon = AppIcon.EDIT,
                title = L("编辑项目信息", "Edit Project Info"),
            ) {
                ProjectOverviewView.showEditProjectDialog(context, project)
            }

            optionsCol.addView(
                View(context).apply { setBackgroundColor(p.border) },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    context.dp(0.5f).coerceAtLeast(1),
                ).apply {
                    topMargin = context.dp(4f)
                    bottomMargin = context.dp(4f)
                },
            )

            addOption(
                icon = AppIcon.TRASH,
                title = L("删除项目", "Delete Project"),
                isDestructive = true,
            ) {
                MonochromeDialog.showConfirmDestructive(
                    context = context,
                    title = L("删除项目「${project.name}」？", "Delete project \"${project.name}\"?"),
                    message = L(
                        "项目文件夹将被移除，原项目内会话将迁移至「聊天」独立列表。",
                        "The project folder will be removed, and its chats will be moved to Chats.",
                    ),
                    confirmLabel = L("删除项目", "Delete Project"),
                ) {
                    AppStore.deleteProject(project.id)
                    MiloToast.show(context, L("已删除项目「${project.name}」", "Deleted project \"${project.name}\""))
                }
            }

            rootCard
        }
    }
}
