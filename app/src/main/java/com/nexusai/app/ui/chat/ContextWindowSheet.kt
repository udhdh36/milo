package com.nexusai.app.ui.chat

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.MiloToast

/**
 * Compact 120Hz zero-allocation circular gauge rendered inside the expanded composer toolbar.
 */
internal class ContextRingView(context: Context) : View(context) {

    private var fraction = 0f
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dpF(1.9f)
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = context.dpF(2.0f)
    }
    private val arcBounds = RectF()

    fun update(newFraction: Float, trackColor: Int, progressColor: Int) {
        val clamped = newFraction.coerceIn(0f, 1f)
        if (fraction == clamped && trackPaint.color == trackColor && arcPaint.color == progressColor) {
            return
        }
        fraction = clamped
        trackPaint.color = trackColor
        arcPaint.color = progressColor
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val pad = arcPaint.strokeWidth * 0.75f
        arcBounds.set(pad, pad, w - pad, h - pad)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (arcBounds.width() <= 0f || arcBounds.height() <= 0f) return
        canvas.drawOval(arcBounds, trackPaint)
        if (fraction > 0f) {
            val sweep = (fraction * 360f).coerceAtLeast(18f).coerceAtMost(360f)
            canvas.drawArc(arcBounds, -90f, sweep, false, arcPaint)
        }
    }
}

/**
 * Concise anchored popover showing current context window usage & confirmed context compaction.
 */
object ContextWindowSheet {

    fun show(
        context: Context,
        anchorView: View,
        draftText: String,
        targetSessionId: String? = null,
        stagedAttachmentCount: Int = 0,
        onDismiss: (() -> Unit)? = null,
    ) {
        AnchoredPopover.show(
            context = context,
            anchorView = anchorView,
            preferredWidthDp = 280f,
            onDismiss = onDismiss,
        ) { dismissPopover ->
            val p = AppStore.palette
            val rootCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgSurface, context.dpF(MiloRadius.LG), context.dp(0.5f).coerceAtLeast(1), p.borderStrong)
                setPadding(context.dp(16f), context.dp(15f), context.dp(16f), context.dp(15f))
            }
            applySoftShadow(rootCard, 16f)

            fun rebuildContent() {
                rootCard.removeAllViews()
                val viewingProjId = AppStore.viewingProjectId
                val resolvedSessionId = targetSessionId ?: if (viewingProjId == null) AppStore.activeSession().id else null
                val session = resolvedSessionId?.let { sid -> AppStore.sessions.firstOrNull { it.id == sid } }
                val cfg = AppStore.currentSessionModelConfig(resolvedSessionId)
                val providerName = cfg.providerName
                val modelName = cfg.modelName
                val breakdown = AppStore.computeActiveContextBreakdown(
                    draftText = draftText,
                    stagedAttachmentCount = stagedAttachmentCount,
                    targetSessionId = resolvedSessionId,
                )
                val usageColor = when {
                    breakdown.usageFraction >= 0.88f -> p.danger
                    breakdown.usageFraction >= 0.65f -> p.warning
                    else -> p.accent
                }

                // Header row: label + %
                val topRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(
                    TextView(context).apply {
                        text = L("当前上下文窗口", "Context Window")
                        textSize = 13f
                        typeface = fontMedium
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                topRow.addView(
                    TextView(context).apply {
                        text = L("已用 ${breakdown.usagePercent}%", "${breakdown.usagePercent}% used")
                        textSize = 12.5f
                        typeface = fontSemibold
                        fontFeatureSettings = "tnum"
                        setTextColor(usageColor)
                    },
                )
                rootCard.addView(topRow)

                // Token ratio
                rootCard.addView(
                    TextView(context).apply {
                        text = "${AppStore.formatTokenCount(breakdown.usedTokens)} / ${AppStore.formatTokenCount(breakdown.maxTokens)} tokens"
                        textSize = MiloTypography.TITLE
                        typeface = fontSemibold
                        fontFeatureSettings = "tnum"
                        setTextColor(p.textPrimary)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = context.dp(6f)
                    },
                )

                // Model + remaining summary
                rootCard.addView(
                    TextView(context).apply {
                        text = L(
                            "$providerName · $modelName · 剩余 ${AppStore.formatTokenCount(breakdown.remainingTokens)}",
                            "$providerName · $modelName · ${AppStore.formatTokenCount(breakdown.remainingTokens)} left",
                        )
                        textSize = 11.5f
                        typeface = fontRegular
                        fontFeatureSettings = "tnum"
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = context.dp(3f)
                        bottomMargin = context.dp(12f)
                    },
                )

                // Progress track
                val barTrack = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    background = roundedBg(p.segmentedTrackBg, context.dpF(4f))
                }
                val usedWeight = breakdown.usageFraction.coerceIn(0.03f, 1f)
                val remWeight = (1f - usedWeight).coerceAtLeast(0.001f)
                barTrack.addView(
                    View(context).apply {
                        background = roundedBg(usageColor, context.dpF(4f))
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, usedWeight),
                )
                barTrack.addView(
                    View(context),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, remWeight),
                )
                rootCard.addView(
                    barTrack,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(7f)).apply {
                        bottomMargin = context.dp(14f)
                    },
                )

