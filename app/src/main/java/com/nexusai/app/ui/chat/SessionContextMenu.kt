package com.nexusai.app.ui.chat

import android.content.Context
import android.content.Intent
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.PinnableKind
import com.nexusai.app.model.PinnableTile
import com.nexusai.app.model.ProjectItem
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.MonochromeDialog
import kotlin.math.hypot

/**
 * ChatGPT-style contextual popup menus for Projects and Sessions across Sidebar Drawer,
 * Project Overview, and Active Conversation screen, with continuous hold-to-scrub & LRA haptics.
 */
object SessionContextMenu {

    interface ScrubController {
        fun onMove(rawX: Float, rawY: Float)
        fun onRelease(rawX: Float, rawY: Float, draggedEnough: Boolean)
        fun onCancel() {}
    }

    data class MenuActionItem(
        val icon: AppIcon,
        val label: String,
        val isDestructive: Boolean = false,
        val showDividerAbove: Boolean = false,
        val onSelect: () -> Unit,
    )

    private data class RenderedMenuRow(
        val view: LinearLayout,
        val item: MenuActionItem,
    )

    /**
     * Attaches a silky 350ms long-press recognizer with 90ms LRA press anticipation,
     * spring scale recoil, and continuous hold-and-scrub selection with per-row LRA ticks.
     */
    fun attachRowLongPress(
        rowView: View,
        onTap: () -> Unit,
        onOpenMenu: (rawX: Float, rawY: Float, onMenuDismissed: () -> Unit) -> ScrubController?,
    ) {
        val touchSlop = ViewConfiguration.get(rowView.context).scaledTouchSlop
        val scrubStartSlop = rowView.dpF(14f)

        var downRawX = 0f
        var downRawY = 0f
        var isLongPressed = false
        var cancelledBeforeTrigger = false
        var activeScrub: ScrubController? = null

        val anticipationRunnable = Runnable {
            if (!cancelledBeforeTrigger && !isLongPressed && rowView.isAttachedToWindow) {
                HapticsEngine.pressAnticipation(rowView)
                rowView.animate()
                    .scaleX(0.974f)
                    .scaleY(0.974f)
                    .setDuration(150L)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()
            }
        }

        val longPressRunnable = Runnable {
            if (!cancelledBeforeTrigger && rowView.isAttachedToWindow) {
                isLongPressed = true
                rowView.parent?.requestDisallowInterceptTouchEvent(true)
                HapticsEngine.contextMenuPop(rowView)
                rowView.animate().cancel()
                activeScrub = onOpenMenu(downRawX, downRawY) {
                    activeScrub = null
                    rowView.animate().cancel()
                    rowView.scaleX = 1f
                    rowView.scaleY = 1f
                }
            }
        }

        rowView.isClickable = true
        rowView.setOnClickListener { v ->
            HapticsEngine.selectionTick(v)
            onTap()
        }
        rowView.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.removeCallbacks(anticipationRunnable)
                    v.removeCallbacks(longPressRunnable)
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    isLongPressed = false
                    cancelledBeforeTrigger = false
                    activeScrub = null
                    v.postDelayed(anticipationRunnable, 90L)
                    v.postDelayed(longPressRunnable, 350L)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (isLongPressed) {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        activeScrub?.onMove(ev.rawX, ev.rawY)
                        true
                    } else if (!cancelledBeforeTrigger) {
                        val dist = hypot(ev.rawX - downRawX, ev.rawY - downRawY)
                        if (dist > touchSlop) {
                            cancelledBeforeTrigger = true
                            v.removeCallbacks(anticipationRunnable)
                            v.removeCallbacks(longPressRunnable)
                            v.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                            false
                        } else {
                            true
                        }
                    } else {
                        false
                    }
                }

                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(anticipationRunnable)
                    v.removeCallbacks(longPressRunnable)
                    if (isLongPressed) {
                        val draggedEnough = hypot(ev.rawX - downRawX, ev.rawY - downRawY) > scrubStartSlop
                        activeScrub?.onRelease(ev.rawX, ev.rawY, draggedEnough)
                        true
                    } else if (!cancelledBeforeTrigger) {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                        v.performClick()
                        true
                    } else {
                        false
                    }
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(anticipationRunnable)
                    v.removeCallbacks(longPressRunnable)
                    cancelledBeforeTrigger = true
                    if (isLongPressed) {
                        isLongPressed = false
                        activeScrub?.onCancel()
                        activeScrub = null
                    }
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                    false
                }

                else -> false
            }
        }
    }

    fun showForProject(
        context: Context,
        anchorView: View,
        rawX: Float?,
        rawY: Float?,
        project: ProjectItem,
        onProgress: ((Float) -> Unit)? = null,
        onDismiss: () -> Unit,
    ): ScrubController? {
        val isDocked = AppStore.dockItems.any { it.targetId == project.id }
        val items = listOf(
            MenuActionItem(
                icon = if (project.isPinned) AppIcon.UNPIN else AppIcon.PIN,
                label = if (project.isPinned) "取消置顶项目" else "置顶项目",
            ) {
                val pinned = AppStore.toggleProjectPinned(project.id)
                HapticsEngine.confirmAction(anchorView)
                Toast.makeText(
                    context,
                    if (pinned) "已置顶项目「${project.name}」" else "已取消置顶「${project.name}」",
                    Toast.LENGTH_SHORT,
                ).show()
            },
            MenuActionItem(
                icon = AppIcon.PANEL,
                label = if (isDocked) "从底栏移出" else "固定到底栏",
            ) {
                HapticsEngine.confirmAction(anchorView)
                if (isDocked) {
                    AppStore.unpinDockItem("dock_${project.id}")
                    Toast.makeText(context, "已从底栏移出「${project.name}」", Toast.LENGTH_SHORT).show()
                } else {
                    val tile = PinnableTile(
                        id = "tile_${project.id}",
                        title = project.name,
                        subtitle = project.subtitle,
                        badge = "项目",
                        icon = AppIcon.FOLDER,
                        accentColor = project.accentColor,
                        kind = PinnableKind.PROJECT,
                        targetId = project.id,
                    )
                    val ok = AppStore.pinTileToDock(tile, AppStore.dockItems.size)
                    Toast.makeText(
                        context,
                        if (ok) "已固定「${project.name}」到底栏" else "底栏已满（最多 ${AppStore.MAX_DOCK_ITEMS} 项）",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            },
            MenuActionItem(
                icon = AppIcon.EDIT,
                label = "编辑项目信息",
            ) {
                HapticsEngine.selectionTick(anchorView)
                MonochromeDialog.showEditProject(context, project)
            },
            MenuActionItem(
                icon = AppIcon.TRASH,
                label = "删除项目",
                isDestructive = true,
                showDividerAbove = true,
            ) {
                showDeleteProjectConfirmation(context, anchorView, rawX, rawY, project)
            },
        )
        return showMenu(
            context = context,
            anchorView = anchorView,
            screenX = rawX,
            screenY = rawY,
            headerTitle = null,
            items = items,
            onProgress = onProgress,
            onDismiss = onDismiss,
        )
    }

    fun showForDrawerSession(
        context: Context,
        anchorView: View,
        rawX: Float?,
        rawY: Float?,
        session: ChatSession,
        onProgress: ((Float) -> Unit)? = null,
        onDismiss: () -> Unit,
    ): ScrubController? {
        val items = buildList {
            add(
                MenuActionItem(
                    icon = if (session.isPinned) AppIcon.UNPIN else AppIcon.PIN,
                    label = if (session.isPinned) "取消置顶" else "置顶",
                ) {
                    val pinned = AppStore.toggleSessionPinned(session.id)
                    HapticsEngine.confirmAction(anchorView)
                    Toast.makeText(context, if (pinned) "已置顶会话" else "已取消置顶", Toast.LENGTH_SHORT).show()
                },
            )
            add(
                MenuActionItem(icon = AppIcon.EDIT, label = "重命名") {
                    HapticsEngine.selectionTick(anchorView)
                    MonochromeDialog.showRenameSession(context, session)
                },
            )
            if (session.projectId == null) {
                add(
                    MenuActionItem(icon = AppIcon.FOLDER_INPUT, label = "添加到项目") {
                        HapticsEngine.selectionTick(anchorView)
                        showProjectPickerPopover(context, anchorView, rawX, rawY, session, keepInBackground = true)
                    },
                )
            } else {
                add(
                    MenuActionItem(icon = AppIcon.FOLDER_OUTPUT, label = "从项目中移除") {
                        HapticsEngine.confirmAction(anchorView)
                        AppStore.moveSessionToProject(session.id, null)
                        Toast.makeText(context, "已移回「聊天」独立列表", Toast.LENGTH_SHORT).show()
                    },
                )
            }
            add(
                MenuActionItem(icon = AppIcon.ARCHIVE, label = "归档") {
                    HapticsEngine.confirmAction(anchorView)
                    AppStore.toggleSessionArchived(session.id)
                    Toast.makeText(context, "已归档，可在侧栏底部设置中查看", Toast.LENGTH_SHORT).show()
                },
            )
            add(
                MenuActionItem(
                    icon = AppIcon.LOCK,
                    label = if (session.isLocked) "解锁聊天" else "锁定聊天",
                ) {
                    val locked = AppStore.toggleSessionLocked(session.id)
                    HapticsEngine.confirmAction(anchorView)
                    Toast.makeText(
                        context,
                        if (locked) "已锁定聊天，防止误删" else "已解除聊天锁定",
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
            add(
                MenuActionItem(
                    icon = AppIcon.TRASH,
                    label = "删除",
                    isDestructive = true,
                    showDividerAbove = true,
                ) {
                    requestDeleteSession(context, anchorView, rawX, rawY, session)
                },
            )
        }
        return showMenu(
            context = context,
            anchorView = anchorView,
            screenX = rawX,
            screenY = rawY,
            headerTitle = null,
            items = items,
            onProgress = onProgress,
            onDismiss = onDismiss,
        )
    }

    fun showForProjectSession(
        context: Context,
        anchorView: View,
        rawX: Float?,
        rawY: Float?,
        session: ChatSession,
        onProgress: ((Float) -> Unit)? = null,
        onDismiss: () -> Unit,
    ): ScrubController? {
        val items = listOf(
            MenuActionItem(
                icon = if (session.isPinned) AppIcon.UNPIN else AppIcon.PIN,
                label = if (session.isPinned) "取消置顶" else "置顶",
            ) {
                val pinned = AppStore.toggleSessionPinned(session.id)
                HapticsEngine.confirmAction(anchorView)
                Toast.makeText(context, if (pinned) "已在项目中置顶" else "已取消置顶", Toast.LENGTH_SHORT).show()
            },
            MenuActionItem(icon = AppIcon.EDIT, label = "重命名") {
                HapticsEngine.selectionTick(anchorView)
                MonochromeDialog.showRenameSession(context, session)
            },
            MenuActionItem(icon = AppIcon.FOLDER_OUTPUT, label = "从项目中移除") {
                HapticsEngine.confirmAction(anchorView)
                AppStore.moveSessionToProject(session.id, null)
                Toast.makeText(context, "已从项目移至侧栏「聊天」", Toast.LENGTH_SHORT).show()
            },
            MenuActionItem(
                icon = AppIcon.LOCK,
                label = if (session.isLocked) "解锁聊天" else "锁定聊天",
            ) {
                val locked = AppStore.toggleSessionLocked(session.id)
                HapticsEngine.confirmAction(anchorView)
                Toast.makeText(
                    context,
                    if (locked) "已锁定聊天，防止误删" else "已解除聊天锁定",
                    Toast.LENGTH_SHORT,
                ).show()
            },
            MenuActionItem(icon = AppIcon.ARCHIVE, label = "归档") {
                HapticsEngine.confirmAction(anchorView)
                AppStore.toggleSessionArchived(session.id)
                Toast.makeText(context, "已归档会话", Toast.LENGTH_SHORT).show()
            },
            MenuActionItem(
                icon = AppIcon.TRASH,
                label = "删除",
                isDestructive = true,
                showDividerAbove = true,
            ) {
                requestDeleteSession(context, anchorView, rawX, rawY, session)
            },
        )
        return showMenu(
            context = context,
            anchorView = anchorView,
            screenX = rawX,
            screenY = rawY,
            headerTitle = null,
            items = items,
            onProgress = onProgress,
            onDismiss = onDismiss,
        )
    }

    fun showForActiveConversation(
        context: Context,
        anchorBtn: View,
        session: ChatSession,
        onStartInChatSearch: () -> Unit,
    ) {
        val isSubagent = session.parentSessionId != null
        val items = buildList {
            add(
                MenuActionItem(icon = AppIcon.SHARE, label = "分享") {
                    HapticsEngine.confirmAction(anchorBtn)
                    val summary = if (session.messages.isEmpty()) {
                        "${session.title} (Milo)"
                    } else {
                        "${session.title}\n\n" + session.messages.joinToString("\n\n") { msg ->
                            val prefix = if (msg.isUser) "我: " else "AI: "
                            val codeBlock = if (!msg.codeSnippet.isNullOrBlank()) {
                                "\n```\n${msg.codeSnippet}\n```"
                            } else {
                                ""
                            }
                            prefix + msg.text + codeBlock
                        }
                    }
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, session.title)
                        putExtra(Intent.EXTRA_TEXT, summary)
                    }
                    try {
                        context.startActivity(Intent.createChooser(shareIntent, "分享对话"))
                    } catch (_: Throwable) {
                        Toast.makeText(context, "未找到可用的分享应用", Toast.LENGTH_SHORT).show()
                    }
                },
            )
            if (isSubagent) {
                add(
                    MenuActionItem(icon = AppIcon.UNLINK, label = "分离为独立对话") {
                        val ok = AppStore.detachSubagent(session.id)
                        if (ok) {
                            HapticsEngine.confirmAction(anchorBtn)
                            Toast.makeText(context, "已分离为独立对话", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            } else {
                add(
                    MenuActionItem(
                        icon = if (session.isPinned) AppIcon.UNPIN else AppIcon.PIN,
                        label = if (session.isPinned) "取消置顶" else "置顶",
                    ) {
                        val pinned = AppStore.toggleSessionPinned(session.id)
                        HapticsEngine.confirmAction(anchorBtn)
                        Toast.makeText(context, if (pinned) "已置顶当前对话" else "已取消置顶", Toast.LENGTH_SHORT).show()
                    },
                )
            }
            add(
                MenuActionItem(icon = AppIcon.EDIT, label = "重命名") {
                    HapticsEngine.selectionTick(anchorBtn)
                    MonochromeDialog.showRenameSession(context, session)
                },
            )
            if (!isSubagent) {
                if (session.projectId != null) {
                    add(
                        MenuActionItem(icon = AppIcon.FOLDER_OUTPUT, label = "从项目中移除") {
                            HapticsEngine.confirmAction(anchorBtn)
                            AppStore.moveSessionToProject(session.id, null)
                            Toast.makeText(context, "已移回独立对话", Toast.LENGTH_SHORT).show()
                        },
                    )
                } else {
                    add(
                        MenuActionItem(icon = AppIcon.FOLDER_INPUT, label = "添加到项目") {
                            HapticsEngine.selectionTick(anchorBtn)
                            showProjectPickerPopover(
                                context = context,
                                anchorView = anchorBtn,
                                rawX = null,
                                rawY = null,
                                session = session,
                            )
                        },
                    )
                }
            }
            add(
                MenuActionItem(icon = AppIcon.SEARCH, label = "在聊天中查找") {
                    HapticsEngine.selectionTick(anchorBtn)
                    onStartInChatSearch()
                },
            )
            add(
                MenuActionItem(
                    icon = AppIcon.LOCK,
                    label = if (session.isLocked) "解锁聊天" else "锁定聊天",
                ) {
                    val locked = AppStore.toggleSessionLocked(session.id)
                    HapticsEngine.confirmAction(anchorBtn)
                    Toast.makeText(context, if (locked) "已锁定当前聊天" else "已解除锁定", Toast.LENGTH_SHORT).show()
                },
            )
            add(
                MenuActionItem(icon = AppIcon.ARCHIVE, label = "归档") {
                    if (isSubagent && session.subagentStatus == com.nexusai.app.model.SubAgentStatus.RUNNING) {
                        HapticsEngine.destructiveWarning(anchorBtn)
                        Toast.makeText(context, "子代理正在运行中，请先停止后再归档", Toast.LENGTH_SHORT).show()
                    } else {
                        HapticsEngine.confirmAction(anchorBtn)
                        AppStore.toggleSessionArchived(session.id)
                        Toast.makeText(context, "已归档会话", Toast.LENGTH_SHORT).show()
                    }
                },
            )
            add(
                MenuActionItem(
                    icon = AppIcon.TRASH,
                    label = "删除",
                    isDestructive = true,
                    showDividerAbove = true,
                ) {
                    val loc = IntArray(2)
                    anchorBtn.getLocationOnScreen(loc)
                    requestDeleteSession(
                        context = context,
                        anchorView = anchorBtn,
                        rawX = loc[0] + anchorBtn.width * 0.5f,
                        rawY = loc[1] + anchorBtn.height * 0.5f,
                        session = session,
                    )
                },
            )
        }
        showMenu(
            context = context,
            anchorView = anchorBtn,
            screenX = null,
            screenY = null,
            headerTitle = session.title,
            items = items,
            onDismiss = {},
        )
    }

    fun showArchivedSessionsPopover(context: Context, anchorView: View) {
        AnchoredPopover.show(
            context = context,
            anchorView = anchorView,
            preferredWidthDp = 290f,
        ) { dismissPopover ->
            val p = AppStore.palette
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(
                    fillColor = if (p.isDark) 0xFF22232B.toInt() else p.bgSurface,
                    radiusPx = context.dpF(20f),
                    strokeWidthPx = context.dp(0.5f).coerceAtLeast(1),
                    strokeColor = p.borderStrong,
                )
                setPadding(context.dp(14f), context.dp(14f), context.dp(14f), context.dp(14f))
            }
            applySoftShadow(card, 18f)

            val archivedCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }

            fun rebuildArchivedList() {
                archivedCol.removeAllViews()
                val archived = AppStore.archivedSessions()
                archivedCol.addView(
                    TextView(context).apply {
                        text = "已归档会话 (${archived.size})"
                        textSize = 15f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = context.dp(10f) },
                )

                if (archived.isEmpty()) {
                    archivedCol.addView(
                        TextView(context).apply {
                            text = "暂无已归档会话"
                            textSize = 13f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            setPadding(context.dp(4f), context.dp(10f), context.dp(4f), context.dp(10f))
                        },
                    )
                    return
                }

                archived.forEachIndexed { idx, sess ->
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(context.dp(4f), context.dp(9f), context.dp(4f), context.dp(9f))
                    }
                    row.addView(
                        TextView(context).apply {
                            text = sess.title
                            textSize = 13.5f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    row.addView(
                        TextView(context).apply {
                            text = "恢复"
                            textSize = 12f
                            typeface = fontMedium
                            setTextColor(p.accent)
                            setPadding(context.dp(8f), context.dp(4f), context.dp(8f), context.dp(4f))
                            setOnClickListener {
                                HapticsEngine.confirmAction(it)
                                AppStore.toggleSessionArchived(sess.id)
                                Toast.makeText(context, "已恢复「${sess.title}」", Toast.LENGTH_SHORT).show()
                                rebuildArchivedList()
                            }
                        },
                    )
                    row.addView(
                        TextView(context).apply {
                            text = "删除"
                            textSize = 12f
                            typeface = fontMedium
                            setTextColor(p.danger)
                            setPadding(context.dp(6f), context.dp(4f), context.dp(2f), context.dp(4f))
                            setOnClickListener {
                                if (sess.isLocked) {
                                    HapticsEngine.destructiveWarning(it)
                                    Toast.makeText(context, "该聊天已锁定，请先解锁", Toast.LENGTH_SHORT).show()
                                } else {
                                    HapticsEngine.destructiveWarning(it)
                                    MonochromeDialog.showConfirmDestructive(
                                        context = context,
                                        title = "删除已归档会话",
                                        message = "确定要永久删除「${sess.title}」吗？删除后无法恢复。",
                                        confirmLabel = "删除",
                                    ) {
                                        AppStore.deleteSession(sess.id)
                                        rebuildArchivedList()
                                    }
                                }
                            }
                        },
                    )
                    archivedCol.addView(row)
                    if (idx < archived.lastIndex) {
                        archivedCol.addView(makeDivider(context, p.border))
                    }
                }
            }

            rebuildArchivedList()
            val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
            scroll.addView(archivedCol)
            card.addView(scroll)
            card
        }
    }

    fun showCustomMenu(
        context: Context,
        anchorView: View,
        screenX: Float? = null,
        screenY: Float? = null,
        headerTitle: String? = null,
        items: List<MenuActionItem>,
        onProgress: ((Float) -> Unit)? = null,
        onDismiss: () -> Unit = {},
    ): ScrubController? = showMenu(
        context = context,
        anchorView = anchorView,
        screenX = screenX,
        screenY = screenY,
        headerTitle = headerTitle,
        items = items,
        onProgress = onProgress,
        onDismiss = onDismiss,
    )

    private fun showMenu(
        context: Context,
        anchorView: View,
        screenX: Float?,
        screenY: Float?,
        headerTitle: String?,
        items: List<MenuActionItem>,
        onProgress: ((Float) -> Unit)? = null,
        onDismiss: () -> Unit,
    ): ScrubController? {
        val p = AppStore.palette
        val menuBgColor = if (p.isDark) 0xFF23242D.toInt() else p.bgSurface
        val hoverBgColor = if (p.isDark) 0x1AFFFFFF else 0x0F000000

        val renderedRows = mutableListOf<RenderedMenuRow>()
        var hoveredIndex = -1
        var cardRef: LinearLayout? = null
        var dismissHandle: AnchoredPopover.Handle? = null

        val builder: (dismiss: () -> Unit) -> View = { dismissPopover ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(
                    fillColor = menuBgColor,
                    radiusPx = context.dpF(20f),
                    strokeWidthPx = context.dp(0.5f).coerceAtLeast(1),
                    strokeColor = p.borderStrong,
                )
                setPadding(context.dp(6f), context.dp(6f), context.dp(6f), context.dp(6f))
            }
            applySoftShadow(card, 18f)
            cardRef = card

            if (!headerTitle.isNullOrBlank()) {
                card.addView(
                    TextView(context).apply {
                        text = headerTitle
                        textSize = 12.5f
                        typeface = fontMedium
                        setTextColor(p.textMuted)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(context.dp(12f), context.dp(8f), context.dp(12f), context.dp(9f))
                    },
                )
                card.addView(
                    View(context).apply { setBackgroundColor(p.border) },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        context.dp(0.5f).coerceAtLeast(1),
                    ).apply {
                        topMargin = context.dp(1f)
                        bottomMargin = context.dp(4f)
                    },
                )
            }

            items.forEachIndexed { idx, item ->
                if (item.showDividerAbove && idx > 0) {
                    card.addView(
                        View(context).apply { setBackgroundColor(p.border) },
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            context.dp(0.5f).coerceAtLeast(1),
                        ).apply {
                            topMargin = context.dp(4f)
                            bottomMargin = context.dp(4f)
                        },
                    )
                }

                val tint = if (item.isDestructive) p.danger else p.textPrimary
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(12f), context.dp(11f), context.dp(12f), context.dp(11f))
                    setOnClickListener {
                        dismissPopover()
                        item.onSelect()
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(18f), context.dp(18f)).apply {
                            marginEnd = context.dp(12f)
                        }
                        setImageDrawable(AppIconDrawable(item.icon, tint, context.dpF(1.8f)))
                    },
                )
                row.addView(
                    TextView(context).apply {
                        text = item.label
                        textSize = 14.5f
                        typeface = if (item.isDestructive) fontMedium else fontRegular
                        setTextColor(tint)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                card.addView(
                    row,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
                renderedRows.add(RenderedMenuRow(row, item))
            }

            val scroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                clipToPadding = false
                clipChildren = false
            }
            scroll.addView(card)
            scroll
        }

        dismissHandle = if (screenX != null && screenY != null) {
            AnchoredPopover.showAtPoint(
                context = context,
                anchorView = anchorView,
                screenX = screenX,
                screenY = screenY,
                preferredWidthDp = 236f,
                onProgress = onProgress,
                onDismiss = onDismiss,
                contentBuilder = builder,
            )
        } else {
            AnchoredPopover.show(
                context = context,
                anchorView = anchorView,
                preferredWidthDp = 244f,
                onProgress = onProgress,
                onDismiss = onDismiss,
                contentBuilder = builder,
            )
        }

        val tmpLoc = IntArray(2)

        fun hitTestRow(rawX: Float, rawY: Float): Int {
            for (i in renderedRows.indices) {
                val r = renderedRows[i].view
                if (!r.isShown) continue
                r.getLocationOnScreen(tmpLoc)
                val left = tmpLoc[0].toFloat()
                val top = tmpLoc[1].toFloat()
                val right = left + r.width
                val bottom = top + r.height
                if (rawX >= left && rawX <= right && rawY >= top && rawY <= bottom) {
                    return i
                }
            }
            return -1
        }

        fun setHover(newIndex: Int) {
            if (newIndex == hoveredIndex) return
            if (hoveredIndex in renderedRows.indices) {
                renderedRows[hoveredIndex].view.background = null
            }
            hoveredIndex = newIndex
            if (hoveredIndex in renderedRows.indices) {
                val targetRow = renderedRows[hoveredIndex]
                targetRow.view.background = roundedBg(hoverBgColor, context.dpF(12f))
                val triggerTarget = cardRef ?: targetRow.view
                if (targetRow.item.isDestructive) {
                    HapticsEngine.destructiveWarning(triggerTarget)
                } else {
                    HapticsEngine.menuHoverTick(triggerTarget)
                }
            }
        }

        return object : ScrubController {
            override fun onMove(rawX: Float, rawY: Float) {
                setHover(hitTestRow(rawX, rawY))
            }

            override fun onRelease(rawX: Float, rawY: Float, draggedEnough: Boolean) {
                val hit = hitTestRow(rawX, rawY)
                if (draggedEnough && hit in renderedRows.indices) {
                    val chosen = renderedRows[hit].item
                    dismissHandle?.dismiss()
                    chosen.onSelect()
                } else {
                    setHover(-1)
                }
            }

            override fun onCancel() {
                setHover(-1)
                dismissHandle?.dismiss()
            }
        }
    }

    private fun showProjectPickerPopover(
        context: Context,
        anchorView: View,
        rawX: Float?,
        rawY: Float?,
        session: ChatSession,
        keepInBackground: Boolean = false,
    ) {
        val buildContent: (dismiss: () -> Unit) -> View = { dismissPopover ->
            val p = AppStore.palette
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(
                    fillColor = if (p.isDark) 0xFF23242D.toInt() else p.bgSurface,
                    radiusPx = context.dpF(20f),
                    strokeWidthPx = context.dp(0.5f).coerceAtLeast(1),
                    strokeColor = p.borderStrong,
                )
                setPadding(context.dp(14f), context.dp(14f), context.dp(14f), context.dp(14f))
            }
            applySoftShadow(card, 18f)

            card.addView(
                TextView(context).apply {
                    text = "添加到项目"
                    textSize = 15f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = context.dp(10f) },
            )

            val listCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }

            AppStore.projects.forEachIndexed { idx, proj ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(8f), context.dp(10f), context.dp(8f), context.dp(10f))
                    setOnClickListener {
                        HapticsEngine.confirmAction(it)
                        AppStore.moveSessionToProject(session.id, proj.id, keepInBackground = keepInBackground)
                        Toast.makeText(context, "已添加到项目「${proj.name}」", Toast.LENGTH_SHORT).show()
                        dismissPopover()
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)).apply {
                            marginEnd = context.dp(10f)
                        }
                        setImageDrawable(AppIconDrawable(AppIcon.FOLDER, proj.accentColor, context.dpF(1.85f)))
                    },
                )
                row.addView(
                    TextView(context).apply {
                        text = proj.name
                        textSize = 14f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                row.addView(
                    TextView(context).apply {
                        text = "移入"
                        textSize = 12f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                )
                listCol.addView(row)
                if (idx < AppStore.projects.lastIndex) {
                    listCol.addView(makeDivider(context, p.border))
                }
            }

            if (AppStore.projects.isNotEmpty()) {
                listCol.addView(makeDivider(context, p.border))
            }
            val newProjRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(8f), context.dp(11f), context.dp(8f), context.dp(6f))
                setOnClickListener {
                    HapticsEngine.selectionTick(it)
                    dismissPopover()
                    showCreateAndMoveProjectDialog(context, session, keepInBackground = keepInBackground)
                }
            }
            newProjRow.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)).apply {
                        marginEnd = context.dp(10f)
                    }
                    setImageDrawable(AppIconDrawable(AppIcon.PLUS, p.accent, context.dpF(2.0f)))
                },
            )
            newProjRow.addView(
                TextView(context).apply {
                    text = "新建项目并移入"
                    textSize = 14f
                    typeface = fontMedium
                    setTextColor(p.accent)
                },
            )
            listCol.addView(newProjRow)

            val listScroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                addView(listCol)
            }
            card.addView(listScroll)
            card
        }

        if (rawX != null && rawY != null) {
            AnchoredPopover.showAtPoint(
                context = context,
                anchorView = anchorView,
                screenX = rawX,
                screenY = rawY,
                preferredWidthDp = 256f,
                contentBuilder = buildContent,
            )
        } else {
            AnchoredPopover.show(
                context = context,
                anchorView = anchorView,
                preferredWidthDp = 256f,
                contentBuilder = buildContent,
            )
        }
    }

    private fun showCreateAndMoveProjectDialog(
        context: Context,
        session: ChatSession,
        keepInBackground: Boolean = false,
    ) {
        MonochromeDialog.showCreateProject(
            context = context,
            title = "新建项目并移入",
            confirmLabel = "创建并移入",
            showDescription = false,
        ) { name, _ ->
            val proj = AppStore.createProject(name = name, subtitle = "")
            AppStore.moveSessionToProject(session.id, proj.id, keepInBackground = keepInBackground)
            if (!keepInBackground) {
                AppStore.selectSession(session.id)
            }
            Toast.makeText(context, "已移入新项目「${proj.name}」", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestDeleteSession(
        context: Context,
        anchorView: View,
        rawX: Float?,
        rawY: Float?,
        session: ChatSession,
    ) {
        if (session.isLocked) {
            HapticsEngine.destructiveWarning(anchorView)
            Toast.makeText(context, "该聊天已锁定，请先解锁后再删除", Toast.LENGTH_SHORT).show()
            return
        }
        HapticsEngine.destructiveWarning(anchorView)
        val shortTitle = if (session.title.length > 14) session.title.take(14) + "…" else session.title
        showConfirmDestructivePopover(
            context = context,
            anchorView = anchorView,
            rawX = rawX,
            rawY = rawY,
            title = "删除「$shortTitle」？",
            message = "删除后无法恢复该会话中的消息记录。",
            confirmLabel = "删除",
        ) {
            AppStore.deleteSession(session.id)
            HapticsEngine.confirmAction(anchorView)
            Toast.makeText(context, "已删除会话", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDeleteProjectConfirmation(
        context: Context,
        anchorView: View,
        rawX: Float?,
        rawY: Float?,
        project: ProjectItem,
    ) {
        HapticsEngine.destructiveWarning(anchorView)
        showConfirmDestructivePopover(
            context = context,
            anchorView = anchorView,
            rawX = rawX,
            rawY = rawY,
            title = "删除项目「${project.name}」？",
            message = "项目文件夹将被移除，原项目内会话将安全迁移至「聊天」独立列表。",
            confirmLabel = "删除项目",
        ) {
            AppStore.deleteProject(project.id)
            HapticsEngine.confirmAction(anchorView)
            Toast.makeText(context, "已删除项目「${project.name}」", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showConfirmDestructivePopover(
        context: Context,
        anchorView: View,
        rawX: Float?,
        rawY: Float?,
        title: String,
        message: String,
        confirmLabel: String,
        onConfirm: () -> Unit,
    ) {
        val buildContent: (dismiss: () -> Unit) -> View = { dismissPopover ->
            val p = AppStore.palette
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(
                    fillColor = if (p.isDark) 0xFF23242D.toInt() else p.bgSurface,
                    radiusPx = context.dpF(20f),
                    strokeWidthPx = context.dp(0.5f).coerceAtLeast(1),
                    strokeColor = p.borderStrong,
                )
                setPadding(context.dp(16f), context.dp(15f), context.dp(16f), context.dp(15f))
            }
            applySoftShadow(card, 18f)

            card.addView(
                TextView(context).apply {
                    text = title
                    textSize = 15.5f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
            )
            card.addView(
                TextView(context).apply {
                    text = message
                    textSize = 12.5f
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                    setLineSpacing(context.dpF(3f), 1f)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = context.dp(6f)
                    bottomMargin = context.dp(14f)
                },
            )

            val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val cancelBtn = TextView(context).apply {
                text = "取消"
                textSize = 13f
                typeface = fontMedium
                gravity = Gravity.CENTER
                setTextColor(p.textSecondary)
                background = roundedBg(p.bgElevated, context.dpF(12f))
                setPadding(context.dp(10f), context.dp(10f), context.dp(10f), context.dp(10f))
                setOnClickListener { dismissPopover() }
            }
            val confirmBtn = TextView(context).apply {
                text = confirmLabel
                textSize = 13f
                typeface = fontSemibold
                gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                background = roundedBg(p.danger, context.dpF(12f))
                setPadding(context.dp(10f), context.dp(10f), context.dp(10f), context.dp(10f))
                setOnClickListener {
                    dismissPopover()
                    onConfirm()
                }
            }
            btnRow.addView(
                cancelBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(8f)
                },
            )
            btnRow.addView(confirmBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(btnRow)
            card
        }

        if (rawX != null && rawY != null) {
            AnchoredPopover.showAtPoint(
                context = context,
                anchorView = anchorView,
                screenX = rawX,
                screenY = rawY,
                preferredWidthDp = 264f,
                contentBuilder = buildContent,
            )
        } else {
            AnchoredPopover.show(
                context = context,
                anchorView = anchorView,
                preferredWidthDp = 264f,
                contentBuilder = buildContent,
            )
        }
    }
}
