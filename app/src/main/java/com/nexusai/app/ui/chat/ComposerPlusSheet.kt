package com.nexusai.app.ui.chat

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ComposerMediaAction
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover

/**
 * Anchored spring popover opened from the composer '+' button for adding
 * 图片 / 文件 / 拍照 attachments or toggling 计划模式.
 */
object ComposerPlusSheet {

    fun show(
        context: Context,
        anchorView: View,
        targetSessionId: String? = null,
        onDismiss: (() -> Unit)? = null,
        onMediaAction: (ComposerMediaAction) -> Unit,
        onPlanModeToggled: (Boolean) -> Unit,
        onMultiAgentToggled: (Boolean) -> Unit = {},
    ) {
        AnchoredPopover.show(
            context = context,
            anchorView = anchorView,
            preferredWidthDp = 196f,
            onDismiss = onDismiss,
        ) { dismiss ->
            val p = AppStore.palette
            val cfg = AppStore.currentSessionModelConfig(targetSessionId)
            val isPlanMode = cfg.planMode
            val isMultiAgentMode = cfg.multiAgentMode

            val rootCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(
                    fillColor = p.bgSurface,
                    radiusPx = context.dpF(20f),
                    strokeWidthPx = context.dp(0.5f).coerceAtLeast(1),
                    strokeColor = p.borderStrong,
                )
                setPadding(context.dp(6f), context.dp(6f), context.dp(6f), context.dp(6f))
            }
            applySoftShadow(rootCard, 16f)

            fun addActionRow(
                icon: AppIcon,
                label: String,
                isActive: Boolean = false,
                onClick: (View) -> Unit,
            ) {
                val tint = if (isActive) p.accent else p.textPrimary
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(12f), context.dp(11f), context.dp(12f), context.dp(11f))
                    if (isActive) {
                        background = roundedBg(p.accentSoft, context.dpF(12f))
                    }
                    setOnClickListener(onClick)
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
                        text = label
                        textSize = 14.5f
                        typeface = if (isActive) fontSemibold else fontRegular
                        setTextColor(tint)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (isActive) {
                    row.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(context.dp(16f), context.dp(16f))
                            setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.accent, context.dpF(2.0f)))
                        },
                    )
                }
                rootCard.addView(
                    row,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }

            addActionRow(AppIcon.IMAGE, L("图片", "Image")) {
                HapticsEngine.selectionTick(it)
                dismiss()
                onMediaAction(ComposerMediaAction.PICK_IMAGE)
            }
            addActionRow(AppIcon.FILE, L("文件", "File")) {
                HapticsEngine.selectionTick(it)
                dismiss()
                onMediaAction(ComposerMediaAction.PICK_FILE)
            }
            addActionRow(AppIcon.VIDEO, L("视频", "Video")) {
                HapticsEngine.selectionTick(it)
                dismiss()
                onMediaAction(ComposerMediaAction.PICK_VIDEO)
            }
            addActionRow(AppIcon.CAMERA, L("拍照", "Camera")) {
                HapticsEngine.selectionTick(it)
                dismiss()
                onMediaAction(ComposerMediaAction.TAKE_PHOTO)
            }

            rootCard.addView(
                View(context).apply { setBackgroundColor(p.border) },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    context.dp(0.5f).coerceAtLeast(1),
                ).apply {
                    marginStart = context.dp(10f)
                    marginEnd = context.dp(10f)
                    topMargin = context.dp(4f)
                    bottomMargin = context.dp(4f)
                },
            )

            addActionRow(AppIcon.PLAN, L("计划模式", "Plan Mode"), isActive = isPlanMode) {
                val next = AppStore.toggleSessionPlanMode(targetSessionId)
                if (next) {
                    HapticsEngine.confirmAction(it)
                } else {
                    HapticsEngine.selectionTick(it)
                }
                dismiss()
                onPlanModeToggled(next)
            }

            addActionRow(AppIcon.USERS, L("多 Agent 协同", "Multi-Agent"), isActive = isMultiAgentMode) {
                val next = AppStore.toggleSessionMultiAgentMode(targetSessionId)
                if (next) {
                    HapticsEngine.confirmAction(it)
                } else {
                    HapticsEngine.selectionTick(it)
                }
                dismiss()
                onMultiAgentToggled(next)
            }

            rootCard
        }
    }
}