                // Compact context action button (requires confirmation popover)
                val isLocked = session?.isLocked == true
                val canCompact = session != null && !isLocked && session.messages.isNotEmpty() && breakdown.historyTokens > 600
                val estimatedSave = ((breakdown.historyTokens - (breakdown.historyTokens * 0.35f).toInt().coerceAtLeast(600))).coerceAtLeast(0)
                val compactBtn = TextView(context).apply {
                    text = when {
                        canCompact -> L("压缩上下文", "Compact Context")
                        isLocked -> L("会话已锁定，解锁后可压缩", "Chat locked; unlock to compact")
                        session == null -> L("项目新建会话待发起", "Start a new project chat first")
                        else -> L("当前无需压缩", "No compaction needed")
                    }
                    textSize = 13.5f
                    typeface = fontMedium
                    gravity = Gravity.CENTER
                    setTextColor(if (canCompact) p.bgSurface else p.textMuted)
                    setPadding(context.dp(14f), context.dp(11f), context.dp(14f), context.dp(11f))
                    background = roundedBg(if (canCompact) p.textPrimary else p.bgElevated, context.dpF(14f))
                    isEnabled = canCompact
                }
                if (canCompact) {
                    compactBtn.applyPressFeedback(p, cornerRadiusDp = 14f, onDarkSurface = !p.isDark)
                    compactBtn.setOnClickListener { btn ->
                        HapticsEngine.destructiveWarning(btn)
                        showConfirmCompactPopover(
                            context = context,
                            anchorBtn = btn,
                            estimatedSave = estimatedSave,
                            onConfirmed = {
                                val saved = AppStore.compactActiveSessionContext(resolvedSessionId)
                                if (saved > 0) {
                                    MiloToast.show(
                                        context,
                                        L(
                                            "已释放 ${AppStore.formatTokenCount(saved)} tokens",
                                            "Freed ${AppStore.formatTokenCount(saved)} tokens",
                                        ),
                                    )
                                }
                                dismissPopover()
                            },
                        )
                    }
                }
                rootCard.addView(
                    compactBtn,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }

            rebuildContent()
            rootCard
        }
    }

    private fun showConfirmCompactPopover(
        context: Context,
        anchorBtn: View,
        estimatedSave: Int,
        onConfirmed: () -> Unit,
    ) {
        AnchoredPopover.show(
            context = context,
            anchorView = anchorBtn,
            preferredWidthDp = 262f,
        ) { dismissConfirm ->
            val p = AppStore.palette
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(p.bgSurface, context.dpF(MiloRadius.LG), context.dp(0.5f).coerceAtLeast(1), p.borderStrong)
                setPadding(context.dp(16f), context.dp(15f), context.dp(16f), context.dp(15f))
            }
            applySoftShadow(card, 18f)

            card.addView(
                TextView(context).apply {
                    text = L("确认压缩上下文？", "Compact Context?")
                    textSize = MiloTypography.TITLE
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
            )
            card.addView(
                TextView(context).apply {
                    text = L(
                        "预计释放约 ${AppStore.formatTokenCount(estimatedSave)} tokens。",
                        "Frees about ${AppStore.formatTokenCount(estimatedSave)} tokens.",
                    )
                    textSize = 12.5f
                    typeface = fontRegular
                    fontFeatureSettings = "tnum"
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

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val cancelBtn = TextView(context).apply {
                text = L("取消", "Cancel")
                textSize = 13f
                typeface = fontMedium
                gravity = Gravity.CENTER
                setTextColor(p.textSecondary)
                background = roundedBg(p.bgElevated, context.dpF(12f))
                setPadding(context.dp(10f), context.dp(10f), context.dp(10f), context.dp(10f))
                applyPressFeedback(p, cornerRadiusDp = 12f)
                setOnClickListener { dismissConfirm() }
            }
            val confirmBtn = TextView(context).apply {
                text = L("确认压缩", "Compact")
                textSize = 13f
                typeface = fontMedium
                gravity = Gravity.CENTER
                setTextColor(p.bgSurface)
                background = roundedBg(p.textPrimary, context.dpF(12f))
                setPadding(context.dp(10f), context.dp(10f), context.dp(10f), context.dp(10f))
                applyPressFeedback(p, cornerRadiusDp = 12f, onDarkSurface = !p.isDark)
                setOnClickListener {
                    dismissConfirm()
                    onConfirmed()
                }
            }
            btnRow.addView(
                cancelBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(8f)
                },
            )
            btnRow.addView(
                confirmBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            card.addView(btnRow)
            card
        }
    }
}
