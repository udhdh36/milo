package com.nexusai.app.ui.chat

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.ReasoningOrbitalView
import com.nexusai.app.core.ReasoningVisualState
import com.nexusai.app.core.ShimmerTextView
import com.nexusai.app.core.ThemePalette
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.ui.bot.BotSheets
import kotlin.math.pow
import kotlin.math.roundToInt

private val SHELL_WRAPPER_REGEX = Regex(
    """^(?:env\s+(?:[A-Za-z_][A-Za-z0-9_]*=\S+\s+)*)?(?:/(?:usr/)?(?:local/)?bin/)?(?:zsh|bash|sh)\s+(?:-[A-Za-z]*c|-c)\s+(.+)$""",
    RegexOption.IGNORE_CASE,
)
private val USER_HOME_PATH_REGEX = Regex("""/(?:Users|home)/[^/\s"']+""")
private val HOME_VAR_REGEX = Regex("""\$\{?HOME\}?""")
private val RUN_CMD_PREFIX_REGEX = Regex("""^(?:run_command|run_shell)\s+""", RegexOption.IGNORE_CASE)
private val BARE_SHELL_PLACEHOLDER_REGEX = Regex("""^(?:bash|run_command|run_shell)$""", RegexOption.IGNORE_CASE)
private val MULTI_SPACE_REGEX = Regex("""\s+""")
private val THINKING_LINE_PREFIX_REGEX = Regex("""^(?:>+\s*|#+\s*|[-*+]\s+|\d+[.)]\s+)""")
private val THINKING_FENCE_OR_RULE_REGEX = Regex("""^(?:`{3,}.*|[-*_]{3,})$""")

internal fun cleanProcessCommandPreview(rawCommand: String, maxChars: Int = 68): String {
    var s = rawCommand.replace('\r', ' ').replace('\n', ' ').trim()
    if (s.isEmpty()) return ""
    if (s.startsWith("$ ")) {
        s = s.removePrefix("$ ").trim()
    }
    s = s.replace(MULTI_SPACE_REGEX, " ").trim()

    // Unwrap shell invocation wrappers like `/bin/zsh -lc '...'`
    repeat(2) {
        val match = SHELL_WRAPPER_REGEX.matchEntire(s) ?: return@repeat
        var inner = match.groupValues[1].trim()
        if (inner.length >= 2 &&
            ((inner.startsWith("'") && inner.endsWith("'")) ||
                (inner.startsWith("\"") && inner.endsWith("\"")))
        ) {
            inner = inner.substring(1, inner.length - 1)
        } else if (inner.startsWith("'") || inner.startsWith("\"")) {
            // Command may already be truncated by daemon before closing quote
            inner = inner.substring(1)
        }
        s = inner
            .replace("'\\''", "'")
            .replace("\\\"", "\"")
            .replace("\\'", "'")
            .trim()
    }

    s = s.replace(RUN_CMD_PREFIX_REGEX, "")
        .let { if (it.startsWith("Bash ")) it.removePrefix("Bash ").trim() else it }
        .replace(HOME_VAR_REGEX, "~")
        .replace(USER_HOME_PATH_REGEX, "~")
        .replace(MULTI_SPACE_REGEX, " ")
        .trim()
    if (BARE_SHELL_PLACEHOLDER_REGEX.matches(s)) return ""

    if (maxChars >= 4 && s.length > maxChars) {
        return s.take(maxChars - 1).trimEnd() + "…"
    }
    return s
}

