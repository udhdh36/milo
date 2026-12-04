package com.nexusai.app.ui.chat

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ScheduledTaskItem
import com.nexusai.app.model.TaskRepeatCadence
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.MonochromeDialog

private enum class TaskFilter(private val labelZh: String, private val labelEn: String) {
    ALL("全部", "All"),
    ENABLED("已启用", "Enabled"),
    PAUSED("已暂停", "Paused");

    val label: String get() = L(labelZh, labelEn)
}

private sealed class TaskListRow {
    data class FilterBar(
        val filter: TaskFilter,
        val totalCount: Int,
        val enabledCount: Int,
        val pausedCount: Int,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    ) : TaskListRow()

    data class TaskCard(
        val task: ScheduledTaskItem,
        val boundSessionTitle: String?,
        val boundArchivedSessionTitle: String?,
        val boundProjectName: String?,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    ) : TaskListRow()

    data class EmptyState(
        val title: String,
        val showCreateBtn: Boolean,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    ) : TaskListRow()
}

/**
 * ChatGPT-style Scheduled Tasks workspace entered from 「定时任务」 in the sidebar,
 * with every task bound to a concrete ChatSession.
 */
class ScheduledTasksView(context: Context) : FrameLayout(context) {

    var embeddedInWorkspace: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                updateBottomPadding(lastBottomPx)
            }
        }

    private var activeFilter: TaskFilter = TaskFilter.ALL
    private var currentRows: List<TaskListRow> = emptyList()
    private var currentIsDark: Boolean = false
    private var currentIsEnglish: Boolean = MiloL10n.isEnglish
    private var topSafeInsetPx: Int = 0
    private var lastBottomPx: Int = 0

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

    private val adapter = TasksAdapter()

    init {
        recyclerView.adapter = adapter
        addView(recyclerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        refresh()
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            updateBottomPadding(lastBottomPx)
        }
    }

    fun updateBottomPadding(bottomPx: Int) {
        lastBottomPx = bottomPx
        val safeBottom = bottomPx.coerceAtLeast(dp(104f))
        val topPad = if (embeddedInWorkspace) dp(4f) else topSafeInsetPx + dp(68f)
        recyclerView.setPadding(0, topPad, 0, safeBottom)
    }

    private fun localizeTaskTimeLabel(raw: String): String {
        val trimmed = raw.trim()
        if (!MiloL10n.isEnglish || trimmed.isEmpty()) return raw
        val replacements = listOf(
            "原对话已删除" to "Original chat deleted",
            "一次性任务已完成" to "One-time task completed",
            "单次已完成" to "Completed",
            "每 4 小时" to "Every 4 hours",
            "今天 " to "Today ",
            "明天 " to "Tomorrow ",
            "昨天 " to "Yesterday ",
            "周一 " to "Mon ",
            "周二 " to "Tue ",
            "周三 " to "Wed ",
            "周四 " to "Thu ",
            "周五 " to "Fri ",
            "周六 " to "Sat ",
            "周日 " to "Sun ",
            "工作日 " to "Weekdays ",
            "每天 " to "Daily ",
            "每周 " to "Weekly ",
            "单次 " to "Once ",
        )
        var out = trimmed
        for ((zh, en) in replacements) {
            if (out == zh) return en
            if (out.startsWith(zh)) {
                out = en + out.removePrefix(zh)
                break
            }
        }
        return MiloL10n.localize(out)
    }

    fun refresh() {
        val p = AppStore.palette
        val isEnglish = MiloL10n.isEnglish
        setBackgroundColor(p.bgChat)
        val all = AppStore.scheduledTasks
        val enabledCount = all.count { it.isEnabled }
        val pausedCount = all.size - enabledCount
        val filtered = when (activeFilter) {
            TaskFilter.ALL -> all
            TaskFilter.ENABLED -> all.filter { it.isEnabled }
            TaskFilter.PAUSED -> all.filter { !it.isEnabled }
        }

        val newRows = buildList {
            add(
                TaskListRow.FilterBar(
                    filter = activeFilter,
                    totalCount = all.size,
                    enabledCount = enabledCount,
                    pausedCount = pausedCount,
                    isDark = p.isDark,
                    isEnglish = isEnglish,
                ),
            )
            if (filtered.isEmpty()) {
                val title = when (activeFilter) {
                    TaskFilter.ALL -> L("暂无定时任务", "No Scheduled Tasks")
                    TaskFilter.ENABLED -> L("暂无已启用的任务", "No Enabled Tasks")
                    TaskFilter.PAUSED -> L("没有已暂停的任务", "No Paused Tasks")
                }
                add(TaskListRow.EmptyState(title, activeFilter != TaskFilter.PAUSED, p.isDark, isEnglish))
            } else {
                filtered.forEach { task ->
                    val boundSess = AppStore.boundSessionForTask(task)
                    val archivedSess = if (boundSess == null) AppStore.archivedSessionForTask(task) else null
                    val boundProj = (boundSess ?: archivedSess)?.projectId?.let { pid ->
                        AppStore.projects.firstOrNull { it.id == pid }?.name
                    }
                    add(
                        TaskListRow.TaskCard(
                            task = task,
                            boundSessionTitle = boundSess?.title,
                            boundArchivedSessionTitle = archivedSess?.title,
                            boundProjectName = boundProj,
                            isDark = p.isDark,
                            isEnglish = isEnglish,
                        ),
                    )
                }
            }
        }

        val oldRows = currentRows
        val themeChanged = currentIsDark != p.isDark || currentIsEnglish != isEnglish
        currentIsDark = p.isDark
        currentIsEnglish = isEnglish
        if (themeChanged || oldRows.isEmpty()) {
            currentRows = newRows
            adapter.notifyDataSetChanged()
        } else {
            val diff = DiffUtil.calculateDiff(TaskDiffCallback(oldRows, newRows), true)
            currentRows = newRows
            diff.dispatchUpdatesTo(adapter)
        }
    }

    private fun openCreateTaskModal() {
        MonochromeDialog.showScheduledTaskEditor(context) { title, prompt, cadence, timeLabel, targetSessionId ->
            if (activeFilter == TaskFilter.PAUSED) {
                activeFilter = TaskFilter.ALL
            }
            val created = AppStore.createScheduledTask(title, prompt, cadence, timeLabel, targetSessionId)
            Toast.makeText(context, L("已创建定时任务「${created.title}」", "Created scheduled task \"${created.title}\""), Toast.LENGTH_SHORT).show()
        }
    }

    private fun openEditTaskModal(task: ScheduledTaskItem) {
        MonochromeDialog.showScheduledTaskEditor(context, existing = task) { title, prompt, cadence, timeLabel, targetSessionId ->
            AppStore.updateScheduledTask(task.id, title, prompt, cadence, timeLabel, targetSessionId)
            Toast.makeText(context, L("已保存定时任务", "Scheduled task saved"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showTaskContextMenu(
        anchor: View,
        rawX: Float?,
        rawY: Float?,
        task: ScheduledTaskItem,
        onProgress: (Float) -> Unit,
        onDismiss: () -> Unit,
    ): SessionContextMenu.ScrubController? {
        val boundSess = AppStore.boundSessionForTask(task)
        val archivedSess = if (boundSess == null) AppStore.archivedSessionForTask(task) else null
        val items = buildList {
            if (boundSess != null) {
                add(
                    SessionContextMenu.MenuActionItem(icon = AppIcon.CHAT, label = L("打开对话", "Open Chat")) {
                        HapticsEngine.selectionTick(anchor)
                        AppStore.selectSession(task.sessionId)
                    },
                )
            } else if (archivedSess != null) {
                add(
                    SessionContextMenu.MenuActionItem(icon = AppIcon.ARCHIVE, label = L("恢复并打开对话", "Restore & Open Chat")) {
                        HapticsEngine.confirmAction(anchor)
                        AppStore.toggleSessionArchived(archivedSess.id)
                        AppStore.selectSession(archivedSess.id)
                        Toast.makeText(context, L("已恢复「${archivedSess.title}」", "Restored \"${archivedSess.title}\""), Toast.LENGTH_SHORT).show()
                    },
                )
            }
            add(
                SessionContextMenu.MenuActionItem(icon = AppIcon.PLAY, label = L("立即运行", "Run Now")) {
                    HapticsEngine.confirmAction(anchor)
                    AppStore.runScheduledTaskNow(task.id)
                    Toast.makeText(context, L("已在对话中执行「${task.title}」", "Running \"${task.title}\" in chat"), Toast.LENGTH_SHORT).show()
                },
            )
            add(
                SessionContextMenu.MenuActionItem(icon = AppIcon.EDIT, label = L("编辑定时任务", "Edit Scheduled Task")) {
                    HapticsEngine.selectionTick(anchor)
                    openEditTaskModal(task)
                },
            )
            add(
                SessionContextMenu.MenuActionItem(
                    icon = if (task.isEnabled) AppIcon.PAUSE else AppIcon.PLAY,
                    label = if (task.isEnabled) L("暂停任务", "Pause Task") else L("启用任务", "Enable Task"),
                ) {
                    HapticsEngine.confirmAction(anchor)
                    val enabled = AppStore.toggleScheduledTask(task.id)
                    Toast.makeText(
                        context,
                        if (enabled) {
                            L("已启用「${task.title}」", "Enabled \"${task.title}\"")
                        } else {
                            L("已暂停「${task.title}」", "Paused \"${task.title}\"")
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
            add(
                SessionContextMenu.MenuActionItem(
                    icon = AppIcon.TRASH,
                    label = L("删除任务", "Delete Task"),
                    isDestructive = true,
                    showDividerAbove = true,
                ) {
                    HapticsEngine.destructiveWarning(anchor)
                    MonochromeDialog.showConfirmDestructive(
                        context = context,
                        title = L("删除「${task.title}」？", "Delete \"${task.title}\"?"),
                        message = L(
                            "删除后该定时任务将停止触发，已生成的会话消息仍会保留。",
                            "This task will stop triggering. Existing chat messages will be kept.",
                        ),
                        confirmLabel = L("删除任务", "Delete Task"),
                    ) {
                        AppStore.deleteScheduledTask(task.id)
                        Toast.makeText(context, L("已删除定时任务", "Scheduled task deleted"), Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
        return SessionContextMenu.showCustomMenu(
            context = context,
            anchorView = anchor,
            screenX = rawX,
            screenY = rawY,
            items = items,
            onProgress = onProgress,
            onDismiss = onDismiss,
        )
    }

    private class TaskDiffCallback(
        private val oldList: List<TaskListRow>,
        private val newList: List<TaskListRow>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldList.size
        override fun getNewListSize(): Int = newList.size

        override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
            val o = oldList[oldPos]
            val n = newList[newPos]
            return when {
                o is TaskListRow.FilterBar && n is TaskListRow.FilterBar -> true
                o is TaskListRow.TaskCard && n is TaskListRow.TaskCard -> o.task.id == n.task.id
                o is TaskListRow.EmptyState && n is TaskListRow.EmptyState -> true
                else -> false
            }
        }

        override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
            oldList[oldPos] == newList[newPos]
    }

    private inner class TasksAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int = when (currentRows[position]) {
            is TaskListRow.FilterBar -> 0
            is TaskListRow.TaskCard -> 1
            is TaskListRow.EmptyState -> 2
        }

        override fun getItemCount(): Int = currentRows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                0 -> FilterHolder(LinearLayout(parent.context))
                1 -> TaskHolder(FrameLayout(parent.context))
                else -> EmptyHolder(LinearLayout(parent.context))
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = currentRows[position]) {
                is TaskListRow.FilterBar -> (holder as FilterHolder).bind(row)
                is TaskListRow.TaskCard -> (holder as TaskHolder).bind(row)
                is TaskListRow.EmptyState -> (holder as EmptyHolder).bind(row)
            }
        }

        inner class FilterHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            init {
                root.orientation = LinearLayout.HORIZONTAL
                root.gravity = Gravity.CENTER_VERTICAL
                root.layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT,
                )
                root.setPadding(dp(16f), dp(4f), dp(16f), dp(10f))
            }

            fun bind(row: TaskListRow.FilterBar) {
                val p = AppStore.palette
                root.removeAllViews()
                val specs = listOf(
                    Triple(TaskFilter.ALL, "${TaskFilter.ALL.label} · ${row.totalCount}", row.filter == TaskFilter.ALL),
                    Triple(TaskFilter.ENABLED, "${TaskFilter.ENABLED.label} · ${row.enabledCount}", row.filter == TaskFilter.ENABLED),
                    Triple(TaskFilter.PAUSED, "${TaskFilter.PAUSED.label} · ${row.pausedCount}", row.filter == TaskFilter.PAUSED),
                )
                specs.forEachIndexed { idx, (filter, label, active) ->
                    val pill = TextView(context).apply {
                        text = label
                        textSize = 12.5f
                        typeface = if (active) fontSemibold else fontMedium
                        setTextColor(if (active) p.bgSurface else p.textSecondary)
                        background = roundedBg(
                            fillColor = if (active) p.textPrimary else p.bgElevated,
                            radiusPx = dpF(14f),
                            strokeWidthPx = if (active) 0 else dp(0.5f).coerceAtLeast(1),
                            strokeColor = p.border,
                        )
                        setPadding(dp(12f), dp(6.5f), dp(12f), dp(6.5f))
                        setOnClickListener {
                            HapticsEngine.selectionTick(it)
                            activeFilter = filter
                            refresh()
                        }
                    }
                    root.addView(
                        pill,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            if (idx > 0) marginStart = dp(8f)
                        },
                    )
                }
            }
        }

        inner class TaskHolder(val outer: FrameLayout) : RecyclerView.ViewHolder(outer) {
            private var boundTaskId: String? = null
            private var boundEnabled: Boolean? = null
            private val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(15f), dp(14f), dp(10f), dp(14f))
            }
            private val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            private val clockBadge = FrameLayout(context)
            private val clockIcon = ImageView(context)
            private val titleView = TextView(context).apply {
                textSize = 15.5f
                typeface = fontSemibold
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val toggleTrack = FrameLayout(context)
            private val toggleThumb = View(context)
            private val moreIcon = ImageView(context)
            private val moreBtn = FrameLayout(context).apply {
                addView(moreIcon, FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER))
            }

            private val promptView = TextView(context).apply {
                textSize = 13.5f
                typeface = fontRegular
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(dpF(3.5f), 1f)
            }

            private val boundSessionBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(7.5f), dp(8f), dp(7.5f))
            }
            private val boundSessionIcon = ImageView(context)
            private val boundSessionLabel = TextView(context).apply {
                textSize = 12f
                typeface = fontMedium
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val boundSessionArrow = ImageView(context)

            private val footerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            private val schedulePill = TextView(context).apply {
                textSize = 11.5f
                typeface = fontMedium
                setPadding(dp(9f), dp(4f), dp(9f), dp(4f))
            }
            private val statusView = TextView(context).apply {
                textSize = 11.5f
                typeface = fontRegular
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val runNowBtn = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(5f), dp(11f), dp(5f))
            }
            private val runNowIcon = ImageView(context)
            private val runNowLabel = TextView(context).apply {
                text = L("立即运行", "Run Now")
                textSize = 12f
                typeface = fontMedium
            }
            private val lastRunView = TextView(context).apply {
                textSize = 11f
                typeface = fontRegular
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }

            init {
                outer.layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT,
                )
                outer.clipToPadding = false
                outer.clipChildren = false
                outer.setPadding(dp(16f), dp(5f), dp(16f), dp(5f))

                clockBadge.addView(clockIcon, FrameLayout.LayoutParams(dp(15f), dp(15f), Gravity.CENTER))
                headerRow.addView(clockBadge, LinearLayout.LayoutParams(dp(28f), dp(28f)).apply { marginEnd = dp(10f) })
                headerRow.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

                toggleTrack.addView(
                    toggleThumb,
                    FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                        marginStart = dp(3f)
                    },
                )
                headerRow.addView(toggleTrack, LinearLayout.LayoutParams(dp(42f), dp(24f)).apply { marginStart = dp(8f) })
                headerRow.addView(moreBtn, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { marginStart = dp(2f) })

                card.addView(headerRow)
                card.addView(
                    promptView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = dp(8f)
                        marginEnd = dp(6f)
                    },
                )

                boundSessionBar.addView(
                    boundSessionIcon,
                    LinearLayout.LayoutParams(dp(14f), dp(14f)).apply { marginEnd = dp(7f) },
                )
                boundSessionBar.addView(boundSessionLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                boundSessionBar.addView(
                    boundSessionArrow,
                    LinearLayout.LayoutParams(dp(13f), dp(13f)).apply { marginStart = dp(6f) },
                )
                card.addView(
                    boundSessionBar,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = dp(10f)
                        marginEnd = dp(5f)
                    },
                )

                runNowBtn.addView(runNowIcon, LinearLayout.LayoutParams(dp(11f), dp(11f)).apply { marginEnd = dp(5f) })
                runNowBtn.addView(runNowLabel)

                footerRow.addView(schedulePill)
                footerRow.addView(
                    statusView,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(8f)
                        marginEnd = dp(6f)
                    },
                )
                footerRow.addView(
                    runNowBtn,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp(5f) },
                )
                card.addView(
                    footerRow,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(11f) },
                )
                card.addView(
                    lastRunView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(8f) },
                )

                outer.addView(
                    card,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }

            fun bind(row: TaskListRow.TaskCard) {
                val p = AppStore.palette
                val task = row.task
                val baseFill = p.bgSurface
                val pressedFill = if (p.isDark) 0xFF252630.toInt() else 0xFFEAEBF0.toInt()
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

                val badgeFill = if (task.isEnabled) {
                    ColorUtils.setAlphaComponent(p.accent, if (p.isDark) 42 else 22)
                } else {
                    p.bgElevated
                }
                val badgeTint = if (task.isEnabled) p.accent else p.textMuted
                clockBadge.background = roundedBg(badgeFill, dpF(9f))
                clockIcon.setImageDrawable(AppIconDrawable(AppIcon.CLOCK, badgeTint, dpF(1.85f)))

                titleView.text = task.title
                titleView.setTextColor(if (task.isEnabled) p.textPrimary else p.textSecondary)

                toggleTrack.background = roundedBg(
                    fillColor = if (task.isEnabled) p.accent else p.bgElevated,
                    radiusPx = dpF(12f),
                    strokeWidthPx = if (task.isEnabled) 0 else strokeWidth,
                    strokeColor = p.borderStrong,
                )
                toggleThumb.background = roundedBg(
                    fillColor = if (task.isEnabled) p.onAccent else p.textMuted,
                    radiusPx = dpF(9f),
                )
                val thumbShift = if (task.isEnabled) dpF(18f) else 0f
                val shouldAnimateToggle = boundTaskId == task.id && boundEnabled != null && boundEnabled != task.isEnabled
                boundTaskId = task.id
                boundEnabled = task.isEnabled
                toggleThumb.animate().cancel()
                if (shouldAnimateToggle) {
                    toggleThumb.animate()
                        .translationX(thumbShift)
                        .setDuration(150L)
                        .setInterpolator(DecelerateInterpolator(1.6f))
                        .start()
                } else {
                    toggleThumb.translationX = thumbShift
                }

                moreIcon.setImageDrawable(AppIconDrawable(AppIcon.MORE_VERTICAL, p.textMuted, dpF(1.8f)))

                promptView.text = task.prompt
                promptView.setTextColor(p.textSecondary)

                boundSessionBar.background = roundedBg(p.bgElevated, dpF(11f), strokeWidth, p.border)
                if (row.boundSessionTitle != null) {
                    val iconType = if (row.boundProjectName != null) AppIcon.FOLDER else AppIcon.CHAT
                    boundSessionIcon.setImageDrawable(AppIconDrawable(iconType, p.textSecondary, dpF(1.75f)))
                    val projPrefix = row.boundProjectName?.let { "$it · " } ?: ""
                    boundSessionLabel.text = "$projPrefix${row.boundSessionTitle}"
                    boundSessionLabel.setTextColor(p.textPrimary)
                    boundSessionArrow.visibility = View.VISIBLE
                    boundSessionArrow.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.8f)))
                    boundSessionBar.setOnClickListener {
                        HapticsEngine.selectionTick(it)
                        AppStore.selectSession(task.sessionId)
                    }
                } else if (row.boundArchivedSessionTitle != null) {
                    boundSessionIcon.setImageDrawable(AppIconDrawable(AppIcon.ARCHIVE, p.textMuted, dpF(1.75f)))
                    boundSessionLabel.text = L(
                        "所属对话「${row.boundArchivedSessionTitle}」已归档 · 轻触恢复",
                        "Chat \"${row.boundArchivedSessionTitle}\" is archived · Tap to restore",
                    )
                    boundSessionLabel.setTextColor(p.textSecondary)
                    boundSessionArrow.visibility = View.VISIBLE
                    boundSessionArrow.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.8f)))
                    boundSessionBar.setOnClickListener {
                        HapticsEngine.confirmAction(it)
                        AppStore.toggleSessionArchived(task.sessionId)
                        AppStore.selectSession(task.sessionId)
                        Toast.makeText(
                            context,
                            L("已恢复「${row.boundArchivedSessionTitle}」", "Restored \"${row.boundArchivedSessionTitle}\""),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                } else {
                    boundSessionIcon.setImageDrawable(AppIconDrawable(AppIcon.CHAT, p.textMuted, dpF(1.75f)))
                    boundSessionLabel.text = L(
                        "原对话已删除 · 立即运行将新建对话",
                        "Original chat deleted · Run Now creates a new chat",
                    )
                    boundSessionLabel.setTextColor(p.textMuted)
                    boundSessionArrow.visibility = View.GONE
                    boundSessionBar.setOnClickListener { openEditTaskModal(task) }
                }

                schedulePill.text = if (task.cadence == TaskRepeatCadence.FOUR_HOURS) {
                    task.cadence.label
                } else {
                    "${task.cadence.label} · ${task.timeLabel}"
                }
                schedulePill.setTextColor(p.textPrimary)
                schedulePill.background = roundedBg(p.bgElevated, dpF(9f))

                statusView.text = when {
                    task.isEnabled -> L("下次 ${task.nextRunLabel}", "Next ${localizeTaskTimeLabel(task.nextRunLabel)}")
                    task.nextRunLabel == "原对话已删除" ||
                        task.nextRunLabel == "单次已完成" ||
                        task.nextRunLabel == "一次性任务已完成" -> localizeTaskTimeLabel(task.nextRunLabel)
                    else -> L("已暂停", "Paused")
                }
                statusView.setTextColor(if (task.isEnabled) p.accent else p.textMuted)

                runNowBtn.background = roundedBg(p.bgElevated, dpF(11f), strokeWidth, p.border)
                runNowIcon.setImageDrawable(AppIconDrawable(AppIcon.PLAY, p.textPrimary, dpF(1.8f)))
                runNowLabel.text = L("立即运行", "Run Now")
                runNowLabel.setTextColor(p.textPrimary)

                if (task.lastRunLabel.isNullOrBlank()) {
                    lastRunView.visibility = View.GONE
                } else {
                    lastRunView.visibility = View.VISIBLE
                    lastRunView.text = L(
                        "上次执行：${task.lastRunLabel}",
                        "Last run: ${localizeTaskTimeLabel(task.lastRunLabel.orEmpty())}",
                    )
                    lastRunView.setTextColor(p.textMuted)
                }

                toggleTrack.setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    AppStore.toggleScheduledTask(task.id)
                }

                runNowBtn.setOnClickListener {
                    HapticsEngine.confirmAction(it)
                    AppStore.runScheduledTaskNow(task.id)
                    Toast.makeText(context, L("已在对话中执行「${task.title}」", "Running \"${task.title}\" in chat"), Toast.LENGTH_SHORT).show()
                }

                fun openCardMenu(
                    anchor: View,
                    rawX: Float?,
                    rawY: Float?,
                    isLongPress: Boolean,
                    onDone: (() -> Unit)? = null,
                ): SessionContextMenu.ScrubController? {
                    return showTaskContextMenu(
                        anchor = anchor,
                        rawX = rawX,
                        rawY = rawY,
                        task = task,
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
                    HapticsEngine.selectionTick(btn)
                    openCardMenu(anchor = btn, rawX = null, rawY = null, isLongPress = false)
                }

                SessionContextMenu.attachRowLongPress(
                    rowView = card,
                    onTap = { openEditTaskModal(task) },
                    onOpenMenu = { rawX, rawY, onMenuDismissed ->
                        openCardMenu(anchor = card, rawX = rawX, rawY = rawY, isLongPress = true, onDone = onMenuDismissed)
                    },
                )
            }
        }

        inner class EmptyHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            private val titleView = TextView(context).apply {
                textSize = 15.5f
                typeface = fontSemibold
                gravity = Gravity.CENTER
            }
            private val createBtn = TextView(context).apply {
                text = L("+ 新建定时任务", "+ New Scheduled Task")
                textSize = 13f
                typeface = fontMedium
                gravity = Gravity.CENTER
                setPadding(dp(16f), dp(9.5f), dp(16f), dp(9.5f))
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    openCreateTaskModal()
                }
            }

            init {
                root.orientation = LinearLayout.VERTICAL
                root.gravity = Gravity.CENTER
                root.layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT,
                )
                root.setPadding(dp(32f), dp(64f), dp(32f), dp(64f))
                root.addView(titleView)
                root.addView(
                    createBtn,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(14f) },
                )
            }

            fun bind(row: TaskListRow.EmptyState) {
                val p = AppStore.palette
                titleView.text = row.title
                titleView.setTextColor(p.textPrimary)
                if (row.showCreateBtn) {
                    createBtn.text = L("+ 新建定时任务", "+ New Scheduled Task")
                    createBtn.visibility = View.VISIBLE
                    createBtn.setTextColor(p.bgSurface)
                    createBtn.background = roundedBg(p.textPrimary, dpF(14f))
                } else {
                    createBtn.visibility = View.GONE
                }
            }
        }
    }
}
