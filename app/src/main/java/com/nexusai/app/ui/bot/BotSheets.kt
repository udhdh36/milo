package com.nexusai.app.ui.bot

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.TextUtils
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applyReadableBodyStyle
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.BotAvatarCategory
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotForwardRecord
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotRunDiffCard
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.chat.ModelSelectorSheet
import com.nexusai.app.ui.chat.SelectableProseTextView
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog
import kotlin.math.roundToInt

/**
 * 120Hz C++20 spring full-screen right-to-left pushed pages & centered Quiet Luxury modals
 * for Bot avatar selection, text selection reader, workspace binding, prompt queue management,
 * Run Diff review, process audit logs, and forward pickers (zero bottom-sliding sheets).
 */
object BotSheets {

    fun showAvatarPickerSheet(
        context: Context,
        initialStyle: BotAvatarStyle,
        initialColor: Int,
        onConfirm: (BotAvatarStyle, Int) -> Unit,
    ) {
        showPushedPageDialog(
            context = context,
            title = L("选择助手头像", "Choose Bot Avatar"),
            subtitle = null,
            hasTextInput = false,
        ) { ctx, dialog, body ->
            val p = AppStore.palette

            var selectedStyle = initialStyle
            var selectedColor = initialColor
            var hasCustomColor = initialColor != initialStyle.defaultColor
            var selectedCategory: BotAvatarCategory? = null

            val swatches = listOf(
                0xFF171717.toInt(),
                0xFF7357FF.toInt(),
                0xFF129E68.toInt(),
                0xFFF05A43.toInt(),
                0xFF2B6BE6.toInt(),
                0xFFE68A15.toInt(),
                0xFFDC477D.toInt(),
                0xFF0E94A6.toInt(),
                0xFF4F46E5.toInt(),
                0xFF9333EA.toInt(),
            )

            // Live borderless preview banner
            val previewHero = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_XY
            }
            val previewName = TextView(ctx).apply {
                textSize = 17f
                typeface = fontSemibold
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val previewCat = TextView(ctx).apply {
                textSize = 13.5f
                typeface = fontRegular
                setTextColor(p.textMuted)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val resetColorChip = TextView(ctx).apply {
                text = L("默认色", "Default")
                textSize = 13f
                typeface = fontMedium
                setTextColor(p.textSecondary)
                setPadding(ctx.dp(11f), ctx.dp(6f), ctx.dp(11f), ctx.dp(6f))
                background = roundedBg(p.bgSurface, ctx.dpF(10f), ctx.dp(0.5f).coerceAtLeast(1), p.borderStrong)
            }
            val previewCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(14f), ctx.dp(12f), ctx.dp(14f), ctx.dp(12f))
                background = roundedBg(p.bgElevated, ctx.dpF(16f), ctx.dp(0.5f).coerceAtLeast(1), p.borderStrong)
            }
            previewCard.addView(
                previewHero,
                LinearLayout.LayoutParams(ctx.dp(64f), ctx.dp(64f)).apply { marginEnd = ctx.dp(14f) },
            )
            val previewMetaCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            previewMetaCol.addView(previewName)
            previewMetaCol.addView(
                previewCat,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ctx.dp(2f)
                },
            )
            previewCard.addView(previewMetaCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            previewCard.addView(resetColorChip)
            body.addView(
                previewCard,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )

            val swatchRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            body.addView(
                HorizontalScrollView(ctx).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(swatchRow)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )

            val categoryRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            body.addView(
                HorizontalScrollView(ctx).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(categoryRow)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )

            val gridHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            body.addView(
                gridHost,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(14f)
                },
            )

            lateinit var confirmBtn: TextView