internal fun extractLatestThinkingSnippet(thinkingRaw: String, maxChars: Int = 56): String {
    if (thinkingRaw.isBlank()) return ""
    val lines = thinkingRaw.split('\n')
    for (i in lines.lastIndex downTo 0) {
        val rawLine = lines[i].trim()
        if (rawLine.isEmpty() || THINKING_FENCE_OR_RULE_REGEX.matches(rawLine)) continue
        var cleaned = rawLine
            .replace(THINKING_LINE_PREFIX_REGEX, "")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace("*", "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) continue
        if (maxChars >= 4 && cleaned.length > maxChars) {
            cleaned = cleaned.take(maxChars - 1).trimEnd() + "…"
        }
        return cleaned
    }
    return ""
}

internal fun formatStreamingStepSummary(step: BotProcessStep): String {
    val title = step.title.trim()
    val cleanCmd = cleanProcessCommandPreview(step.command, maxChars = 46)
    when (title) {
        "终端命令执行", "命令执行", "执行命令" -> return if (cleanCmd.isNotEmpty()) {
            L("终端命令 · $cleanCmd", "Command · $cleanCmd")
        } else {
            L("终端命令执行", "Running command")
        }
        "调用工具" -> return if (cleanCmd.isNotEmpty()) {
            L("调用工具 · $cleanCmd", "Tool · $cleanCmd")
        } else {
            L("调用工具", "Calling tool")
        }
    }
    val kind = resolveEffectiveToolKind(step)
    val actionTitle = resolveStepActionTitle(step)
    val target = if (kind == "shell") cleanCmd else resolveStepTargetText(step)
    val clippedTarget = if (target.length > 44) target.take(43).trimEnd() + "…" else target
    if (clippedTarget.isEmpty()) return actionTitle
    if (actionTitle.contains(clippedTarget, ignoreCase = true) ||
        clippedTarget.contains(actionTitle, ignoreCase = true)
    ) {
        return actionTitle
    }
    // Deduplicate when actionTitle already ends with a truncated command prefix,
    // e.g. "运行单元测试 · go test -race" + "go test -race ./internal/server".
    val sepIdx = actionTitle.indexOf(" · ")
    if (sepIdx > 0) {
        val baseAction = actionTitle.substring(0, sepIdx).trim()
        val trailing = actionTitle.substring(sepIdx + 3).trim()
        if (trailing.isNotEmpty() &&
            (clippedTarget.startsWith(trailing, ignoreCase = true) ||
                trailing.startsWith(clippedTarget, ignoreCase = true))
        ) {
            return if (clippedTarget.length >= trailing.length) {
                "$baseAction · $clippedTarget"
            } else {
                actionTitle
            }
        }
    }
    return "$actionTitle · $clippedTarget"
}

internal fun resolveEmptyTracePlaceholder(isStreaming: Boolean): String =
    if (isStreaming) {
        L("思考中", "Thinking")
    } else {
        L("本次回复未返回详细思考内容", "No detailed reasoning returned for this reply")
    }

/**
 * Quiet-Luxury editorial reasoning + leading-tools disclosure section:
 * - Pre-content wait (no thinking/steps yet): clean borderless inline "思考中" row (no empty box, no fake chevron).
 * - Live thinking & tools: seamless editorial disclosure header + hair-thin 1.5dp vertical quote-rail aligned
 *   precisely beneath the calm breathing ink dot, auto-revealing live reasoning & steps without jarring glare.
 * - Settled: understated one-line summary that springs open on tap to reveal full thinking & tool timeline.
 */
internal class ReasoningTraceCardView(context: Context) : LinearLayout(context) {

    var onToggleExpand: (() -> Unit)? = null

    private val cardBgDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpF(10f)
    }

    private val headerRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(44f)
        setPadding(dp(0f), dp(5f), dp(4f), dp(5f))
        isClickable = true
        isFocusable = true
    }
    private val orbitalView = ReasoningOrbitalView(context)
    private val tickerHost = TickerTitleSwitcher(context)
    private val metaTv = TextView(context).apply {
        textSize = 11.5f
        typeface = fontRegular
        fontFeatureSettings = "tnum"
        includeFontPadding = false
        maxLines = 1
    }
    private val chevronIv = ImageView(context)

    private val bodyHost = AccordionRevealContainer(context)
    private val headerBodyDivider = View(context).apply {
        visibility = View.GONE
    }
    private val bodyWrap = LinearLayout(context).apply {
        orientation = VERTICAL
    }
    private val bodyCol = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(0f), dp(4f), dp(2f), dp(6f))
    }
    private val thinkingTitleTv = TextView(context).apply {
        text = L("思考过程", "Thinking Process")
        textSize = 11f
        typeface = fontMedium
        includeFontPadding = false
    }
    private val thinkingAccentBar = View(context)
    private val thinkingBodyTv = SelectableProseTextView(context).apply {
        textSize = 13f
        typeface = fontRegular
        setLineSpacing(dpF(3.2f), 1.08f)
    }
    private val thinkingScrollView = CappedThinkingScrollView(context, dp(156f)).apply {
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = true
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(20f))
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(
            thinkingBodyTv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }
    private val thinkingQuoteRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        addView(
            thinkingAccentBar,
            LayoutParams(dp(1.5f).coerceAtLeast(2), LayoutParams.MATCH_PARENT).apply {
                // Geometrically centered directly under the 12dp breathing dot (6dp - 0.75dp = 5.25dp)
                marginStart = dp(5.25f)
                marginEnd = dp(12f)
                topMargin = dp(2f)
                bottomMargin = dp(2f)
            },
        )
        addView(
            thinkingScrollView,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
    }
    private val thinkingBox = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
        addView(
            thinkingTitleTv,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5f)
            },
        )
        addView(
            thinkingQuoteRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }
    private val sectionDivider = View(context).apply {
        visibility = View.GONE
    }
    private val emptyWaitTv = TextView(context).apply {
        textSize = 11.5f
        typeface = fontRegular
        visibility = View.GONE
    }
    private val stepsCol = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
    }
    private val logLinkTv = TextView(context).apply {
        text = L("查看完整日志", "View full log")
        textSize = 13f
        typeface = fontMedium
        minHeight = dp(44f)
        gravity = Gravity.CENTER_VERTICAL
        compoundDrawablePadding = dp(3f)
        setPadding(0, 0, dp(8f), 0)
    }

    private val liveStepClockViews = mutableListOf<Pair<TextView, BotProcessStep>>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var timerScheduled = false
    private val timerRunnable = Runnable {
        timerScheduled = false
        if (!isAttachedToWindow || !isShown || !boundIsStreaming) return@Runnable
        updateMetaClockText()
        scheduleNextClockTick()
    }

    private var boundMsgId: String? = null
    private var boundIsStreaming: Boolean = false
    private var boundIsExpanded: Boolean = false
    private var boundIsFatalError: Boolean = false
    private var boundRightMeta: String = ""
    private var boundStreamStartUptimeMs: Long = 0L
    private var boundPalette: ThemePalette? = null
    private var currentSteps: List<BotProcessStep> = emptyList()
    private var allStepsForSheet: List<BotProcessStep> = emptyList()
    private var currentThinkingRaw: String = ""
    private var lastBodyStructSig: String? = null
    private var lastBodyThinking: String? = null

    private var animFraction: Float = 0f
    private val accordionSpring = ChoreographerSpringAnimator(
        stiffness = MiloMotion.SPRING_ACCORDION_STIFFNESS,
        dampingRatio = MiloMotion.SPRING_ACCORDION_DAMPING,
        onUpdate = { pos ->
            applyAccordionFraction((pos / MiloMotion.SPRING_NORM_SCALE).coerceIn(0f, 1f))
        },
        onSettle = {
            applyAccordionFraction(if (boundIsExpanded) 1f else 0f)
        },
    )

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        background = cardBgDrawable

        headerRow.addView(
            orbitalView,
            LayoutParams(dp(12f), dp(12f)).apply {
                marginEnd = dp(8f)
            },
        )
        headerRow.addView(
            tickerHost,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            },
        )
        headerRow.addView(
            metaTv,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6f)
            },
        )
        headerRow.addView(
            chevronIv,
            LayoutParams(dp(10f), dp(10f)),
        )

        headerRow.setOnTouchListener { v, ev ->
            if (!v.isClickable) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .alpha(0.62f)
                        .setDuration(MiloMotion.PRESS_DOWN_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .alpha(1f)
                        .setDuration(MiloMotion.PRESS_UP_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .start()
                }
            }
            false
        }
        headerRow.setOnClickListener {
            if (currentThinkingRaw.isNotEmpty() || currentSteps.isNotEmpty()) {
                onToggleExpand?.invoke()
            }
        }

        bodyCol.addView(
            thinkingBox,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        bodyCol.addView(
            sectionDivider,
            LayoutParams(LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = dp(10f)
                bottomMargin = dp(10f)
            },
        )
        bodyCol.addView(
            emptyWaitTv,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        bodyCol.addView(
            stepsCol,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        logLinkTv.setOnClickListener { btn ->
            val sheetSteps = if (allStepsForSheet.isNotEmpty()) allStepsForSheet else currentSteps
            BotSheets.showProcessLogSheet(context, sheetSteps, currentThinkingRaw.ifEmpty { null })
        }
        bodyCol.addView(
            logLinkTv,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )

        bodyWrap.addView(
            headerBodyDivider,
            LayoutParams(LayoutParams.MATCH_PARENT, 1).apply {
                marginStart = dp(12f)
                marginEnd = dp(12f)
            },
        )
        bodyWrap.addView(
            bodyCol,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        bodyHost.addView(
            bodyWrap,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(bodyHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        com.nexusai.app.core.DisplayRefreshRateHelper.applyHighFrameRate(thinkingBodyTv)
        com.nexusai.app.core.DisplayRefreshRateHelper.applyHighFrameRate(thinkingScrollView)
        applyAccordionFraction(0f)
    }

    fun bind(
        msgId: String,
        isStreaming: Boolean,
        isExpanded: Boolean,
        traceTitle: String,
        rightMeta: String,
        isFatalError: Boolean,
        thinkingRaw: String,
        steps: List<BotProcessStep>,
        streamStartUptimeMs: Long,
        palette: ThemePalette,
        allMessageSteps: List<BotProcessStep> = steps,
    ) {
        val hasContent = thinkingRaw.isNotEmpty() || steps.isNotEmpty()
        val effectiveExpanded = isExpanded && hasContent
        val msgChanged = boundMsgId != msgId
        val wasExpanded = boundIsExpanded
        boundMsgId = msgId
        boundIsStreaming = isStreaming
        boundIsExpanded = effectiveExpanded
        boundIsFatalError = isFatalError
        boundRightMeta = rightMeta
        boundStreamStartUptimeMs = streamStartUptimeMs
        boundPalette = palette
        currentSteps = steps
        allStepsForSheet = allMessageSteps
        currentThinkingRaw = thinkingRaw

        // Editorial borderless Quiet-Luxury surface — seamlessly woven into Porcelain/Obsidian canvas
        cardBgDrawable.setColor(0x00000000)
        cardBgDrawable.setStroke(0, 0x00000000)
        headerBodyDivider.visibility = View.GONE

        headerRow.isClickable = hasContent
        headerRow.isFocusable = hasContent
        chevronIv.visibility = if (hasContent) View.VISIBLE else View.GONE

        // Accessibility summary on header
        headerRow.contentDescription = buildString {
            append(traceTitle)
            if (rightMeta.isNotEmpty()) append("，").append(rightMeta)
            if (hasContent) {
                if (effectiveExpanded) append(L("，已展开", ", expanded")) else append(L("，点按展开", ", tap to expand"))
            }
        }

        // Left calm breathing ink indicator
        val visualState = when {
            isFatalError -> ReasoningVisualState.ERROR
            isStreaming -> ReasoningVisualState.STREAMING
            else -> ReasoningVisualState.COMPLETED
        }
        orbitalView.bind(visualState, palette)

        // Middle title with calm crossfade & whisper-soft silk sheen
        tickerHost.bindTitle(
            msgId = msgId,
            title = traceTitle,
            isStreaming = isStreaming,
            isExpanded = effectiveExpanded,
            isFatalError = isFatalError,
            palette = palette,
        )

        // Right-aligned quiet tabular metadata
        metaTv.setTextColor(if (isFatalError) palette.danger else palette.textMuted)

        // Delicate chevron icon
        chevronIv.setImageDrawable(
            AppIconDrawable(AppIcon.CHEVRON_DOWN, ColorUtils.setAlphaComponent(palette.textMuted, 190), dpF(1.6f)),
        )

        if (msgChanged) {
            lastBodyStructSig = null
            lastBodyThinking = null
            thinkingScrollView.resetManualScroll()
        }

        // Expanded content (rebuild only when expanded or transitioning into expanded)
        if (effectiveExpanded || animFraction > 0.005f) {
            val prevSig = lastBodyStructSig
            val prevThink = lastBodyThinking
            bindExpandedBody(
                isStreaming = isStreaming,
                isFatalError = isFatalError,
                thinkingRaw = thinkingRaw,
                steps = steps,
                palette = palette,
            )
            if (prevSig != lastBodyStructSig || prevThink != lastBodyThinking) {
                bodyHost.invalidateMeasuredContent()
            }
        } else {
            liveStepClockViews.clear()
        }

        updateMetaClockText()
        if (isStreaming) {
            scheduleNextClockTick()
        } else {
            cancelClockTick()
        }

        // Drive accordion spring cleanly on expand/collapse transitions
        val targetFraction = if (effectiveExpanded) 1f else 0f
        if (msgChanged) {
            bodyHost.invalidateMeasuredContent()
            accordionSpring.snapTo(targetFraction * 1000f)
        } else if (wasExpanded != effectiveExpanded) {
            if (effectiveExpanded) {
                thinkingScrollView.resetManualScroll()
            }
            if (ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow && isShown) {
                accordionSpring.animateTo(
                    startPos = animFraction * 1000f,
                    targetPos = targetFraction * 1000f,
                    initialVelocity = accordionSpring.currentVelocity,
                )
            } else {
                accordionSpring.snapTo(targetFraction * 1000f)
            }
        } else if (!accordionSpring.isRunning && kotlin.math.abs(animFraction - targetFraction) > 0.005f) {
            accordionSpring.snapTo(targetFraction * 1000f)
        }

        if (effectiveExpanded && isStreaming && thinkingRaw.isNotEmpty() && !thinkingScrollView.userScrolledManually) {
            thinkingScrollView.scrollToBottomInternal()
        }
    }

    private fun applyAccordionFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        animFraction = clamped
        bodyHost.setRevealFraction(clamped, expanding = boundIsExpanded)
        chevronIv.rotation = clamped * 180f
    }

    private fun updateMetaClockText() {
        val nowWallMs = System.currentTimeMillis()
        val hasContent = currentThinkingRaw.isNotEmpty() || currentSteps.isNotEmpty()
        val txt = if (boundIsStreaming) {
            if (!hasContent) {
                ""
            } else {
                val elapsedSec = if (boundStreamStartUptimeMs > 0L) {
                    ((SystemClock.uptimeMillis() - boundStreamStartUptimeMs) / 1000L).coerceAtLeast(0L)
                } else {
                    0L
                }
                val secStr = if (elapsedSec > 0L) "${elapsedSec}s" else ""
                when {
                    boundRightMeta.isNotEmpty() && secStr.isNotEmpty() -> "$boundRightMeta · $secStr"
                    boundRightMeta.isNotEmpty() -> boundRightMeta
                    else -> secStr
                }
            }
        } else {
            boundRightMeta
        }
        if (txt.isEmpty()) {
            if (metaTv.visibility != View.GONE) metaTv.visibility = View.GONE
            if (!metaTv.text.isNullOrEmpty()) metaTv.text = ""
        } else {
            if (metaTv.visibility != View.VISIBLE) metaTv.visibility = View.VISIBLE
            if (metaTv.text?.toString() != txt) {
                metaTv.text = txt
            }
        }
        if (boundIsStreaming && liveStepClockViews.isNotEmpty()) {
            for ((tv, step) in liveStepClockViews) {
                val stepTxt = formatStepDurationLabel(step, parentIsStreaming = true, nowWallMs = nowWallMs)
                if (tv.text?.toString() != stepTxt) {
                    tv.text = stepTxt
                }
            }
        }
    }

    private fun scheduleNextClockTick() {
        if (timerScheduled || !isAttachedToWindow || !boundIsStreaming) return
        val elapsedMs = if (boundStreamStartUptimeMs > 0L) {
            (SystemClock.uptimeMillis() - boundStreamStartUptimeMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val delayMs = (1000L - (elapsedMs % 1000L)).coerceIn(120L, 1000L)
        timerScheduled = true
        mainHandler.postDelayed(timerRunnable, delayMs)
    }

    private fun cancelClockTick() {
        if (timerScheduled) {
            timerScheduled = false
            mainHandler.removeCallbacks(timerRunnable)
        }
    }

    private fun bindExpandedBody(
        isStreaming: Boolean,
        isFatalError: Boolean,
        thinkingRaw: String,
        steps: List<BotProcessStep>,
        palette: ThemePalette,
    ) {
        val stepsHash = steps.fold(0) { acc, st ->
            31 * acc + (st.uid.hashCode() * 31 + st.title.hashCode() * 17 +
                st.status.hashCode() * 13 + st.toolKind.hashCode() * 11 +
                st.target.hashCode() * 7 + st.command.hashCode() * 5 +
                st.toolName.hashCode() * 3 +
                st.durationLabel.hashCode() + st.durationMs.hashCode() +
                st.argsSummary.hashCode() + st.outputLog.hashCode() + if (st.isWarning) 1 else 0)
        }
        val hasThinking = thinkingRaw.isNotEmpty()
        val hasSteps = steps.isNotEmpty()
        val hasContent = hasThinking || hasSteps
        val isLiveSteps = isStreaming && steps.any { resolveEffectiveStepStatus(it, parentIsStreaming = true) == "running" }
        val structSig = "$isStreaming|$isLiveSteps|$isFatalError|$hasThinking|${steps.size}|$stepsHash|${palette.isDark}|${palette.accent}|${MiloL10n.isEnglish}"
        val bodyPopulated = isExpandedBodyPopulated(
            hasThinking = hasThinking,
            thinkingBoxVisible = thinkingBox.visibility == View.VISIBLE,
            hasSteps = hasSteps,
            stepsColVisible = stepsCol.visibility == View.VISIBLE,
            stepsChildCount = stepsCol.childCount,
        )
        if (lastBodyStructSig == structSig && bodyPopulated) {
            if (lastBodyThinking != thinkingRaw) {
                lastBodyThinking = thinkingRaw
                val prepared = thinkingBodyTv.streamingInkAnimator.prepareContent(
                    tv = thinkingBodyTv,
                    content = thinkingRaw,
                    isStreaming = isStreaming,
                )
                if (prepared is android.text.Spannable) {
                    thinkingBodyTv.setText(prepared, TextView.BufferType.SPANNABLE)
                } else {
                    thinkingBodyTv.text = prepared
                }
                if (isStreaming && !thinkingScrollView.userScrolledManually) {
                    thinkingScrollView.scrollToBottomInternal()
                }
            }
            if (hasSteps && hasUnlaidOutVisibleDescendant(stepsCol)) {
                bodyHost.invalidateMeasuredContent()
            }
            return
        }
        lastBodyStructSig = structSig
        lastBodyThinking = thinkingRaw

        thinkingTitleTv.text = L("思考过程", "Thinking Process")
        thinkingTitleTv.setTextColor(palette.textMuted)
        thinkingTitleTv.visibility = if (hasThinking && hasSteps) View.VISIBLE else View.GONE
        thinkingAccentBar.background = com.nexusai.app.core.roundedBg(
            fillColor = ColorUtils.setAlphaComponent(palette.borderStrong, if (palette.isDark) 150 else 135),
            radiusPx = dpF(1f),
        )
        sectionDivider.setBackgroundColor(ColorUtils.setAlphaComponent(palette.border, 120))
        sectionDivider.visibility = if (hasThinking && hasSteps) View.VISIBLE else View.GONE

        if (hasThinking) {
            thinkingBox.visibility = View.VISIBLE
            thinkingBodyTv.setTextColor(palette.textSecondary)
            thinkingBodyTv.highlightColor = if (palette.isDark) 0x523B82F6 else 0x383B6EA5
            val shouldSelectThinking = !isStreaming
            if (thinkingBodyTv.isTextSelectable != shouldSelectThinking) {
                thinkingBodyTv.setTextIsSelectable(shouldSelectThinking)
            }
            if (!(thinkingBodyTv.hasSelection() && thinkingBodyTv.text?.toString() == thinkingRaw)) {
                if (thinkingBodyTv.text?.toString() != thinkingRaw) {
                    val prepared = thinkingBodyTv.streamingInkAnimator.prepareContent(
                        tv = thinkingBodyTv,
                        content = thinkingRaw,
                        isStreaming = isStreaming,
                    )
                    if (prepared is android.text.Spannable) {
                        thinkingBodyTv.setText(prepared, TextView.BufferType.SPANNABLE)
                    } else {
                        thinkingBodyTv.text = prepared
                    }
                }
            }
            val capDp = when {
                isStreaming && hasSteps -> 112f
                isStreaming -> 148f
                hasSteps -> 168f
                else -> 240f
            }
            thinkingScrollView.updateMaxHeightPx(dp(capDp))
            if (isStreaming && !thinkingScrollView.userScrolledManually) {
                thinkingScrollView.scrollToBottomInternal()
            }
        } else {
            thinkingBox.visibility = View.GONE
            thinkingBodyTv.streamingInkAnimator.clear()
            if (!thinkingBodyTv.text.isNullOrEmpty()) {
                thinkingBodyTv.text = ""
            }
        }

        if (!hasContent) {
            emptyWaitTv.visibility = View.GONE
        } else {
            emptyWaitTv.visibility = View.GONE
        }

        if (hasSteps) {
            stepsCol.visibility = View.VISIBLE
            populateTimelineStepsInto(
                context = context,
                stepsContainer = stepsCol,
                steps = steps,
                isLive = isLiveSteps,
                parentIsStreaming = isStreaming,
                isFatalError = isFatalError,
                palette = palette,
                liveClockViews = liveStepClockViews,
                collapseMiddleWhenSettled = true,
                onOpenFullLog = {
                    val sheetSteps = if (allStepsForSheet.isNotEmpty()) allStepsForSheet else currentSteps
                    BotSheets.showProcessLogSheet(context, sheetSteps, currentThinkingRaw.ifEmpty { null })
                },
            )
        } else {
            stepsCol.visibility = View.GONE
            stepsCol.removeAllViews()
            liveStepClockViews.clear()
        }

        val showLogLink = hasSteps || hasThinking
        logLinkTv.visibility = if (showLogLink) View.VISIBLE else View.GONE
        logLinkTv.text = L("查看完整日志", "View full log")
        logLinkTv.setPadding(if (hasSteps) dp(24f) else dp(18f), 0, dp(8f), 0)
        logLinkTv.contentDescription = L("查看完整日志", "View full log")
        logLinkTv.setTextColor(palette.textSecondary)
        val chev = AppIconDrawable(AppIcon.CHEVRON_RIGHT, palette.textSecondary, dpF(1.75f)).apply {
            setBounds(0, 0, dp(11f), dp(11f))
        }
        logLinkTv.setCompoundDrawablesRelative(null, null, chev, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val targetFraction = if (boundIsExpanded) 1f else 0f
        if (!accordionSpring.isRunning && kotlin.math.abs(animFraction - targetFraction) > 0.005f) {
            accordionSpring.snapTo(targetFraction * 1000f)
        }
        if (boundIsExpanded && bodyHost.visibility == View.VISIBLE) {
            ensureLayoutChainReachesRoot(bodyHost, forceRootSchedule = false)
        }
        if (boundIsStreaming) {
            updateMetaClockText()
            scheduleNextClockTick()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelClockTick()
        if (accordionSpring.isRunning) {
            accordionSpring.stop()
            applyAccordionFraction(if (boundIsExpanded) 1f else 0f)
        }
        thinkingScrollView.cancelPendingScroll()
        tickerHost.cancelAnimations()
        headerRow.animate().cancel()
        headerRow.alpha = 1f
    }

    /**
     * Vertical rolling ticker for single-line status summaries, with 240ms coalescing throttle
     * so rapid token/step bursts remain readable and never drop the final title.
     */
    private class TickerTitleSwitcher(context: Context) : FrameLayout(context) {

        private val slotA = createSlot()
        private val slotB = createSlot()
        private var activeSlot: ShimmerTextView = slotA
        private var boundMsgId: String? = null
        private var currentTitle: String = ""
        private var pendingTitle: String? = null
        private var lastTransitionUptimeMs: Long = 0L
        private var pendingStreaming: Boolean = false
        private var pendingExpanded: Boolean = false
        private var pendingFatal: Boolean = false
        private var pendingPalette: ThemePalette? = null

        private val handler = Handler(Looper.getMainLooper())
        private val flushPendingRunnable = Runnable {
            val next = pendingTitle ?: return@Runnable
            val pal = pendingPalette ?: return@Runnable
            pendingTitle = null
            performTransition(next, pendingStreaming, pendingExpanded, pendingFatal, pal)
        }

        init {
            clipChildren = true
            clipToPadding = true
            addView(slotA, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.START))
            addView(slotB, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.START))
            slotB.visibility = View.GONE
        }

        private fun createSlot(): ShimmerTextView = ShimmerTextView(context).apply {
            textSize = 13f
            typeface = fontMedium
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        fun bindTitle(
            msgId: String,
            title: String,
            isStreaming: Boolean,
            isExpanded: Boolean,
            isFatalError: Boolean,
            palette: ThemePalette,
        ) {
            pendingStreaming = isStreaming
            pendingExpanded = isExpanded
            pendingFatal = isFatalError
            pendingPalette = palette

            if (boundMsgId != msgId) {
                boundMsgId = msgId
                handler.removeCallbacks(flushPendingRunnable)
                pendingTitle = null
                currentTitle = title
                lastTransitionUptimeMs = SystemClock.uptimeMillis()
                snapToTitle(title, isStreaming, isExpanded, isFatalError, palette)
                return
            }

            applyShimmer(activeSlot, isStreaming, isExpanded, isFatalError, palette)

            if (title == currentTitle) {
                pendingTitle = null
                handler.removeCallbacks(flushPendingRunnable)
                return
            }

            if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow || !isShown || width <= 0) {
                handler.removeCallbacks(flushPendingRunnable)
                pendingTitle = null
                currentTitle = title
                snapToTitle(title, isStreaming, isExpanded, isFatalError, palette)
                return
            }

            val elapsed = SystemClock.uptimeMillis() - lastTransitionUptimeMs
            if (elapsed < 420L) {
                pendingTitle = title
                handler.removeCallbacks(flushPendingRunnable)
                handler.postDelayed(flushPendingRunnable, (420L - elapsed).coerceAtLeast(16L))
            } else {
                handler.removeCallbacks(flushPendingRunnable)
                pendingTitle = null
                performTransition(title, isStreaming, isExpanded, isFatalError, palette)
            }
        }

        private fun snapToTitle(
            title: String,
            isStreaming: Boolean,
            isExpanded: Boolean,
            isFatalError: Boolean,
            palette: ThemePalette,
        ) {
            slotA.animate().cancel()
            slotB.animate().cancel()
            val other = if (activeSlot === slotA) slotB else slotA
            other.visibility = View.GONE
            other.alpha = 0f
            other.translationY = 0f
            activeSlot.visibility = View.VISIBLE
            activeSlot.alpha = 1f
            activeSlot.translationY = 0f
            activeSlot.text = title
            applyShimmer(activeSlot, isStreaming, isExpanded, isFatalError, palette)
        }

        private fun performTransition(
            title: String,
            isStreaming: Boolean,
            isExpanded: Boolean,
            isFatalError: Boolean,
            palette: ThemePalette,
        ) {
            if (title == currentTitle) return
            currentTitle = title
            lastTransitionUptimeMs = SystemClock.uptimeMillis()

            val outgoing = activeSlot
            val incoming = if (activeSlot === slotA) slotB else slotA
            activeSlot = incoming

            outgoing.animate().cancel()
            incoming.animate().cancel()

            incoming.text = title
            applyShimmer(incoming, isStreaming, isExpanded, isFatalError, palette)
            incoming.visibility = View.VISIBLE
            incoming.alpha = 0f
            incoming.translationY = 0f

            // Calm pure-opacity crossfade (zero vertical bounce or visual jitter).
            outgoing.animate()
                .alpha(0f)
                .setDuration(MiloMotion.QUICK_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .setListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (activeSlot !== outgoing) {
                                outgoing.visibility = View.GONE
                                outgoing.translationY = 0f
                            }
                        }
                    },
                )
                .start()

            incoming.animate()
                .alpha(1f)
                .setDuration(MiloMotion.STANDARD_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .setListener(null)
                .start()
        }

        private fun applyShimmer(
            tv: ShimmerTextView,
            isStreaming: Boolean,
            isExpanded: Boolean,
            isFatalError: Boolean,
            palette: ThemePalette,
        ) {
            val baseColor = when {
                isFatalError -> palette.danger
                isStreaming -> ColorUtils.blendARGB(palette.textMuted, palette.textSecondary, 0.45f)
                isExpanded -> palette.textPrimary
                else -> palette.textSecondary
            }
            val highlightColor = ColorUtils.blendARGB(palette.textSecondary, palette.textPrimary, 0.72f)
            tv.setShimmerState(isStreaming && !isFatalError, baseColor, highlightColor)
        }

        fun cancelAnimations() {
            handler.removeCallbacks(flushPendingRunnable)
            pendingTitle = null
            slotA.animate().cancel()
            slotB.animate().cancel()
            slotA.translationY = 0f
            slotB.translationY = 0f
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            cancelAnimations()
        }
    }
}

/**
 * Pure cache-reuse gate for [AccordionRevealContainer.onMeasure].
 * Never skips measuring the child when [childLayoutRequested] or [hasUnsettledDescendant] is true:
 * in Android's View system, skipping `child.measure()` while `FrameLayout.onLayout()` still invokes
 * `child.layout()` clears `child`'s `PFLAG_FORCE_LAYOUT` without descending into `child.onLayout()`,
 * permanently trapping `PFLAG_FORCE_LAYOUT` on descendants (`stepsCol`/`stepsContainer`) so later
 * `removeAllViews()` + `addView()` calls have `requestLayout()` swallowed and leave newly added rows
 * unmeasured at (0,0,0,0).
 */
internal fun shouldReuseAccordionChildMeasureCache(
    hasCachedSize: Boolean,
    cachedWidthSpec: Int,
    widthMeasureSpec: Int,
    cachedTargetH: Int,
    childLayoutRequested: Boolean,
    hasUnsettledDescendant: Boolean = false,
): Boolean = hasCachedSize &&
    cachedWidthSpec == widthMeasureSpec &&
    cachedTargetH > 0 &&
    !childLayoutRequested &&
    !hasUnsettledDescendant

/**
 * Pure structural completeness gate for [ReasoningTraceCardView.bindExpandedBody].
 * Verifies every active section (thinking box AND process steps column) is populated and visible,
 * preventing an early-return skip when thinking is visible while `stepsCol` is empty or GONE.
 */
internal fun isExpandedBodyPopulated(
    hasThinking: Boolean,
    thinkingBoxVisible: Boolean,
    hasSteps: Boolean,
    stepsColVisible: Boolean,
    stepsChildCount: Int,
): Boolean {
    val hasContent = hasThinking || hasSteps
    if (!hasContent) {
        return !thinkingBoxVisible && !stepsColVisible && stepsChildCount == 0
    }
    if (hasThinking && !thinkingBoxVisible) return false
    if (hasSteps && (!stepsColVisible || stepsChildCount <= 0)) return false
    return true
}

/**
 * Pure detector for broken Android `PFLAG_FORCE_LAYOUT` ancestor chains.
 * Given `isLayoutRequested` flags walking upward from a visible leaf toward the window root,
 * any `true` followed by `false` means a dirty subtree is trapped beneath a layout-clean ancestor
 * and future `requestLayout()` calls from descendants will be swallowed before reaching `ViewRootImpl`.
 */
internal fun hasBrokenLayoutRequestChain(chainLayoutRequested: List<Boolean>): Boolean {
    var sawDirty = false
    for (requested in chainLayoutRequested) {
        if (requested) {
            sawDirty = true
        } else if (sawDirty) {
            return true
        }
    }
    return false
}

internal fun isAnyAncestorInLayout(view: View): Boolean {
    var cur: View? = view
    while (cur != null) {
        if (cur.isInLayout) return true
        if (cur is RecyclerView && cur.isComputingLayout) return true
        cur = cur.parent as? View
    }
    return false
}

/**
 * Zero-allocation check for any non-GONE view in [root]'s subtree that either still has
 * `isLayoutRequested == true` or contains newly added visible rows stuck at `(0, 0)` bounds.
 */
internal fun hasUnsettledVisibleSubtree(root: View): Boolean {
    if (root.visibility == View.GONE) return false
    if (root.isLayoutRequested) return true
    if (root is ViewGroup) {
        val parentHasBounds = root.width > 0 && root.height > 0
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) ?: continue
            if (child.visibility == View.GONE) continue
            if (child.isLayoutRequested) return true
            if (parentHasBounds && isVisibleUnlaidOutContentView(child)) return true
            if (child is ViewGroup && hasUnsettledVisibleSubtree(child)) return true
        }
    }
    return false
}

/**
 * Zero-allocation check used immediately prior to drawing: returns true when a visible
 * dynamically populated child (`ViewGroup` with children, non-empty `TextView`, or `ImageView`
 * with drawable) still sits at zero `(0, 0)` laid-out bounds inside a visible parent.
 */
internal fun hasUnlaidOutVisibleDescendant(root: View): Boolean {
    if (root.visibility != View.VISIBLE) return false
    if (isVisibleUnlaidOutContentView(root)) return true
    if (root is ViewGroup) {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) ?: continue
            if (child.visibility != View.VISIBLE) continue
            if (isVisibleUnlaidOutContentView(child)) return true
            if (child is ViewGroup && hasUnlaidOutVisibleDescendant(child)) return true
        }
    }
    return false
}

