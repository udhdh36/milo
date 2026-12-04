package com.nexusai.app.ui.chat

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.ActivityStatusView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.SubAgentStatus
import com.nexusai.app.state.AppStore
import kotlin.math.min

/**
 * Paseo-mobile-style floating composer track bar (`ComposerTrackBar` + `SubagentsTrack` +
 * `ParentAgentPill` + `WorkspaceDiffStatPill`) anchored directly above the chat composer.
 *
 * When collapsed, it renders a single horizontal row of compact pills (`~32dp` tall) that passes
 * touches in trailing whitespace straight through to the chat list underneath. Tapping the
 * subagents pill expands an upward-growing floating panel right above the pill bar.
 */
class ComposerSubagentsTrackView(
    context: Context,
    private val onSelectSession: (String) -> Unit,
    private val onDetachSubagent: (ChatSession) -> Unit,
    private val onArchiveSubagent: (ChatSession) -> Unit,
    private val onArchiveFinished: () -> Unit,
) : LinearLayout(context) {

    var isExpanded: Boolean = false
        private set

    var onExpandedChanged: ((Boolean) -> Unit)? = null

    var hasVisiblePills: Boolean = false
        private set

    private var touchCapturingInTrack: Boolean = false

    private var boundParentSession: ChatSession? = null
    private var boundSubagents: List<ChatSession> = emptyList()
    private var boundCurrentDiffAdded: Int = 0
    private var boundCurrentDiffRemoved: Int = 0
    private var boundSessionKey: String = ""

    private val expandedPanelHeader = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14f), dp(11f), dp(10f), dp(9f))
    }
    private val expandedPanelTitle = TextView(context).apply {
        text = "Subagent"
        textSize = 13.5f
        typeface = fontSemibold
    }
    private val expandedPanelCountBadge = TextView(context).apply {
        textSize = 11.5f
        typeface = fontMedium
        fontFeatureSettings = "tnum"
        setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
    }
    private val archiveFinishedBtn = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
    }
    private val archiveFinishedIcon = ImageView(context)
    private val archiveFinishedLabel = TextView(context).apply {
        text = L("归档已完成", "Archive Done")
        textSize = 12f
        typeface = fontMedium
    }
    private val collapsePanelBtn = FrameLayout(context).apply {
        contentDescription = L("收起 Subagent 面板", "Collapse subagent panel")
    }
    private val collapsePanelIcon = ImageView(context)
    private val expandedHeaderDivider = makeDivider(context, 0x14000000)

    private val expandedRowsContainer = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
    }
    private val expandedRowsScroll = TrackMaxHeightScrollView(context, dp(228f)).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(
            expandedRowsContainer,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }

    private val expandedPanelCard = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
        isClickable = true
        isFocusable = false
        clipToOutline = true
        applySoftShadow(this, 14f)
    }

    private val pillRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val pillScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipChildren = false
        clipToPadding = false
        addView(
            pillRow,
            FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
    }

    val collapsedPillHeightPx: Int
        get() = if (!hasVisiblePills) 0 else pillScroll.height.let { if (it > 0) it else dp(32f) }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        visibility = View.GONE

        archiveFinishedBtn.addView(
            archiveFinishedIcon,
            LayoutParams(dp(12.5f), dp(12.5f)).apply { marginEnd = dp(4f) },
        )
        archiveFinishedBtn.addView(archiveFinishedLabel)
        archiveFinishedBtn.setOnClickListener { btn ->
            HapticsEngine.selectionTick(btn)
            onArchiveFinished()
        }

        collapsePanelBtn.addView(
            collapsePanelIcon,
            FrameLayout.LayoutParams(dp(14f), dp(14f), Gravity.CENTER),
        )
        collapsePanelBtn.setOnClickListener { btn ->
            HapticsEngine.selectionTick(btn)
            collapse(animate = true)
        }

        expandedPanelHeader.addView(expandedPanelTitle)
        expandedPanelHeader.addView(
            expandedPanelCountBadge,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(7f)
            },
        )
        expandedPanelHeader.addView(
            View(context),
            LayoutParams(0, 1, 1f),
        )
        expandedPanelHeader.addView(archiveFinishedBtn)
        expandedPanelHeader.addView(
            collapsePanelBtn,
            LayoutParams(dp(28f), dp(28f)).apply { marginStart = dp(4f) },
        )

        expandedPanelCard.addView(
            expandedPanelHeader,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        expandedPanelCard.addView(expandedHeaderDivider)
        expandedPanelCard.addView(
            expandedRowsScroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )

        addView(
            expandedPanelCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            },
        )
        addView(
            pillScroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }

    fun bind(
        currentSession: ChatSession,
        parentSession: ChatSession?,
        subagents: List<ChatSession>,
        visibleInCurrentPage: Boolean,
    ) {
        if (boundSessionKey.isNotEmpty() && boundSessionKey != currentSession.id) {
            collapse(animate = false)
        }
        boundSessionKey = currentSession.id
        boundParentSession = parentSession
        boundSubagents = subagents
        boundCurrentDiffAdded = currentSession.diffAdded
        boundCurrentDiffRemoved = currentSession.diffRemoved

        val hasDiffPill = (subagents.sumOf { it.diffAdded } + currentSession.diffAdded) > 0 ||
            (subagents.sumOf { it.diffRemoved } + currentSession.diffRemoved) > 0
        val shouldShow = visibleInCurrentPage &&
            (parentSession != null || subagents.isNotEmpty() || hasDiffPill)

        hasVisiblePills = shouldShow
        if (!shouldShow) {
            collapse(animate = false)
            visibility = View.GONE
            return
        }

        visibility = View.VISIBLE
        if (subagents.isEmpty() && isExpanded) {
            collapse(animate = false)
        }

        rebuildPills()
        if (isExpanded) {
            rebuildExpandedPanel()
        }
    }

    fun collapseIfExpanded(): Boolean {
        if (!isExpanded) return false
        collapse(animate = true)
        return true
    }

    private fun toggleExpanded() {
        if (boundSubagents.isEmpty()) return
        if (isExpanded) {
            collapse(animate = true)
        } else {
            expand()
        }
    }

    private fun expand() {
        if (boundSubagents.isEmpty() || isExpanded) return
        isExpanded = true
        onExpandedChanged?.invoke(true)
        rebuildPills()
        rebuildExpandedPanel()
        expandedPanelCard.animate().cancel()
        expandedPanelCard.visibility = View.VISIBLE
        expandedPanelCard.alpha = 0f
        expandedPanelCard.translationY = dpF(8f)
        expandedPanelCard.scaleX = 0.96f
        expandedPanelCard.scaleY = 0.96f
        expandedPanelCard.post {
            if (!isExpanded) return@post
            expandedPanelCard.pivotX = min(dpF(56f), expandedPanelCard.width * 0.25f)
            expandedPanelCard.pivotY = expandedPanelCard.height.toFloat()
        }
        expandedPanelCard.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(170L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction(null)
            .start()
    }

    private fun collapse(animate: Boolean) {
        if (!isExpanded && expandedPanelCard.visibility == View.GONE) return
        val wasExpanded = isExpanded
        isExpanded = false
        if (wasExpanded) {
            onExpandedChanged?.invoke(false)
        }
        if (hasVisiblePills) {
            rebuildPills()
        }
        expandedPanelCard.animate().cancel()
        if (!animate || expandedPanelCard.visibility != View.VISIBLE) {
            expandedPanelCard.visibility = View.GONE
            resetPanelTransform()
            return
        }
        expandedPanelCard.animate()
            .alpha(0f)
            .translationY(dpF(6f))
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(130L)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .withEndAction {
                if (!isExpanded) {
                    expandedPanelCard.visibility = View.GONE
                    resetPanelTransform()
                }
            }
            .start()
    }

    private fun resetPanelTransform() {
        expandedPanelCard.alpha = 1f
        expandedPanelCard.translationY = 0f
        expandedPanelCard.scaleX = 1f
        expandedPanelCard.scaleY = 1f
    }

    private fun localizeSubagentSegment(raw: String): String {
        if (!MiloL10n.isEnglish) return raw
        val m = Regex("""^(\d+)\s*个\s*(.+)$""").matchEntire(raw.trim())
        if (m != null) {
            val n = m.groupValues[1].toIntOrNull() ?: 0
            val tail = m.groupValues[2].trim()
            if (tail.equals("subagent", ignoreCase = true)) {
                return if (n == 1) "1 subagent" else "$n subagents"
            }
            return "$n ${MiloL10n.localize(tail)}"
        }
        return MiloL10n.localize(raw)
    }

    private fun rebuildPills() {
        val p = AppStore.palette
        val stroke = dp(0.75f).coerceAtLeast(1)
        pillRow.removeAllViews()

        fun addPillSpacerIfNeeded() {
            if (pillRow.childCount > 0) {
                val last = pillRow.getChildAt(pillRow.childCount - 1)
                (last.layoutParams as? MarginLayoutParams)?.marginEnd = dp(6f)
            }
        }

        val parent = boundParentSession
        if (parent != null) {
            addPillSpacerIfNeeded()
            val parentPill = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(32f)
                setPadding(dp(8f), dp(5f), dp(11f), dp(5f))
                background = roundedBg(p.bgSurface, dpF(16f), stroke, p.borderStrong)
                setOnClickListener { btn ->
                    HapticsEngine.selectionTick(btn)
                    collapse(animate = false)
                    onSelectSession(parent.id)
                }
            }
            applySoftShadow(parentPill, 5f)
            parentPill.addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(AppIcon.BACK, p.textSecondary, dpF(1.9f)))
                },
                LayoutParams(dp(13.5f), dp(13.5f)).apply { marginEnd = dp(5f) },
            )
            parentPill.addView(
                ActivityStatusView(context).apply {
                    val parentState = AppStore.sessionActivityState(parent)
                    bind(parentState, p, showMutedWhenIdle = true)
                },
                LayoutParams(dp(11.5f), dp(11.5f)).apply { marginEnd = dp(5f) },
            )
            parentPill.addView(
                TextView(context).apply {
                    text = L("返回 · ${parent.title}", "Back · ${parent.title}")
                    textSize = 12.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    includeFontPadding = false
                    maxLines = 1
                    maxWidth = dp(164f)
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            pillRow.addView(
                parentPill,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
        }

        if (boundSubagents.isNotEmpty()) {
            addPillSpacerIfNeeded()
            val segments = AppStore.buildSubagentPillSegments(boundSubagents)
            val pillFill = if (isExpanded) {
                ColorUtils.blendARGB(p.bgSurface, p.bgElevated, if (p.isDark) 0.75f else 0.9f)
            } else {
                p.bgSurface
            }
            val pillStroke = if (isExpanded) ColorUtils.setAlphaComponent(p.accent, 130) else p.borderStrong
            val subagentsPill = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(32f)
                setPadding(dp(11f), dp(5f), dp(9f), dp(5f))
                background = roundedBg(pillFill, dpF(16f), stroke, pillStroke)
                setOnClickListener { btn ->
                    HapticsEngine.selectionTick(btn)
                    toggleExpanded()
                }
            }
            applySoftShadow(subagentsPill, 5f)

            segments.forEachIndexed { idx, seg ->
                if (idx > 0) {
                    subagentsPill.addView(
                        TextView(context).apply {
                            text = "·"
                            textSize = 12f
                            typeface = fontMedium
                            setTextColor(p.textMuted)
                            includeFontPadding = false
                            setPadding(dp(5f), 0, dp(5f), 0)
                        },
                    )
                }
                if (seg.status != null) {
                    val markSize = if (seg.status == SubAgentStatus.RUNNING) dp(11.5f) else dp(10.5f)
                    subagentsPill.addView(
                        ActivityStatusView(context).apply {
                            bind(seg.status.toActivityState(), p, showMutedWhenIdle = true)
                        },
                        LayoutParams(markSize, markSize).apply { marginEnd = dp(6f) },
                    )
                }
                subagentsPill.addView(
                    TextView(context).apply {
                        text = localizeSubagentSegment(seg.text)
                        textSize = 12.5f
                        typeface = fontMedium
                        fontFeatureSettings = "tnum"
                        setTextColor(if (isExpanded) p.textPrimary else p.textSecondary)
                        includeFontPadding = false
                        maxLines = 1
                    },
                )
            }

            subagentsPill.addView(
                ImageView(context).apply {
                    val chevron = if (isExpanded) AppIcon.CHEVRON_DOWN else AppIcon.CHEVRON_UP
                    setImageDrawable(
                        AppIconDrawable(chevron, if (isExpanded) p.accent else p.textMuted, dpF(1.85f)),
                    )
                },
                LayoutParams(dp(12.5f), dp(12.5f)).apply { marginStart = dp(6f) },
            )

            pillRow.addView(
                subagentsPill,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
        }

        val totalAdded = boundSubagents.sumOf { it.diffAdded } + boundCurrentDiffAdded
        val totalRemoved = boundSubagents.sumOf { it.diffRemoved } + boundCurrentDiffRemoved
        if (totalAdded > 0 || totalRemoved > 0) {
            addPillSpacerIfNeeded()
            val diffPill = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(32f)
                setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                background = roundedBg(p.bgSurface, dpF(16f), stroke, p.borderStrong)
                if (boundSubagents.isNotEmpty()) {
                    setOnClickListener { btn ->
                        HapticsEngine.selectionTick(btn)
                        toggleExpanded()
                    }
                }
            }
            applySoftShadow(diffPill, 5f)
            if (totalAdded > 0) {
                diffPill.addView(
                    TextView(context).apply {
                        text = "+$totalAdded"
                        textSize = 12f
                        typeface = fontMedium
                        fontFeatureSettings = "tnum"
                        setTextColor(p.accent)
                        includeFontPadding = false
                        maxLines = 1
                    },
                )
            }
            if (totalRemoved > 0) {
                diffPill.addView(
                    TextView(context).apply {
                        text = "-$totalRemoved"
                        textSize = 12f
                        typeface = fontMedium
                        fontFeatureSettings = "tnum"
                        setTextColor(p.danger)
                        includeFontPadding = false
                        maxLines = 1
                    },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        if (totalAdded > 0) marginStart = dp(5f)
                    },
                )
            }
            pillRow.addView(
                diffPill,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
        }
    }

    private fun rebuildExpandedPanel() {
        val p = AppStore.palette
        val stroke = dp(0.75f).coerceAtLeast(1)
        expandedPanelCard.background = roundedBg(p.bgSurface, dpF(18f), stroke, p.borderStrong)
        expandedHeaderDivider.setBackgroundColor(p.border)

        expandedPanelTitle.setTextColor(p.textPrimary)
        expandedPanelCountBadge.text = "${boundSubagents.size}"
        expandedPanelCountBadge.setTextColor(p.textSecondary)
        expandedPanelCountBadge.background = roundedBg(p.bgElevated, dpF(9f))

        val finishedCount = AppStore.countFinishedSubagents(boundSubagents)
        archiveFinishedBtn.visibility = if (finishedCount > 0) View.VISIBLE else View.GONE
        archiveFinishedBtn.background = roundedBg(p.bgElevated, dpF(10f), stroke, p.border)
        archiveFinishedIcon.setImageDrawable(AppIconDrawable(AppIcon.ARCHIVE, p.textSecondary, dpF(1.75f)))
        archiveFinishedLabel.text = L("归档已完成", "Archive Done")
        archiveFinishedLabel.setTextColor(p.textSecondary)

        collapsePanelBtn.contentDescription = L("收起 Subagent 面板", "Collapse subagent panel")
        collapsePanelBtn.background = roundedBg(p.bgElevated, dpF(14f))
        collapsePanelIcon.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_DOWN, p.textSecondary, dpF(1.85f)))

        expandedRowsContainer.removeAllViews()
        boundSubagents.forEachIndexed { idx, sub ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(9f), dp(6f), dp(9f))
                background = roundedBg(0x00000000, dpF(12f))
                setOnClickListener { btn ->
                    HapticsEngine.selectionTick(btn)
                    collapse(animate = false)
                    onSelectSession(sub.id)
                }
            }

            val markSize = if (sub.subagentStatus == SubAgentStatus.RUNNING) dp(12f) else dp(10.5f)
            row.addView(
                ActivityStatusView(context).apply {
                    bind(sub.subagentStatus.toActivityState(), p, showMutedWhenIdle = true)
                },
                LayoutParams(markSize, markSize).apply { marginEnd = dp(8f) },
            )
            row.addView(
                ImageView(context).apply {
                    setImageDrawable(ProviderLogoDrawable(sub.providerName, p.textPrimary))
                },
                LayoutParams(dp(15f), dp(15f)).apply { marginEnd = dp(9f) },
            )

            val infoCol = LinearLayout(context).apply { orientation = VERTICAL }
            val titleRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(
                TextView(context).apply {
                    text = sub.title
                    textSize = 13.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            if (sub.diffAdded > 0 || sub.diffRemoved > 0) {
                val diffSpannable = SpannableStringBuilder().apply {
                    if (sub.diffAdded > 0) {
                        val s = length
                        append("+${sub.diffAdded}")
                        setSpan(ForegroundColorSpan(p.accent), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    if (sub.diffAdded > 0 && sub.diffRemoved > 0) {
                        append(" ")
                    }
                    if (sub.diffRemoved > 0) {
                        val s = length
                        append("-${sub.diffRemoved}")
                        setSpan(ForegroundColorSpan(p.danger), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                titleRow.addView(
                    TextView(context).apply {
                        text = diffSpannable
                        textSize = 11f
                        typeface = fontMedium
                        fontFeatureSettings = "tnum"
                        setTextColor(p.textMuted)
                        includeFontPadding = false
                        maxLines = 1
                    },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(6f)
                    },
                )
            }
            infoCol.addView(titleRow)

            val factParts = buildList {
                sub.subagentRoleBadge?.takeIf { it.isNotBlank() }?.let { add(MiloL10n.localize(it)) }
                add(sub.modelName)
                sub.isolationBadge?.takeIf { it.isNotBlank() }?.let { add(MiloL10n.localize(it)) }
                add(sub.durationLabel?.takeIf { it.isNotBlank() }?.let { MiloL10n.localize(it) } ?: sub.subagentStatus.label)
            }
            infoCol.addView(
                TextView(context).apply {
                    text = factParts.joinToString(" · ")
                    textSize = 11.5f
                    typeface = fontRegular
                    fontFeatureSettings = "tnum"
                    setTextColor(
                        when (sub.subagentStatus) {
                            SubAgentStatus.RUNNING, SubAgentStatus.NEEDS_REVIEW -> p.accent
                            SubAgentStatus.NEEDS_INPUT -> p.warning
                            SubAgentStatus.FAILED -> p.danger
                            SubAgentStatus.COMPLETED -> p.textMuted
                        },
                    )
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(2.5f)
                },
            )

            row.addView(
                infoCol,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) },
            )

            val hasWorktreeMergeTarget = sub.diffAdded > 0 ||
                sub.diffRemoved > 0 ||
                (sub.isolationBadge?.contains("Worktree", ignoreCase = true) == true && sub.subagentStatus == SubAgentStatus.COMPLETED)
            if (hasWorktreeMergeTarget) {
                val mergeBtn = FrameLayout(context).apply {
                    contentDescription = L("合并回主工作区", "Merge into main workspace")
                    background = roundedBg(p.bgElevated, dpF(10f))
                    setOnClickListener { btn ->
                        HapticsEngine.confirmAction(btn)
                        AppStore.mergeSubagentWorktree(sub.id) { ok, msg ->
                            com.nexusai.app.ui.components.MiloToast.show(
                                context,
                                if (ok) L("已合并「${sub.title}」：$msg", "Merged \"${sub.title}\": ${MiloL10n.localize(msg)}") else MiloL10n.localize(msg),
                            )
                        }
                    }
                    addView(
                        ImageView(context).apply {
                            setImageDrawable(AppIconDrawable(AppIcon.FORK, p.accent, dpF(1.75f)))
                        },
                        FrameLayout.LayoutParams(dp(13.5f), dp(13.5f), Gravity.CENTER),
                    )
                }
                row.addView(mergeBtn, LayoutParams(dp(28f), dp(28f)).apply { marginEnd = dp(5f) })
            }
            val detachBtn = FrameLayout(context).apply {
                contentDescription = L("分离 subagent", "Detach subagent")
                background = roundedBg(p.bgElevated, dpF(10f))
                setOnClickListener { btn ->
                    HapticsEngine.selectionTick(btn)
                    onDetachSubagent(sub)
                }
                addView(
                    ImageView(context).apply {
                        setImageDrawable(AppIconDrawable(AppIcon.UNLINK, p.textSecondary, dpF(1.75f)))
                    },
                    FrameLayout.LayoutParams(dp(13.5f), dp(13.5f), Gravity.CENTER),
                )
            }
            val archiveBtn = FrameLayout(context).apply {
                contentDescription = L("归档 subagent", "Archive subagent")
                background = roundedBg(p.bgElevated, dpF(10f))
                setOnClickListener { btn ->
                    HapticsEngine.selectionTick(btn)
                    onArchiveSubagent(sub)
                }
                addView(
                    ImageView(context).apply {
                        setImageDrawable(AppIconDrawable(AppIcon.ARCHIVE, p.textSecondary, dpF(1.75f)))
                    },
                    FrameLayout.LayoutParams(dp(13.5f), dp(13.5f), Gravity.CENTER),
                )
            }
            row.addView(detachBtn, LayoutParams(dp(28f), dp(28f)).apply { marginEnd = dp(5f) })
            row.addView(archiveBtn, LayoutParams(dp(28f), dp(28f)))

            expandedRowsContainer.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = dp(2f)
                },
            )
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!hasVisiblePills || visibility != View.VISIBLE) {
            touchCapturingInTrack = false
            return false
        }
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            val x = ev.x
            val y = ev.y
            val inExpandedPanel = isExpanded && expandedPanelCard.visibility == View.VISIBLE &&
                x >= expandedPanelCard.left && x <= expandedPanelCard.right &&
                y >= expandedPanelCard.top && y <= expandedPanelCard.bottom
            val contentRightInScroll = (pillRow.right - pillScroll.scrollX).coerceAtLeast(0)
            val pillsVisibleRight = (pillScroll.left + contentRightInScroll).coerceAtMost(pillScroll.right)
            val inPills = pillScroll.visibility == View.VISIBLE &&
                x >= pillScroll.left && x <= pillsVisibleRight &&
                y >= pillScroll.top && y <= pillScroll.bottom

            if (!inExpandedPanel && !inPills) {
                touchCapturingInTrack = false
                if (isExpanded) {
                    collapse(animate = true)
                    return true
                }
                return false
            }
            touchCapturingInTrack = true
            return super.dispatchTouchEvent(ev)
        }

        if (!touchCapturingInTrack) {
            return false
        }
        val handled = super.dispatchTouchEvent(ev)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touchCapturingInTrack = false
        }
        return handled
    }

    private class TrackMaxHeightScrollView(
        context: Context,
        private val maxHeightPx: Int,
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val capSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, capSpec)
        }
    }
}