            fun refreshPickerUi() {
                previewHero.setImageDrawable(BotAvatarDrawable(selectedStyle, selectedColor))
                previewName.text = selectedStyle.label
                previewCat.text = selectedStyle.category.label
                resetColorChip.visibility = if (selectedColor != selectedStyle.defaultColor) View.VISIBLE else View.GONE
                confirmBtn.text = L("确认使用「${selectedStyle.label}」", "Use \"${selectedStyle.label}\"")

                swatchRow.removeAllViews()
                swatches.forEach { swatchColor ->
                    val active = swatchColor == selectedColor
                    val dot = FrameLayout(ctx).apply {
                        background = roundedBg(swatchColor, ctx.dpF(14f))
                        if (active) {
                            addView(
                                ImageView(ctx).apply {
                                    layoutParams = FrameLayout.LayoutParams(ctx.dp(13f), ctx.dp(13f), Gravity.CENTER)
                                    setImageDrawable(AppIconDrawable(AppIcon.CHECK, Color.WHITE, ctx.dpF(2.1f)))
                                },
                            )
                        }
                        setOnClickListener {
                            hasCustomColor = true
                            selectedColor = swatchColor
                            refreshPickerUi()
                        }
                    }
                    swatchRow.addView(
                        dot,
                        LinearLayout.LayoutParams(ctx.dp(28f), ctx.dp(28f)).apply { marginEnd = ctx.dp(9f) },
                    )
                }

                categoryRow.removeAllViews()
                val filterItems: List<Pair<BotAvatarCategory?, String>> =
                    listOf(null to L("全部 ${BotAvatarStyle.entries.size}", "All ${BotAvatarStyle.entries.size}")) +
                        BotAvatarCategory.entries.map { it to it.label }
                filterItems.forEach { (cat, label) ->
                    val active = cat == selectedCategory
                    categoryRow.addView(
                        TextView(ctx).apply {
                            text = label
                            textSize = 13f
                            typeface = if (active) fontSemibold else fontRegular
                            setTextColor(if (active) p.bgSurface else p.textSecondary)
                            setPadding(ctx.dp(12f), ctx.dp(6f), ctx.dp(12f), ctx.dp(6f))
                            background = roundedBg(if (active) p.textPrimary else p.bgElevated, ctx.dpF(14f))
                            setOnClickListener {
                                selectedCategory = cat
                                refreshPickerUi()
                            }
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = ctx.dp(8f)
                        },
                    )
                }

                gridHost.removeAllViews()
                val items = if (selectedCategory == null) {
                    BotAvatarStyle.entries
                } else {
                    BotAvatarStyle.entries.filter { it.category == selectedCategory }
                }
                items.chunked(5).forEach { rowItems ->
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                    }
                    rowItems.forEach { style ->
                        val active = style == selectedStyle
                        val cellColor = if (active) selectedColor else style.defaultColor
                        val cell = LinearLayout(ctx).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER_HORIZONTAL
                            setPadding(ctx.dp(4f), ctx.dp(8f), ctx.dp(4f), ctx.dp(8f))
                            background = if (active) roundedBg(p.accentSoft, ctx.dpF(14f)) else null
                            setOnClickListener {
                                selectedStyle = style
                                if (!hasCustomColor) {
                                    selectedColor = style.defaultColor
                                }
                                refreshPickerUi()
                            }
                        }
                        cell.addView(
                            ImageView(ctx).apply {
                                scaleType = ImageView.ScaleType.FIT_XY
                                setImageDrawable(BotAvatarDrawable(style, cellColor))
                            },
                            LinearLayout.LayoutParams(ctx.dp(44f), ctx.dp(44f)),
                        )
                        cell.addView(
                            TextView(ctx).apply {
                                text = style.label
                                textSize = 11.5f
                                typeface = if (active) fontSemibold else fontRegular
                                setTextColor(if (active) p.accent else p.textSecondary)
                                gravity = Gravity.CENTER
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            },
                            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                                topMargin = ctx.dp(5f)
                            },
                        )
                        row.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    }
                    repeat(5 - rowItems.size) {
                        row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                    }
                    gridHost.addView(
                        row,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = ctx.dp(4f)
                        },
                    )
                }
            }

            confirmBtn = primaryButton(ctx, L("确认使用「${selectedStyle.label}」", "Use \"${selectedStyle.label}\"")) {
                onConfirm(selectedStyle, selectedColor)
                dialog.dismiss()
            }
            resetColorChip.setOnClickListener {
                hasCustomColor = false
                selectedColor = selectedStyle.defaultColor
                refreshPickerUi()
            }
            refreshPickerUi()
            body.addView(confirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    fun showWorkspacePickerSheet(
        context: Context,
        bot: BotContact,
    ) {
        showCenteredModalCard(context, hasTextInput = false) { ctx, dialog, body ->
            val p = AppStore.palette
            val hostName = AppStore.hostById(bot.hostId)?.name ?: L("当前宿主机", "Current Host")
            addSheetHeader(ctx, body, L("绑定工作区目录", "Bind Workspace Directory"), "$hostName · ${bot.name}") { dialog.dismiss() }

            val liveBot = AppStore.botById(bot.id) ?: bot
            val currentPath = liveBot.workspacePath

            if (AppStore.projects.isNotEmpty()) {
                body.addView(sectionLabel(ctx, L("已登记项目工作区", "Registered Project Workspaces")))
                AppStore.projects.forEach { proj ->
                    val projPath = proj.workspacePath.ifBlank { AppStore.buildDefaultProjectPath(proj.name) }
                    val active = projPath == currentPath
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(ctx.dp(13f), ctx.dp(11f), ctx.dp(13f), ctx.dp(11f))
                        background = roundedBg(
                            fillColor = if (active) p.accentSoft else p.bgElevated,
                            radiusPx = ctx.dpF(14f),
                            strokeWidthPx = ctx.dp(0.75f).coerceAtLeast(1),
                            strokeColor = if (active) p.accent else p.border,
                        )
                        setOnClickListener {
                            AppStore.updateBotWorkspacePath(bot.id, projPath)
                            MiloToast.show(ctx, L("已切换工作区：$projPath", "Switched workspace: $projPath"))
                            dialog.dismiss()
                        }
                    }
                    row.addView(
                        ImageView(ctx).apply {
                            layoutParams = LinearLayout.LayoutParams(ctx.dp(18f), ctx.dp(18f)).apply { marginEnd = ctx.dp(11f) }
                            setImageDrawable(AppIconDrawable(AppIcon.FOLDER, if (active) p.accent else p.textSecondary, ctx.dpF(1.85f)))
                        },
                    )
                    val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(
                        TextView(ctx).apply {
                            text = proj.name
                            textSize = 14.5f
                            typeface = if (active) fontSemibold else fontMedium
                            setTextColor(p.textPrimary)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                    col.addView(
                        TextView(ctx).apply {
                            text = projPath
                            textSize = 12.5f
                            typeface = Typeface.MONOSPACE
                            setTextColor(p.textMuted)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.MIDDLE
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = ctx.dp(2f)
                        },
                    )
                    row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    if (active) {
                        row.addView(
                            ImageView(ctx).apply {
                                layoutParams = LinearLayout.LayoutParams(ctx.dp(16f), ctx.dp(16f)).apply { marginStart = ctx.dp(8f) }
                                setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.accent, ctx.dpF(2.1f)))
                            },
                        )
                    }
                    body.addView(
                        row,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = ctx.dp(8f)
                        },
                    )
                }
            }

            body.addView(
                primaryButton(ctx, L("输入自定义目录路径…", "Enter custom directory path…")) {
                    dialog.dismiss()
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = L("工作区目录", "Workspace Directory"),
                        fieldLabel = L("宿主机路径", "Host Path"),
                        initialText = currentPath,
                        hintText = L("例如：~/Workspace/new-app-ai", "e.g. ~/Workspace/new-app-ai"),
                        confirmLabel = L("保存", "Save"),
                    ) { nextPath ->
                        if (AppStore.updateBotWorkspacePath(bot.id, nextPath)) {
                            MiloToast.show(context, L("已绑定工作区：${nextPath.trim()}", "Workspace bound: ${nextPath.trim()}"))
                        }
                    }
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ctx.dp(6f)
                },
            )
        }
    }

    fun showPromptQueueSheet(context: Context, conversationId: String) {
        var unsubscribeRef: (() -> Unit)? = null
        showCenteredModalCard(
            context = context,
            hasTextInput = true,
            onDismiss = { unsubscribeRef?.invoke() },
        ) { ctx, dialog, body ->
            val p = AppStore.palette
            val container = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            var editingId: String? = null

            fun renderQueue() {
                container.removeAllViews()
                val conv = AppStore.botConversations.firstOrNull { it.id == conversationId }
                if (conv == null) {
                    dialog.dismiss()
                    return
                }
                addSheetHeader(
                    ctx,
                    container,
                    L("待执行消息队列 (${conv.queuedPrompts.size})", "Message Queue (${conv.queuedPrompts.size})"),
                    L("已下发的消息无法修改", "Dispatched messages cannot be edited"),
                ) {
                    dialog.dismiss()
                }
                if (conv.queuedPrompts.isEmpty()) {
                    container.addView(
                        TextView(ctx).apply {
                            text = L("当前队列为空，Bot 空闲时发送的消息会直接开始执行。", "Queue is empty. Messages sent while the Bot is idle run immediately.")
                            textSize = 13f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            setPadding(0, ctx.dp(18f), 0, ctx.dp(18f))
                        },
                    )
                } else {
                    conv.queuedPrompts.forEachIndexed { idx, qp ->
                        val card = LinearLayout(ctx).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                            background = roundedBg(p.bgElevated, ctx.dpF(14f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                        }
                        val topRow = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        if (qp.isLockedDispatched) {
                            topRow.addView(
                                ImageView(ctx).apply {
                                    layoutParams = LinearLayout.LayoutParams(ctx.dp(12f), ctx.dp(12f)).apply { marginEnd = ctx.dp(5f) }
                                    setImageDrawable(AppIconDrawable(AppIcon.LOCK, p.textMuted, ctx.dpF(1.8f)))
                                },
                            )
                        }
                        val sideTag = qp.sideChatId?.let { sid ->
                            conv.sideChats.firstOrNull { it.id == sid }?.title
                        }?.let { " · #$it" } ?: if (conv.sideChats.isNotEmpty()) L(" · #主聊", " · #Main") else ""
                        val createdAtLoc = MiloL10n.localize(qp.createdAt)
                        topRow.addView(
                            TextView(ctx).apply {
                                text = if (qp.isLockedDispatched) {
                                    L("已下发 · 锁定$sideTag", "Dispatched · Locked$sideTag")
                                } else {
                                    L("排队第 ${idx + 1} 位 · $createdAtLoc$sideTag", "#${idx + 1} in queue · $createdAtLoc$sideTag")
                                }
                                textSize = 11f
                                typeface = fontMedium
                                setTextColor(if (qp.isLockedDispatched) p.textMuted else p.accent)
                            },
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                        )
                        if (!qp.isLockedDispatched) {
                            val canUp = idx > 0 && !conv.queuedPrompts[idx - 1].isLockedDispatched
                            val canDown = idx < conv.queuedPrompts.lastIndex
                            if (canUp) {
                                topRow.addView(smallChipBtn(ctx, "↑") {
                                    AppStore.moveQueuedPrompt(conversationId, qp.id, -1)
                                    renderQueue()
                                })
                            }
                            if (canDown) {
                                topRow.addView(smallChipBtn(ctx, "↓") {
                                    AppStore.moveQueuedPrompt(conversationId, qp.id, +1)
                                    renderQueue()
                                })
                            }
                            topRow.addView(smallChipBtn(ctx, if (editingId == qp.id) L("收起", "Done") else L("编辑", "Edit")) {
                                editingId = if (editingId == qp.id) null else qp.id
                                renderQueue()
                            })
                            topRow.addView(smallChipBtn(ctx, L("取消", "Cancel"), isDanger = true) {
                                HapticsEngine.destructiveWarning(it)
                                AppStore.cancelQueuedPrompt(conversationId, qp.id)
                                renderQueue()
                            })
                        }
                        card.addView(topRow)

                        if (editingId == qp.id && !qp.isLockedDispatched) {
                            val editInput = makeField(ctx, L("修改待发送内容", "Edit queued message"), qp.text)
                            val saveBtn = TextView(ctx).apply {
                                text = L("保存修改", "Save Changes")
                                textSize = 12f
                                typeface = fontMedium
                                setTextColor(p.bgSurface)
                                gravity = Gravity.CENTER
                                setPadding(ctx.dp(12f), ctx.dp(7f), ctx.dp(12f), ctx.dp(7f))
                                background = roundedBg(p.textPrimary, ctx.dpF(10f))
                                setOnClickListener {
                                    AppStore.editQueuedPrompt(conversationId, qp.id, editInput.text?.toString().orEmpty())
                                    editingId = null
                                    renderQueue()
                                }
                            }
                            card.addView(editInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(8f) })
                            card.addView(saveBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(8f) })
                        } else {
                            card.addView(
                                TextView(ctx).apply {
                                    text = qp.text
                                    textSize = 13.5f
                                    typeface = fontRegular
                                    setTextColor(if (qp.isLockedDispatched) p.textSecondary else p.textPrimary)
                                },
                                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(6f) },
                            )
                        }
                        container.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(8f) })
                    }

                    if (conv.queuedPrompts.any { !it.isLockedDispatched }) {
                        container.addView(
                            primaryButton(ctx, L("立即下发执行下一条", "Dispatch Next Now")) {
                                AppStore.dispatchNextQueuedPrompt(conversationId)
                                renderQueue()
                            },
                            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(6f) },
                        )
                    }
                }
            }

            renderQueue()
            body.addView(container)
            val unsubscribe = AppStore.subscribe {
                container.post {
                    if (!dialog.isShowing) return@post
                    val conv = AppStore.botConversations.firstOrNull { it.id == conversationId }
                    if (conv == null) {
                        dialog.dismiss()
                        return@post
                    }
                    val curEdit = editingId
                    if (curEdit != null) {
                        val target = conv.queuedPrompts.firstOrNull { it.id == curEdit }
                        if (target != null && !target.isLockedDispatched) {
                            return@post
                        }
                        editingId = null
                    }
                    renderQueue()
                }
            }
            unsubscribeRef = unsubscribe
        }
    }

    fun showRunDiffSheet(
        context: Context,
        diffCard: BotRunDiffCard,
        onQuoteToInput: (String) -> Unit,
    ) {
        showPushedPageDialog(
            context = context,
            title = MiloL10n.localize(diffCard.summary),
            subtitle = L("本轮改动审阅 · 可点选引用追问 Bot", "Turn diff review · Tap a file to ask Bot"),
            hasTextInput = false,
        ) { ctx, dialog, body ->
            val p = AppStore.palette

            diffCard.files.forEach { file ->
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(12f))
                    background = roundedBg(p.bgElevated, ctx.dpF(14f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                }
                val head = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                head.addView(
                    TextView(ctx).apply {
                        text = file.path
                        textSize = 12f
                        typeface = Typeface.MONOSPACE
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.START
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                head.addView(
                    TextView(ctx).apply {
                        text = "+${file.additions} -${file.deletions}"
                        textSize = 11.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                    },
                )
                card.addView(head)

                card.addView(
                    TextView(ctx).apply {
                        text = file.diffSnippet
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        typeface = Typeface.MONOSPACE
                        setTextColor(p.codeText)
                        setPadding(ctx.dp(10f), ctx.dp(8f), ctx.dp(10f), ctx.dp(8f))
                        background = roundedBg(p.codeBg, ctx.dpF(10f))
                    },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(8f) },
                )

                val quoteBtn = TextView(ctx).apply {
                    text = L("引用此改动追问", "Quote in Follow-up")
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    setPadding(ctx.dp(10f), ctx.dp(5f), ctx.dp(10f), ctx.dp(5f))
                    background = roundedBg(p.bgSurface, ctx.dpF(10f), ctx.dp(0.5f).coerceAtLeast(1), p.borderStrong)
                    setOnClickListener {
                        onQuoteToInput(L("请检查 `${file.path}` 的改动边界：", "Please review edge cases in `${file.path}`: "))
                        dialog.dismiss()
                    }
                }
                card.addView(quoteBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(8f) })
                body.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(10f) })
            }
        }
    }

    fun showProcessLogSheet(context: Context, steps: List<BotProcessStep>, thinkingText: String? = null) {
        val displaySteps = com.nexusai.app.ui.chat.filterDisplayProcessSteps(steps)
        val cleanThinking = thinkingText?.trim().orEmpty()
        val initialCardCharCap = 2400
        val subtitle = com.nexusai.app.ui.chat.executionLogSubtitle(displaySteps)
        showPushedPageDialog(
            context = context,
            title = L("执行日志", "Execution Log"),
            subtitle = subtitle,
            hasTextInput = false,
        ) { ctx, _, body ->
            val p = AppStore.palette

            if (cleanThinking.isNotEmpty()) {
                val thinkCard = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                    background = roundedBg(p.bgElevated, ctx.dpF(14f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                }
                val thinkHeader = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                thinkHeader.addView(
                    TextView(ctx).apply {
                        text = L("思考与推理过程", "Thinking & Reasoning")
                        textSize = 13f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                val copyThinkBtn = TextView(ctx).apply {
                    minHeight = ctx.dp(44f)
                    minWidth = ctx.dp(44f)
                    gravity = Gravity.CENTER
                    text = L("复制", "Copy")
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                    setPadding(ctx.dp(6f), ctx.dp(2f), ctx.dp(4f), ctx.dp(2f))
                    setOnClickListener {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("thinking", cleanThinking))
                        MiloToast.show(ctx, L("已复制", "Copied"))
                    }
                }
                thinkHeader.addView(copyThinkBtn)
                thinkCard.addView(thinkHeader)

                val isThinkTruncated = cleanThinking.length > initialCardCharCap
                val thinkBodyBox = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(ctx.dp(10f), ctx.dp(8f), ctx.dp(10f), ctx.dp(8f))
                    background = roundedBg(p.bgSurface, ctx.dpF(10f))
                }
                val thinkTv = TextView(ctx).apply {
                    text = if (isThinkTruncated) cleanThinking.take(initialCardCharCap) + "…" else cleanThinking
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                    setLineSpacing(ctx.dpF(2f), 1.1f)
                    setTextIsSelectable(true)
                }
                thinkBodyBox.addView(thinkTv)
                if (isThinkTruncated) {
                    val expandThinkBtn = TextView(ctx).apply {
                        text = L("展开完整推理内容（共 ${cleanThinking.length} 字）", "Show full reasoning (${cleanThinking.length} chars)")
                        textSize = 11.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                        setPadding(0, ctx.dp(6f), 0, 0)
                        setOnClickListener {
                            thinkTv.text = cleanThinking
                            visibility = View.GONE
                        }
                    }
                    thinkBodyBox.addView(expandThinkBtn)
                }
                thinkCard.addView(
                    thinkBodyBox,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(8f) },
                )
                body.addView(thinkCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(10f) })
            }

            displaySteps.forEachIndexed { idx, step ->
                val kind = com.nexusai.app.ui.chat.resolveEffectiveToolKind(step)
                val actionTitle = com.nexusai.app.ui.chat.resolveStepActionTitle(step)
                val targetText = com.nexusai.app.ui.chat.resolveStepTargetText(step)
                val durText = com.nexusai.app.ui.chat.formatStepDurationLabel(step, parentIsStreaming = false)
                    .ifBlank { MiloL10n.localize(step.durationLabel) }
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                    background = roundedBg(p.bgElevated, ctx.dpF(14f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                }
                // First-line top-locked alignment: keep 14dp tool icon & duration locked to Line 1 when step titles wrap to 2 lines.
                val top = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                }
                top.addView(
                    ImageView(ctx).apply {
                        setImageDrawable(
                            AppIconDrawable(
                                com.nexusai.app.ui.chat.iconForToolKind(kind),
                                if (step.isWarning) p.danger else p.textSecondary,
                                ctx.dpF(1.7f),
                            ),
                        )
                    },
                    LinearLayout.LayoutParams(ctx.dp(14f), ctx.dp(14f)).apply {
                        marginEnd = ctx.dp(7f)
                        topMargin = ctx.dp(3f)
                    },
                )
                top.addView(
                    TextView(ctx).apply {
                        text = "${idx + 1}. $actionTitle"
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (durText.isNotBlank()) {
                    top.addView(
                        TextView(ctx).apply {
                            text = durText
                            textSize = 11f
                            typeface = fontMedium
                            fontFeatureSettings = "tnum"
                            setTextColor(if (step.isWarning) p.danger else p.accent)
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            marginStart = ctx.dp(6f)
                            topMargin = ctx.dp(2f)
                        },
                    )
                }
                card.addView(top)
                val logContent = buildString {
                    if (kind == "shell") {
                        val cleaned = com.nexusai.app.ui.chat.cleanProcessCommandPreview(step.command, maxChars = 400)
                        if (cleaned.isNotBlank()) append("$ $cleaned")
                    } else {
                        if (targetText.isNotBlank()) append(targetText)
                        if (step.argsSummary.isNotEmpty()) {
                            if (isNotEmpty()) append('\n')
                            append(step.argsSummary.joinToString("\n") { "${it.key}: ${it.value}" })
                        } else if (targetText.isBlank() && step.command.isNotBlank()) {
                            append(step.command)
                        }
                    }
                    if (step.outputLog.isNotBlank()) {
                        if (isNotEmpty()) append('\n')
                        append(step.outputLog)
                    }
                }
                if (logContent.isNotEmpty()) {
                    val isLogTruncated = logContent.length > initialCardCharCap
                    val logBox = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(ctx.dp(10f), ctx.dp(8f), ctx.dp(10f), ctx.dp(8f))
                        background = roundedBg(p.codeBg, ctx.dpF(10f))
                    }
                    val logTv = TextView(ctx).apply {
                        text = if (isLogTruncated) logContent.take(initialCardCharCap) + "…" else logContent
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        typeface = Typeface.MONOSPACE
                        setTextColor(p.codeText)
                        setTextIsSelectable(true)
                    }
                    logBox.addView(logTv)
                    if (isLogTruncated) {
                        val expandLogBtn = TextView(ctx).apply {
                            text = L("展开完整输出（共 ${logContent.length} 字符）", "Show full output (${logContent.length} chars)")
                            textSize = 11f
                            typeface = fontMedium
                            setTextColor(p.accent)
                            setPadding(0, ctx.dp(6f), 0, 0)
                            setOnClickListener {
                                logTv.text = logContent
                                visibility = View.GONE
                            }
                        }
                        logBox.addView(expandLogBtn)
                    }
                    card.addView(
                        logBox,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(8f) },
                    )
                }
                body.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(10f) })
            }
        }
    }

    fun showSelectTextSheet(
        context: Context,
        senderName: String,
        rawText: String,
    ) {
        val rawTrimmed = rawText.trim()
        val emptyPlaceholder = L("（空白内容）", "(Empty)")
        showPushedPageDialog(
            context = context,
            title = L("选择文本", "Select Text"),
            subtitle = senderName,
            hasTextInput = false,
        ) { ctx, dialog, body ->
            val p = AppStore.palette
            val fontScale = AppStore.chatFontScale.scaleFactor
            val formatted = if (rawTrimmed.isEmpty()) {
                android.text.SpannableStringBuilder(emptyPlaceholder)
            } else {
                ChatMarkdownRenderer.formatSelectableDocument(
                    context = ctx,
                    rawText = rawTrimmed,
                    palette = p,
                    scaleFactor = fontScale,
                )
            }
            val cleanCopyText = if (rawTrimmed.isEmpty()) {
                ""
            } else {
                formatted.toString().trim().ifEmpty { rawTrimmed }
            }

            val textCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(16f), ctx.dp(14f), ctx.dp(16f), ctx.dp(14f))
                background = roundedBg(p.bgElevated, ctx.dpF(16f), ctx.dp(0.5f).coerceAtLeast(1), p.borderStrong)
            }
            textCard.addView(
                SelectableProseTextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, MiloTypography.CHAT_BODY * fontScale)
                    applyReadableBodyStyle()
                    setTextColor(p.textPrimary)
                    setLineSpacing(ctx.dpF(6.2f), 1f)
                    highlightColor = if (p.isDark) 0x523B82F6 else 0x383B6EA5
                    setTextIsSelectable(true)
                    isFocusable = true
                    isFocusableInTouchMode = true
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        defaultFocusHighlightEnabled = false
                    }
                    setText(formatted, TextView.BufferType.SPANNABLE)
                    if (formatted.getSpans(0, formatted.length, ClickableSpan::class.java).isNotEmpty()) {
                        ChatMarkdownRenderer.attachLinkTapSupport(this)
                    }
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            body.addView(
                textCard,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = ctx.dp(14f) },
            )
            body.addView(
                primaryButton(ctx, L("复制全文", "Copy All")) {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Milo", cleanCopyText.ifEmpty { emptyPlaceholder }))
                    MiloToast.show(ctx, L("已复制全文", "Copied all text"))
                    dialog.dismiss()
                },
            )
        }
    }

    /**
     * WeChat-style forward picker: optional 逐条 / 合并 mode (multi-bubble only), multi-target chat list,
     * and an optional note ("给对方留言") sent right after the forwarded content.
     */
    fun showForwardSheet(
        context: Context,
        sourceConversationId: String,
        bubbleIds: List<String>,
        onForwarded: () -> Unit = {},
    ) {
        val source = AppStore.botConversations.firstOrNull { it.id == sourceConversationId } ?: return
        val idSet = bubbleIds.toSet()
        val picked = source.activeMessages().filter { it.id in idSet && !it.isContextResetMarker }
        if (picked.isEmpty()) return
        val isMulti = picked.size > 1
        showCenteredModalCard(context, hasTextInput = true) { ctx, dialog, body ->
            val p = AppStore.palette
            addSheetHeader(
                ctx,
                body,
                L("转发给", "Forward To"),
                if (isMulti) L("已选择 ${picked.size} 条消息", "${picked.size} messages selected") else AppStore.botBubbleSenderName(source, picked.first()),
            ) { dialog.dismiss() }

            var merged = isMulti
            val selectedTargets = LinkedHashSet<String>()
            val previewText = TextView(ctx).apply {
                textSize = 12.5f
                typeface = fontRegular
                setTextColor(p.textSecondary)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(ctx.dpF(3f), 1f)
            }
            fun refreshPreview() {
                previewText.text = if (isMulti && merged) {
                    L("[聊天记录] ", "[Chat History] ") + MiloL10n.localize(AppStore.botForwardRecordTitle(source)) + "\n" +
                        picked.take(2).joinToString("\n") {
                            val sender = AppStore.botBubbleSenderName(source, it)
                            val plain = AppStore.botBubblePlainText(it)
                            L("$sender：$plain", "$sender: $plain")
                        }
                } else {
                    picked.take(3).joinToString("\n") { AppStore.botBubblePlainText(it) } +
                        if (picked.size > 3) L("\n… 共 ${picked.size} 条", "\n… ${picked.size} total") else ""
                }
            }

            if (isMulti) {
                val modeRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(ctx.dp(3f), ctx.dp(3f), ctx.dp(3f), ctx.dp(3f))
                    background = roundedBg(p.bgElevated, ctx.dpF(13f))
                }
                val pills = mutableListOf<TextView>()
                fun paintPills() {
                    pills.forEachIndexed { idx, tv ->
                        val active = (idx == 1) == merged
                        tv.typeface = if (active) fontSemibold else fontMedium
                        tv.setTextColor(if (active) p.textPrimary else p.textSecondary)
                        tv.background = if (active) {
                            roundedBg(p.bgSurface, ctx.dpF(10f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
                        } else {
                            null
                        }
                    }
                }
                listOf(L("逐条转发", "One by One"), L("合并转发", "Combined")).forEachIndexed { idx, label ->
                    val pill = TextView(ctx).apply {
                        text = label
                        textSize = 13f
                        gravity = Gravity.CENTER
                        setPadding(0, ctx.dp(8f), 0, ctx.dp(8f))
                        setOnClickListener {
                            val nextMerged = idx == 1
                            if (merged != nextMerged) {
                                merged = nextMerged
                                paintPills()
                                refreshPreview()
                            }
                        }
                    }
                    pills.add(pill)
                    modeRow.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                }
                paintPills()
                body.addView(
                    modeRow,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = ctx.dp(10f)
                    },
                )
            }

            refreshPreview()
            val previewCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(12f), ctx.dp(10f))
                background = roundedBg(p.bgElevated, ctx.dpF(13f))
            }
            previewCard.addView(
                View(ctx).apply { background = roundedBg(p.accent, ctx.dpF(1.5f)) },
                LinearLayout.LayoutParams(ctx.dp(2.5f), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginEnd = ctx.dp(9f) },
            )
            previewCard.addView(previewText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            body.addView(
                previewCard,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(14f)
                },
            )

            body.addView(sectionLabel(ctx, L("最近聊天", "Recent Chats")))
            val listCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgElevated, ctx.dpF(16f), ctx.dp(0.5f).coerceAtLeast(1), p.borderStrong)
            }
            val noteField = makeField(ctx, L("给对方留言（可选）", "Add a note (optional)"))
            val sendBtn = primaryButton(ctx, L("发送", "Send")) {}
            fun refreshSendBtn() {
                sendBtn.text = if (selectedTargets.size > 1) L("分别发送 (${selectedTargets.size})", "Send (${selectedTargets.size})") else L("发送", "Send")
                sendBtn.alpha = if (selectedTargets.isEmpty()) 0.4f else 1f
            }
            val targets = AppStore.botConversations
                .sortedWith(compareByDescending<com.nexusai.app.model.BotConversation> { it.isPinned }.thenByDescending { it.orderSeq })

            fun rebuildTargets() {
                listCard.removeAllViews()
                targets.forEachIndexed { idx, conv ->
                    if (idx > 0) listCard.addView(makeDivider(ctx, p.border, startMarginDp = 62f))
                    val chosen = conv.id in selectedTargets
                    val bot = AppStore.botById(conv.botId)
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = ctx.dp(56f)
                        setPadding(ctx.dp(14f), ctx.dp(9f), ctx.dp(14f), ctx.dp(9f))
                        setOnClickListener {
                            if (chosen) selectedTargets.remove(conv.id) else selectedTargets.add(conv.id)
                            rebuildTargets()
                            refreshSendBtn()
                        }
                    }
                    val avatarView: View = if (conv.kind == com.nexusai.app.model.BotConvKind.GROUP || bot == null) {
                        FrameLayout(ctx).apply {
                            background = roundedBg(p.accentSoft, ctx.dpF(10f))
                            addView(
                                ImageView(ctx).apply {
                                    layoutParams = FrameLayout.LayoutParams(ctx.dp(18f), ctx.dp(18f), Gravity.CENTER)
                                    setImageDrawable(AppIconDrawable(AppIcon.USERS, p.accent, ctx.dpF(1.85f)))
                                },
                            )
                        }
                    } else {
                        ImageView(ctx).apply {
                            scaleType = ImageView.ScaleType.FIT_XY
                            setImageDrawable(BotAvatarDrawable(bot.avatarStyle, bot.avatarColor, ctx.dpF(10f)))
                        }
                    }
                    row.addView(
                        avatarView,
                        LinearLayout.LayoutParams(ctx.dp(36f), ctx.dp(36f)).apply { marginEnd = ctx.dp(12f) },
                    )
                    val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(
                        TextView(ctx).apply {
                            text = AppStore.conversationDisplayName(conv)
                            textSize = 15f
                            typeface = if (chosen) fontSemibold else fontRegular
                            setTextColor(p.textPrimary)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                    if (conv.kind == com.nexusai.app.model.BotConvKind.GROUP || conv.id == source.id) {
                        col.addView(
                            TextView(ctx).apply {
                                text = buildList {
                                    if (conv.kind == com.nexusai.app.model.BotConvKind.GROUP) add(L("群聊 · ${conv.memberBotIds.size} 位成员", "Group · ${conv.memberBotIds.size} members"))
                                    if (conv.id == source.id) add(L("当前聊天", "Current chat"))
                                }.joinToString(" · ")
                                textSize = 11.5f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                                maxLines = 1
                            },
                        )
                    }
                    row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    val badge = FrameLayout(ctx).apply {
                        background = if (chosen) {
                            roundedBg(p.accent, ctx.dpF(11f))
                        } else {
                            roundedBg(Color.TRANSPARENT, ctx.dpF(11f), ctx.dp(1.2f).coerceAtLeast(1), p.borderStrong)
                        }
                        if (chosen) {
                            addView(
                                ImageView(ctx).apply {
                                    layoutParams = FrameLayout.LayoutParams(ctx.dp(12f), ctx.dp(12f), Gravity.CENTER)
                                    setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.onAccent, ctx.dpF(2.2f)))
                                },
                            )
                        }
                    }
                    row.addView(badge, LinearLayout.LayoutParams(ctx.dp(22f), ctx.dp(22f)).apply { marginStart = ctx.dp(8f) })
                    listCard.addView(row)
                }
            }
            rebuildTargets()
            body.addView(
                listCard,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(12f)
                },
            )
            body.addView(
                noteField,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(14f)
                },
            )
            sendBtn.setOnClickListener {
                if (selectedTargets.isEmpty()) {
                    HapticsEngine.destructiveWarning(it)
                    MiloToast.show(ctx, L("请选择要转发的聊天", "Select at least one chat"))
                    return@setOnClickListener
                }
                val count = AppStore.forwardBotBubbles(
                    sourceConversationId = source.id,
                    bubbleIds = picked.map { b -> b.id },
                    targetConversationIds = selectedTargets.toList(),
                    merged = isMulti && merged,
                    leaveMessage = noteField.text?.toString().orEmpty(),
                )
                if (count > 0) {
                    MiloToast.show(ctx, if (count > 1) L("已分别转发给 $count 个聊天", "Forwarded to $count chats") else L("已转发", "Forwarded"))
                    dialog.dismiss()
                    onForwarded()
                }
            }
            refreshSendBtn()
            body.addView(sendBtn)
        }
    }

    fun showForwardRecordSheet(context: Context, record: BotForwardRecord) {
        showPushedPageDialog(
            context = context,
            title = MiloL10n.localize(record.title),
            subtitle = L("${record.lines.size} 条聊天记录", "${record.lines.size} messages"),
            hasTextInput = false,
        ) { ctx, _, body ->
            val p = AppStore.palette
            val listCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgElevated, ctx.dpF(16f), ctx.dp(0.5f).coerceAtLeast(1), p.borderStrong)
            }
            record.lines.forEachIndexed { idx, line ->
                if (idx > 0) listCard.addView(makeDivider(ctx, p.border, startMarginDp = 14f))
                val zhSep = line.indexOf('：')
                val enSep = if (zhSep > 0) -1 else line.indexOf(": ")
                val sender = when {
                    zhSep > 0 -> line.substring(0, zhSep)
                    enSep > 0 -> line.substring(0, enSep)
                    else -> ""
                }
                val content = when {
                    zhSep > 0 -> line.substring(zhSep + 1)
                    enSep > 0 -> line.substring(enSep + 2)
                    else -> line
                }
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(ctx.dp(14f), ctx.dp(11f), ctx.dp(14f), ctx.dp(11f))
                }
                if (sender.isNotEmpty()) {
                    row.addView(
                        TextView(ctx).apply {
                            text = sender
                            textSize = 12f
                            typeface = fontMedium
                            setTextColor(p.textMuted)
                        },
                    )
                }
                row.addView(
                    TextView(ctx).apply {
                        text = content
                        textSize = 14.5f
                        typeface = fontRegular
                        setTextColor(p.textPrimary)
                        setLineSpacing(ctx.dpF(4f), 1f)
                        setTextIsSelectable(true)
                    },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        if (sender.isNotEmpty()) topMargin = ctx.dp(3f)
                    },
                )
                listCard.addView(row)
            }
            body.addView(listCard)
        }
    }

    fun showEditGroupMembersSheet(
        context: Context,
        conversationId: String,
    ) {
        val conv = AppStore.botConversations.firstOrNull { it.id == conversationId } ?: return
        showCenteredModalCard(context, hasTextInput = false) { ctx, dialog, body ->
            val p = AppStore.palette
            addSheetHeader(ctx, body, L("管理群成员", "Manage Members")) { dialog.dismiss() }

            val selectedIds = LinkedHashSet<String>(conv.memberBotIds)
            val listCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgElevated, ctx.dpF(16f), ctx.dp(0.5f).coerceAtLeast(1), p.borderStrong)
            }
            val confirmBtn = primaryButton(ctx, L("保存 (${selectedIds.size})", "Save (${selectedIds.size})")) {
                if (AppStore.updateGroupMembers(conversationId, selectedIds.toList())) {
                    MiloToast.show(ctx, L("已更新群成员（${selectedIds.size} 位）", "Updated group members (${selectedIds.size})"))
                    dialog.dismiss()
                }
            }

            fun rebuildMembers() {
                listCard.removeAllViews()
                AppStore.bots.forEachIndexed { idx, bot ->
                    if (idx > 0) {
                        listCard.addView(makeDivider(ctx, p.border, startMarginDp = 64f))
                    }
                    val chosen = bot.id in selectedIds
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = ctx.dp(56f)
                        setPadding(ctx.dp(14f), ctx.dp(10f), ctx.dp(14f), ctx.dp(10f))
                        setOnClickListener {
                            if (chosen && selectedIds.size <= 1) {
                                HapticsEngine.destructiveWarning(it)
                                MiloToast.show(ctx, L("群聊至少保留 1 位成员", "A group must keep at least 1 member"))
                                return@setOnClickListener
                            }
                            if (chosen) {
                                selectedIds.remove(bot.id)
                            } else {
                                selectedIds.add(bot.id)
                            }
                            confirmBtn.text = L("保存 (${selectedIds.size})", "Save (${selectedIds.size})")
                            rebuildMembers()
                        }
                    }
                    row.addView(
                        ImageView(ctx).apply {
                            scaleType = ImageView.ScaleType.FIT_XY
                            setImageDrawable(BotAvatarDrawable(bot.avatarStyle, bot.avatarColor, ctx.dpF(10f)))
                        },
                        LinearLayout.LayoutParams(ctx.dp(38f), ctx.dp(38f)).apply { marginEnd = ctx.dp(12f) },
                    )
                    row.addView(
                        TextView(ctx).apply {
                            text = bot.name
                            textSize = 15.5f
                            typeface = if (chosen) fontSemibold else fontRegular
                            setTextColor(p.textPrimary)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    val badge = FrameLayout(ctx).apply {
                        background = if (chosen) {
                            roundedBg(p.textPrimary, ctx.dpF(12f))
                        } else {
                            roundedBg(Color.TRANSPARENT, ctx.dpF(12f), ctx.dp(1f).coerceAtLeast(1), p.borderStrong)
                        }
                        if (chosen) {
                            addView(
                                ImageView(ctx).apply {
                                    layoutParams = FrameLayout.LayoutParams(ctx.dp(13f), ctx.dp(13f), Gravity.CENTER)
                                    setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.bgSurface, ctx.dpF(2.1f)))
                                },
                            )
                        }
                    }
                    row.addView(badge, LinearLayout.LayoutParams(ctx.dp(24f), ctx.dp(24f)).apply { marginStart = ctx.dp(8f) })
                    listCard.addView(row)
                }
            }

            rebuildMembers()
            body.addView(
                listCard,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = ctx.dp(14f) },
            )
            body.addView(confirmBtn)
        }
    }

    fun showProactiveQuietHoursSheet(
        context: Context,
        currentQuietHours: String,
        onSelected: (String) -> Unit,
    ) {
        showCenteredModalCard(context, hasTextInput = false) { ctx, dialog, body ->
            val p = AppStore.palette
            addSheetHeader(ctx, body, L("免打扰时段", "Quiet Hours"), null) { dialog.dismiss() }
            val options = listOf(
                "22:30-08:30" to L("22:30 – 08:30（推荐）", "22:30 – 08:30 (Default)"),
                "23:00-08:00" to "23:00 – 08:00",
                "00:00-07:00" to "00:00 – 07:00",
                "OFF" to L("关闭免打扰（全天可发）", "Off (Anytime)"),
            )
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgElevated, ctx.dpF(16f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
            }
            options.forEachIndexed { idx, (value, label) ->
                if (idx > 0) {
                    card.addView(makeDivider(ctx, p.border, startMarginDp = 16f))
                }
                val selected = currentQuietHours.equals(value, ignoreCase = true)
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = ctx.dp(50f)
                    setPadding(ctx.dp(16f), ctx.dp(12f), ctx.dp(16f), ctx.dp(12f))
                    setOnClickListener {
                        onSelected(value)
                        dialog.dismiss()
                    }
                }
                row.addView(
                    TextView(ctx).apply {
                        text = label
                        textSize = 15f
                        typeface = if (selected) fontSemibold else fontRegular
                        setTextColor(if (selected) p.textPrimary else p.textSecondary)
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (selected) {
                    row.addView(
                        ImageView(ctx).apply {
                            setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.accent, ctx.dpF(2.1f)))
                        },
                        LinearLayout.LayoutParams(ctx.dp(18f), ctx.dp(18f)),
                    )
                }
                card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            body.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    fun showProactiveScoutModelSheet(
        context: Context,
        bot: BotContact,
        onScoutConfigChanged: (
            providerName: String,
            modelName: String,
            effort: ReasoningEffort,
            permission: ModelPermission,
            fastMode: Boolean,
        ) -> Unit,
    ) {
        showCenteredModalCard(context, hasTextInput = false) { ctx, dialog, body ->
            addSheetHeader(
                ctx,
                body,
                L("后台侦察模型", "Scout Model"),
                L("默认自动选择最快轻量模型，仅在必要时手动指定", "Defaults to fastest lightweight model automatically"),
            ) { dialog.dismiss() }
            body.addView(
                ModelSelectorSheet.buildEmbeddedScoutCard(
                    context = ctx,
                    currentScoutProvider = bot.proactiveScoutProvider,
                    currentScoutModel = bot.proactiveScoutModel,
                    currentScoutEffort = bot.proactiveScoutEffort,
                    currentScoutPermission = bot.proactiveScoutPermission,
                    currentScoutFastMode = bot.proactiveScoutFastMode,
                    fallbackProvider = bot.providerName,
                    onScoutConfigChanged = onScoutConfigChanged,
                ),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    fun showCronPresetSheet(
        context: Context,
        currentCron: String?,
        onSelected: (String) -> Unit,
    ) {
        showCenteredModalCard(context, hasTextInput = false) { ctx, dialog, body ->
            val p = AppStore.palette
            addSheetHeader(ctx, body, L("推送频率", "Report Schedule"), null) { dialog.dismiss() }
            val presets = buildList {
                add("每天 09:30 晨间简报")
                add("每天 18:00 日终总结")
                add("每 4 小时健康巡检")
                add("工作日 09:30 晨间拆解")
                val custom = currentCron?.trim().orEmpty()
                if (custom.isNotEmpty() && custom !in this) {
                    add(custom)
                }
            }
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgElevated, ctx.dpF(16f), ctx.dp(0.5f).coerceAtLeast(1), p.border)
            }
            presets.forEachIndexed { idx, preset ->
                if (idx > 0) {
                    card.addView(makeDivider(ctx, p.border, startMarginDp = 16f))
                }
                val selected = preset == currentCron
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = ctx.dp(50f)
                    setPadding(ctx.dp(16f), ctx.dp(12f), ctx.dp(16f), ctx.dp(12f))
                    setOnClickListener {
                        onSelected(preset)
                        dialog.dismiss()
                    }
                }
                row.addView(
                    TextView(ctx).apply {
                        text = formatCronLabelForDisplay(preset, MiloL10n.isEnglish)
                        textSize = 15f
                        typeface = if (selected) fontSemibold else fontRegular
                        setTextColor(if (selected) p.textPrimary else p.textSecondary)
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (selected) {
                    row.addView(
                        ImageView(ctx).apply {
                            setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.accent, ctx.dpF(2.1f)))
                        },
                        LinearLayout.LayoutParams(ctx.dp(18f), ctx.dp(18f)),
                    )
                }
                card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            body.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    /**
     * Full-screen right-to-left pushed page (120Hz C++20 spring slide-in, Liquid Glass back button).
     * Used for text selection reader, diff inspector, execution logs, forward history, and avatar studio.
     */
    private fun showPushedPageDialog(
        context: Context,
        title: String,
        subtitle: String?,
        hasTextInput: Boolean,
        contentBuilder: (Context, ComponentDialog, LinearLayout) -> Unit,
    ) {
        val activity = context.findActivity() ?: return
        val p = AppStore.palette
        val screenW = activity.resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(activity.dpF(360f))

        val scrim = View(activity).apply {
            setBackgroundColor(0xFF000000.toInt())
            alpha = 0f
        }
        val pageContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.bgChat)
            isClickable = true
            isFocusable = true
        }
        applySoftShadow(pageContainer, 18f)

        var onRequestSmoothDismiss: (() -> Unit)? = null
        val dialog = object : ComponentDialog(activity) {
            fun dismissImmediately() {
                super.dismiss()
            }

            override fun dismiss() {
                val handler = onRequestSmoothDismiss
                if (handler != null) {
                    handler()
                } else {
                    super.dismiss()
                }
            }

            override fun onCreate(savedInstanceState: Bundle?) {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                super.onCreate(savedInstanceState)
                val root = FrameLayout(activity).apply {
                    addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    addView(pageContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                setContentView(root)
                window?.apply {
                    WindowCompat.setDecorFitsSystemWindows(this, false)
                    setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                    clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    @Suppress("DEPRECATION")
                    val adjust = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    setSoftInputMode(
                        if (hasTextInput) {
                            adjust or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                        } else {
                            adjust or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                        },
                    )
                    DisplayRefreshRateHelper.applyPeakRefreshRate(this, activity, root)
                }

                ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
                    val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
                    val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                    pageContainer.setPadding(0, top, 0, maxOf(ime, nav))
                    insets
                }
            }
        }

        // Clean pushed-page header with 44dp circular back button + title/subtitle
        val headerBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(10f), activity.dp(8f), activity.dp(16f), activity.dp(8f))
        }
        val backBtn = FrameLayout(activity).apply {
            contentDescription = L("返回", "Back")
            addView(
                FrameLayout(activity).apply {
                    background = roundedBg(p.bgSurface, activity.dpF(20f), activity.dp(0.6f).coerceAtLeast(1), p.borderStrong)
                    addView(
                        ImageView(activity).apply {
                            layoutParams = FrameLayout.LayoutParams(activity.dp(19f), activity.dp(19f), Gravity.CENTER)
                            setImageDrawable(AppIconDrawable(AppIcon.ARROW_LEFT, p.textPrimary, activity.dpF(1.9f)))
                        },
                    )
                },
                FrameLayout.LayoutParams(activity.dp(40f), activity.dp(40f), Gravity.CENTER),
            )
            setOnClickListener { dialog.dismiss() }
        }
        headerBar.addView(backBtn, LinearLayout.LayoutParams(activity.dp(44f), activity.dp(44f)).apply { marginEnd = activity.dp(8f) })
        val titleCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(
            TextView(activity).apply {
                text = title
                textSize = MiloTypography.TITLE
                typeface = fontSemibold
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
        )
        if (!subtitle.isNullOrBlank()) {
            titleCol.addView(
                TextView(activity).apply {
                    text = subtitle
                    textSize = 12f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = activity.dp(1.5f)
                },
            )
        }
        headerBar.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        pageContainer.addView(headerBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        pageContainer.addView(makeDivider(activity, p.border), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(0.5f).coerceAtLeast(1)))

        val bodyCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16f), activity.dp(14f), activity.dp(16f), activity.dp(24f))
        }
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            addView(bodyCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        pageContainer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        contentBuilder(activity, dialog, bodyCol)

        pageContainer.translationX = screenW
        val spring = ChoreographerSpringAnimator(
            stiffness = MiloMotion.SPRING_SHEET_STIFFNESS,
            dampingRatio = MiloMotion.SPRING_SHEET_DAMPING,
            onUpdate = { pos ->
                pageContainer.translationX = pos
                val frac = (1f - (pos / screenW)).coerceIn(0f, 1f)
                scrim.alpha = (if (p.isDark) 0.42f else 0.24f) * frac
            },
        )
        var closing = false
        val dismissSmooth: () -> Unit = {
            if (!closing) {
                closing = true
                onRequestSmoothDismiss = null
                spring.stop()
                if (ValueAnimator.areAnimatorsEnabled() && pageContainer.isAttachedToWindow) {
                    val exitShift = pageContainer.width.takeIf { it > 0 }?.toFloat() ?: screenW
                    pageContainer.animate().cancel()
                    scrim.animate().cancel()
                    pageContainer.animate()
                        .translationX(exitShift)
                        .setDuration(MiloMotion.SHEET_EXIT_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .withEndAction { dialog.dismissImmediately() }
                        .start()
                    scrim.animate()
                        .alpha(0f)
                        .setDuration(MiloMotion.SHEET_EXIT_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .start()
                } else {
                    dialog.dismissImmediately()
                }
            }
        }
        onRequestSmoothDismiss = dismissSmooth
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    dismissSmooth()
                }
            },
        )
        com.nexusai.app.core.registerManagedDialog(
            context = activity,
            dialog = dialog,
            immediateDismiss = {
                onRequestSmoothDismiss = null
                dialog.dismissImmediately()
            },
            onDismiss = {
                onRequestSmoothDismiss = null
                spring.stop()
                pageContainer.animate().cancel()
                scrim.animate().cancel()
            },
        )
        dialog.show()
        if (ValueAnimator.areAnimatorsEnabled()) {
            spring.animateTo(screenW, 0f)
        } else {
            pageContainer.translationX = 0f
            scrim.alpha = if (p.isDark) 0.42f else 0.24f
        }
    }

    /**
     * Centered Quiet Luxury 24dp monochrome modal card (fade + subtle micro-scale, zero bottom slide).
     * Used for lightweight pickers, queue management, forward targets, and schedule/model selectors.
     */
    private fun showCenteredModalCard(
        context: Context,
        hasTextInput: Boolean,
        onDismiss: (() -> Unit)? = null,
        contentBuilder: (Context, ComponentDialog, LinearLayout) -> Unit,
    ) {
        val activity = context.findActivity() ?: return
        val p = AppStore.palette
        val scrim = View(activity).apply {
            setBackgroundColor(0xFF000000.toInt())
            alpha = 0f
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                fillColor = p.bgSurface,
                radiusPx = activity.dpF(MiloRadius.DIALOG),
                strokeWidthPx = activity.dp(0.8f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            setOnClickListener { /* absorb */ }
        }
        applySoftShadow(card, 20f)

        val maxH = (activity.resources.displayMetrics.heightPixels * 0.72f).roundToInt()
        val bodyCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(18f), activity.dp(14f), activity.dp(18f), activity.dp(18f))
        }
        val scroll = SheetScrollView(activity, maxH).apply {
            isVerticalScrollBarEnabled = false
            addView(bodyCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val maxCardW = minOf(
            activity.resources.displayMetrics.widthPixels - activity.dp(32f),
            activity.dp(376f),
        )
        val modalLp = FrameLayout.LayoutParams(maxCardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)

        val root = FrameLayout(activity).apply {
            addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(card, modalLp)
        }

        var onRequestSmoothDismiss: (() -> Unit)? = null
        val dialog = object : ComponentDialog(activity) {
            fun dismissImmediately() {
                super.dismiss()
            }

            override fun dismiss() {
                val handler = onRequestSmoothDismiss
                if (handler != null) {
                    handler()
                } else {
                    super.dismiss()
                }
            }

            override fun onCreate(savedInstanceState: Bundle?) {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                super.onCreate(savedInstanceState)
                setContentView(root)
                window?.apply {
                    WindowCompat.setDecorFitsSystemWindows(this, false)
                    setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                    clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    @Suppress("DEPRECATION")
                    val adjust = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    setSoftInputMode(
                        if (hasTextInput) {
                            adjust or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                        } else {
                            adjust or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                        },
                    )
                    DisplayRefreshRateHelper.applyPeakRefreshRate(this, activity, root)
                }
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val bottomInset = maxOf(ime, nav)
            modalLp.topMargin = top + activity.dp(16f)
            modalLp.bottomMargin = bottomInset + activity.dp(16f)
            card.layoutParams = modalLp
            val avail = (activity.resources.displayMetrics.heightPixels - top - bottomInset - activity.dp(72f)).coerceAtLeast(activity.dp(180f))
            scroll.updateMaxHeightPx(minOf(maxH, avail))
            insets
        }

        contentBuilder(activity, dialog, bodyCol)

        val scrimMaxAlpha = if (p.isDark) 0.56f else 0.34f
        val spring = ChoreographerSpringAnimator(
            stiffness = MiloMotion.SPRING_SHEET_STIFFNESS,
            dampingRatio = MiloMotion.SPRING_SHEET_DAMPING,
            onUpdate = { raw ->
                val frac = (raw / MiloMotion.SPRING_NORM_SCALE).coerceIn(0f, 1f)
                card.alpha = frac
                val s = 0.95f + 0.05f * frac
                card.scaleX = s
                card.scaleY = s
                scrim.alpha = scrimMaxAlpha * frac
            },
        )
        var closing = false
        val dismissSmooth: () -> Unit = {
            if (!closing) {
                closing = true
                onRequestSmoothDismiss = null
                spring.stop()
                if (ValueAnimator.areAnimatorsEnabled() && card.isAttachedToWindow) {
                    card.animate().cancel()
                    scrim.animate().cancel()
                    card.animate()
                        .alpha(0f)
                        .scaleX(0.96f)
                        .scaleY(0.96f)
                        .setDuration(MiloMotion.SHEET_EXIT_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .withEndAction { dialog.dismissImmediately() }
                        .start()
                    scrim.animate()
                        .alpha(0f)
                        .setDuration(MiloMotion.SHEET_EXIT_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .start()
                } else {
                    dialog.dismissImmediately()
                }
            }
        }
        onRequestSmoothDismiss = dismissSmooth
        scrim.setOnClickListener { dismissSmooth() }
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    dismissSmooth()
                }
            },
        )
        com.nexusai.app.core.registerManagedDialog(
            context = activity,
            dialog = dialog,
            immediateDismiss = {
                onRequestSmoothDismiss = null
                dialog.dismissImmediately()
            },
            onDismiss = {
                onRequestSmoothDismiss = null
                spring.stop()
                card.animate().cancel()
                scrim.animate().cancel()
                onDismiss?.invoke()
            },
        )
        dialog.show()
        if (ValueAnimator.areAnimatorsEnabled()) {
            card.alpha = 0f
            card.scaleX = 0.95f
            card.scaleY = 0.95f
            scrim.alpha = 0f
            spring.animateTo(0f, MiloMotion.SPRING_NORM_SCALE)
        } else {
            card.alpha = 1f
            card.scaleX = 1f
            card.scaleY = 1f
            scrim.alpha = scrimMaxAlpha
        }
    }

    private class SheetScrollView(
        context: Context,
        private var maxHeightPx: Int,
    ) : ScrollView(context) {
        fun updateMaxHeightPx(nextPx: Int) {
            if (maxHeightPx != nextPx) {
                maxHeightPx = nextPx
                requestLayout()
            }
        }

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

    private fun addSheetHeader(
        context: Context,
        container: LinearLayout,
        title: String,
        subtitle: String? = null,
        onClose: () -> Unit,
    ) {
        val p = AppStore.palette
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(
            TextView(context).apply {
                text = title
                textSize = MiloTypography.TITLE
                typeface = fontSemibold
                setTextColor(p.textPrimary)
            },
        )
        if (!subtitle.isNullOrBlank()) {
            col.addView(
                TextView(context).apply {
                    text = subtitle
                    textSize = 11.5f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(2f) },
            )
        }
        val closeBtn = FrameLayout(context).apply {
            contentDescription = L("关闭", "Close")
            applyPressFeedback(p, isCircle = true)
            addView(
                FrameLayout(context).apply {
                    background = roundedBg(p.bgElevated, context.dpF(15f))
                    addView(
                        ImageView(context).apply {
                            layoutParams = FrameLayout.LayoutParams(context.dp(15f), context.dp(15f), Gravity.CENTER)
                            setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textSecondary, context.dpF(1.9f)))
                        },
                    )
                },
                FrameLayout.LayoutParams(context.dp(30f), context.dp(30f), Gravity.CENTER),
            )
            setOnClickListener {
                onClose()
            }
        }
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(closeBtn, LinearLayout.LayoutParams(context.dp(48f), context.dp(48f)))
        container.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(10f) })
        container.addView(makeDivider(context, p.border), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(0.5f).coerceAtLeast(1)).apply { bottomMargin = context.dp(12f) })
    }

    private fun sectionLabel(context: Context, text: String): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 12f
            typeface = fontMedium
            setTextColor(AppStore.palette.textSecondary)
            setPadding(0, 0, 0, context.dp(6f))
        }

    private fun makeField(context: Context, hintText: String, initial: String = ""): EditText {
        val p = AppStore.palette
        return EditText(context).apply {
            hint = hintText
            if (initial.isNotEmpty()) setText(initial)
            textSize = 14f
            typeface = fontRegular
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(context.dp(13f), context.dp(10f), context.dp(13f), context.dp(10f))
            background = roundedBg(p.bgElevated, context.dpF(13f), context.dp(0.5f).coerceAtLeast(1), p.border)
        }
    }

    private fun smallChipBtn(
        context: Context,
        label: String,
        isDanger: Boolean = false,
        onClick: (View) -> Unit,
    ): TextView {
        val p = AppStore.palette
        return TextView(context).apply {
            text = label
            textSize = 11f
            typeface = fontMedium
            setTextColor(if (isDanger) p.danger else p.textPrimary)
            setPadding(context.dp(8f), ctxPad(context, 4f), context.dp(8f), ctxPad(context, 4f))
            background = roundedBg(p.bgSurface, context.dpF(8f), context.dp(0.5f).coerceAtLeast(1), p.border)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(5f)
            }
            applyPressFeedback(p, cornerRadiusDp = 8f)
            setOnClickListener(onClick)
        }
    }

    private fun ctxPad(context: Context, dpVal: Float): Int = context.dp(dpVal)

    private fun primaryButton(context: Context, label: String, onClick: () -> Unit): TextView {
        val p = AppStore.palette
        return TextView(context).apply {
            text = label
            textSize = 14.5f
            typeface = fontMedium
            gravity = Gravity.CENTER
            setTextColor(p.bgSurface)
            setPadding(context.dp(16f), context.dp(12.5f), context.dp(16f), context.dp(12.5f))
            background = roundedBg(p.textPrimary, ctxPad(context, 15f).toFloat())
            applyPressFeedback(p, cornerRadiusDp = 15f, onDarkSurface = !p.isDark)
            setOnClickListener { onClick() }
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