private fun isVisibleUnlaidOutContentView(view: View): Boolean {
    if (view.visibility != View.VISIBLE) return false
    if (view.width > 0 || view.height > 0) return false
    return when (view) {
        is ViewGroup -> view.childCount > 0
        is TextView -> !view.text.isNullOrEmpty()
        is ImageView -> view.drawable != null
        else -> false
    }
}

/**
 * Verifies that a visible view's `PFLAG_FORCE_LAYOUT` propagation reaches `ViewRootImpl`.
 * If an ancestor chain break is detected (e.g. a descendant is dirty while an ancestor is clean
 * after a Pass-2 layout drop or `RecyclerView` layout suppression), repairs the chain immediately
 * (or posts to the next frame if currently inside a layout pass / `RecyclerView.isComputingLayout`).
 */
internal fun ensureLayoutChainReachesRoot(view: View, forceRootSchedule: Boolean = false) {
    if (view.visibility == View.GONE) return
    if (isAnyAncestorInLayout(view)) {
        view.post {
            if (view.isAttachedToWindow && view.visibility != View.GONE) {
                ensureLayoutChainReachesRoot(view, forceRootSchedule = true)
            }
        }
        return
    }
    var cur: View? = view
    var sawDirty = view.isLayoutRequested || hasUnlaidOutVisibleDescendant(view)
    if (!view.isLayoutRequested && sawDirty) {
        view.requestLayout()
    }
    var repairedAny = false
    while (cur != null) {
        if (cur.visibility == View.GONE) return
        val parent = cur.parent ?: return
        if (parent is View) {
            if (sawDirty && !parent.isLayoutRequested) {
                parent.requestLayout()
                repairedAny = true
            }
            sawDirty = sawDirty || parent.isLayoutRequested
            cur = parent
        } else {
            if (sawDirty && (forceRootSchedule || repairedAny)) {
                parent.requestLayout()
            }
            return
        }
    }
}

/**
 * Draw-time self-healing fail-safe: if [content] inside a visible, non-zero-sized [container]
 * still holds newly added visible rows at `(0, 0)` bounds right before `dispatchDraw`, measures
 * and lays out [content] synchronously at [container]'s current width so Frame 0 never renders
 * a blank void, then invokes [onHealed] to schedule a coalesced outer layout reconciliation pass.
 */
internal fun healUnlaidOutSubtreeBeforeDraw(
    container: ViewGroup,
    content: View,
    onHealed: () -> Unit,
): Boolean {
    if (container.visibility != View.VISIBLE || content.visibility != View.VISIBLE) return false
    val contentW = (container.width - container.paddingLeft - container.paddingRight).coerceAtLeast(0)
    if (contentW <= 0 || container.height <= 0) return false
    if (!hasUnlaidOutVisibleDescendant(content)) return false
    val wSpec = View.MeasureSpec.makeMeasureSpec(contentW, View.MeasureSpec.EXACTLY)
    val hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    content.measure(wSpec, hSpec)
    content.layout(
        container.paddingLeft,
        container.paddingTop,
        container.paddingLeft + content.measuredWidth,
        container.paddingTop + content.measuredHeight,
    )
    onHealed()
    return true
}

/**
 * Smooth height-clipping container driven by [ChoreographerSpringAnimator].
 * Caches unconstrained target height across mid-flight frames at stable width when the child
 * subtree is layout-clean so 120Hz disclosure avoids redundant subtree measurements without
 * ever breaking Android's `PFLAG_FORCE_LAYOUT` propagation invariant.
 */
internal class AccordionRevealContainer(context: Context) : FrameLayout(context) {

    private var revealFraction: Float = 0f
    private var lastExpanding: Boolean = false
    private var cachedWidthSpec: Int = Int.MIN_VALUE
    private var cachedTargetW: Int = 0
    private var cachedTargetH: Int = 0
    private var hasCachedSize: Boolean = false
    private var reusedChildMeasureOnLastPass: Boolean = false
    private var layoutHealPosted: Boolean = false
    private var layoutHealForceRoot: Boolean = false
    private val maxUnfurlTravelPx: Float = dpF(6f)
    private val layoutHealRunnable = Runnable {
        val forceRoot = layoutHealForceRoot
        layoutHealPosted = false
        layoutHealForceRoot = false
        if (!isAttachedToWindow || visibility == View.GONE) return@Runnable
        hasCachedSize = false
        getChildAt(0)?.forceLayout()
        requestLayout()
        ensureLayoutChainReachesRoot(this, forceRootSchedule = forceRoot)
    }

    init {
        clipChildren = true
        clipToPadding = false
        visibility = View.GONE
    }

    private fun postLayoutChainHeal(forceRootSchedule: Boolean) {
        if (forceRootSchedule) {
            layoutHealForceRoot = true
        }
        if (layoutHealPosted) return
        layoutHealPosted = true
        post(layoutHealRunnable)
    }

    fun invalidateMeasuredContent() {
        hasCachedSize = false
        reusedChildMeasureOnLastPass = false
        getChildAt(0)?.forceLayout()
        if (visibility != View.GONE) {
            if (isAnyAncestorInLayout(this)) {
                postLayoutChainHeal(forceRootSchedule = true)
            } else {
                requestLayout()
                ensureLayoutChainReachesRoot(this, forceRootSchedule = false)
            }
        }
    }

    fun setRevealFraction(fraction: Float, expanding: Boolean = true) {
        val clamped = fraction.coerceIn(0f, 1f)
        val child = getChildAt(0)
        val expectedAlpha = MiloMotion.accordionContentAlpha(clamped, expanding = expanding)
        val expectedTranslationY = MiloMotion.accordionContentTranslationY(clamped, maxTravelPx = maxUnfurlTravelPx)
        if (clamped == revealFraction &&
            expanding == lastExpanding &&
            ((clamped <= 0.0005f) == (visibility == View.GONE)) &&
            (child == null || (child.alpha == expectedAlpha && child.translationY == expectedTranslationY && (clamped <= 0.0005f || child.visibility == View.VISIBLE)))
        ) {
            return
        }
        val wasCollapsed = revealFraction <= 0.0005f
        revealFraction = clamped
        lastExpanding = expanding
        if (clamped <= 0.0005f) {
            visibility = View.GONE
            child?.alpha = 0f
            child?.translationY = 0f
            hasCachedSize = false
            reusedChildMeasureOnLastPass = false
        } else {
            if (wasCollapsed) {
                hasCachedSize = false
                reusedChildMeasureOnLastPass = false
            }
            if (visibility != View.VISIBLE) {
                visibility = View.VISIBLE
            }
            if (child != null && child.visibility != View.VISIBLE) {
                child.visibility = View.VISIBLE
            }
            child?.alpha = expectedAlpha
            child?.translationY = expectedTranslationY
        }
        if (clamped > 0.0005f && isAnyAncestorInLayout(this)) {
            postLayoutChainHeal(forceRootSchedule = true)
        } else {
            requestLayout()
            if (clamped > 0.0005f) {
                ensureLayoutChainReachesRoot(this, forceRootSchedule = false)
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val child = getChildAt(0)
        if (child == null || visibility == View.GONE || revealFraction <= 0.0005f) {
            reusedChildMeasureOnLastPass = false
            setMeasuredDimension(
                resolveSize(0, widthMeasureSpec),
                resolveSize(0, heightMeasureSpec),
            )
            return
        }
        if (revealFraction >= 0.9995f) {
            reusedChildMeasureOnLastPass = false
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            cachedWidthSpec = widthMeasureSpec
            cachedTargetW = child.measuredWidth
            cachedTargetH = child.measuredHeight
            hasCachedSize = true
            return
        }
        val targetW: Int
        val targetH: Int
        val hasUnsettledDescendant = hasUnsettledVisibleSubtree(child)
        if (shouldReuseAccordionChildMeasureCache(
                hasCachedSize = hasCachedSize,
                cachedWidthSpec = cachedWidthSpec,
                widthMeasureSpec = widthMeasureSpec,
                cachedTargetH = cachedTargetH,
                childLayoutRequested = child.isLayoutRequested,
                hasUnsettledDescendant = hasUnsettledDescendant,
            )
        ) {
            reusedChildMeasureOnLastPass = true
            targetW = cachedTargetW
            targetH = cachedTargetH
        } else {
            reusedChildMeasureOnLastPass = false
            val wSize = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
            val wMode = MeasureSpec.getMode(widthMeasureSpec)
            val childWSpec = MeasureSpec.makeMeasureSpec(wSize, wMode)
            val childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            child.measure(childWSpec, childHSpec)
            targetW = child.measuredWidth
            targetH = child.measuredHeight
            cachedWidthSpec = widthMeasureSpec
            cachedTargetW = targetW
            cachedTargetH = targetH
            hasCachedSize = true
        }
        val clippedH = (targetH * revealFraction).roundToInt().coerceIn(0, targetH)
        setMeasuredDimension(
            resolveSize(targetW, widthMeasureSpec),
            resolveSize(clippedH, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val child = getChildAt(0)
        if (child == null || visibility == View.GONE || revealFraction <= 0.0005f) {
            return
        }
        if (reusedChildMeasureOnLastPass &&
            !child.isLayoutRequested &&
            !hasUnsettledVisibleSubtree(child) &&
            child.width == child.measuredWidth &&
            child.height == child.measuredHeight &&
            child.left == paddingLeft &&
            child.top == paddingTop &&
            child.width > 0 &&
            child.height > 0
        ) {
            return
        }
        reusedChildMeasureOnLastPass = false
        super.onLayout(changed, left, top, right, bottom)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val child = getChildAt(0)
        if (child != null && visibility == View.VISIBLE && revealFraction > 0.0005f) {
            healUnlaidOutSubtreeBeforeDraw(this, child) {
                hasCachedSize = false
                reusedChildMeasureOnLastPass = false
                postLayoutChainHeal(forceRootSchedule = true)
            }
        }
        super.dispatchDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (layoutHealPosted) {
            removeCallbacks(layoutHealRunnable)
            layoutHealPosted = false
            layoutHealForceRoot = false
        }
    }
}

/**
 * Capped-height internal ScrollView for live reasoning text so streaming thought tokens
 * can auto-scroll inside the reasoning card without pulling the outer chat viewport downward.
 */
internal class CappedThinkingScrollView(
    context: Context,
    private var maxHeightPx: Int,
) : ScrollView(context) {

    var userScrolledManually: Boolean = false
        private set

    private var lastTouchY: Float = 0f
    private var pendingAutoScroll: Boolean = false
    private val autoScrollRunnable = Runnable {
        pendingAutoScroll = false
        if (!isAttachedToWindow || userScrolledManually) return@Runnable
        val child = getChildAt(0) ?: return@Runnable
        val targetY = (child.bottom + paddingBottom - height).coerceAtLeast(0)
        if (targetY > scrollY) {
            scrollTo(0, targetY)
        }
    }

    fun updateMaxHeightPx(nextPx: Int) {
        if (maxHeightPx != nextPx) {
            maxHeightPx = nextPx
            requestLayout()
        }
    }

    fun resetManualScroll() {
        userScrolledManually = false
    }

    fun scrollToBottomInternal() {
        if (userScrolledManually || pendingAutoScroll) return
        pendingAutoScroll = true
        post(autoScrollRunnable)
    }

    fun cancelPendingScroll() {
        if (pendingAutoScroll) {
            pendingAutoScroll = false
            removeCallbacks(autoScrollRunnable)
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

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchY = ev.y
                if (canScrollVertically(-1) || canScrollVertically(1)) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = lastTouchY - ev.y
                lastTouchY = ev.y
                val canConsume = (dy > 0f && canScrollVertically(1)) || (dy < 0f && canScrollVertically(-1))
                parent?.requestDisallowInterceptTouchEvent(canConsume)
                if (dy < -2f && canScrollVertically(-1)) {
                    userScrolledManually = true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchY = ev.y
                if (canScrollVertically(-1) || canScrollVertically(1)) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = lastTouchY - ev.y
                lastTouchY = ev.y
                val canConsume = (dy > 0f && canScrollVertically(1)) || (dy < 0f && canScrollVertically(-1))
                parent?.requestDisallowInterceptTouchEvent(canConsume)
                if (dy < -2f && canScrollVertically(-1)) {
                    userScrolledManually = true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onTouchEvent(ev)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        val child = getChildAt(0) ?: return
        val distFromBottom = (child.bottom + paddingBottom - height - t).coerceAtLeast(0)
        if (t < oldt && distFromBottom > dp(16f)) {
            userScrolledManually = true
        } else if (distFromBottom <= dp(12f)) {
            userScrolledManually = false
        }
    }

    override fun requestChildRectangleOnScreen(
        child: View,
        rectangle: Rect,
        immediate: Boolean,
    ): Boolean {
        // Never propagate internal thought scrolling to the outer chat RecyclerView.
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelPendingScroll()
    }
}
