package com.nexusai.app.ui.chat

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.text.LineBreaker
import android.os.Build
import android.os.SystemClock
import android.text.Editable
import android.text.Layout
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.content.res.ColorStateList
import com.nexusai.app.model.AttachmentUploadStatus
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.AttachmentMediaPreview
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.ComposerMiddleTriggerHost
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.core.EmptyChatGreeting
import com.nexusai.app.core.GreetingTimeSlot
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.installComposerPressFeedback
import com.nexusai.app.core.setMiloLongClickListener
import com.nexusai.app.core.L
import com.nexusai.app.core.LiquidGlassFrameLayout
import com.nexusai.app.core.LiquidGlassLinearLayout
import com.nexusai.app.core.LiveStreamingStatusRow
import com.nexusai.app.core.MiloEmptyGreetingCatalog
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.ModelTriggerCapsuleLayout
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.ThemePalette
import com.nexusai.app.core.TurnHapticOrchestrator
import com.nexusai.app.core.TurnHapticSnapshot
import com.nexusai.app.core.applyLiquidGlass
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applyReadableBodyStyle
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.buildSmoothEdgeFadeStops
import com.nexusai.app.core.buildTopAtmosphericGradientStops
import com.nexusai.app.core.circleBg
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontBold
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.core.smootherStep01
import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotQueuedPrompt
import com.nexusai.app.model.ChatFontScale
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ChatSubPage
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.ComposerMediaAction
import com.nexusai.app.model.MidTurnSendMode
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.model.SlashCommandId
import com.nexusai.app.model.SlashCommandOutcome
import com.nexusai.app.model.bubbleNeedsContrastOutline
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.bot.BotSheets
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.BorderlessDockMath
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

internal data class TraceHeaderPresentation(
    val title: String,
    val rightMeta: String,
    val isFatalError: Boolean,
    val hasStepWarning: Boolean,
)

internal fun resolveEffectiveProcessExpanded(
    isStreaming: Boolean,
    displayedText: String,
    thinkingRaw: String,
    steps: List<BotProcessStep>,
    manuallyExpanded: Boolean,
    manuallyCollapsedLive: Boolean,
): Boolean {
    val hasThinking = thinkingRaw.isNotBlank()
    val hasSteps = steps.isNotEmpty()
    if (!hasThinking && !hasSteps) return false
    if (manuallyCollapsedLive && !manuallyExpanded) return false
    // Always collapsed by default (even while actively reasoning or running tools);
    // expand strictly on explicit user tap.
    return manuallyExpanded
}

internal fun computeTraceHeaderPresentation(
    isStreaming: Boolean,
    msgText: String,
    thinkingRaw: String,
    steps: List<BotProcessStep>,
    isExpanded: Boolean = false,
): TraceHeaderPresentation {
    val trimmedText = msgText.trim()
    val hasStepWarning = steps.any { it.isWarning }
    val isFatalError = !isStreaming && hasStepWarning && (
        trimmedText.isEmpty() ||
            trimmedText.startsWith("执行失败：") ||
            trimmedText.startsWith("执行异常：") ||
            trimmedText.startsWith("直连调用失败：") ||
            trimmedText.startsWith("子代理输出异常：")
        )
    val traceTitle = if (isStreaming) {
        val explicitRunningSteps = steps.filter {
            it.status.trim().lowercase() in setOf("running", "in_progress", "pending", "active")
        }
        when {
            explicitRunningSteps.size > 1 -> summarizeToolGroup(steps, parentIsStreaming = true)
            explicitRunningSteps.size == 1 -> formatStreamingStepSummary(explicitRunningSteps.last())
            steps.isNotEmpty() -> formatStreamingStepSummary(steps.last())
            thinkingRaw.isNotEmpty() -> {
                if (isExpanded) {
                    L("思考中", "Thinking")
                } else {
                    val snippet = extractLatestThinkingSnippet(thinkingRaw)
                    if (snippet.isNotEmpty()) L("思考 · $snippet", "Thinking · $snippet") else L("思考中", "Thinking")
                }
            }
            else -> L("思考中", "Thinking")
        }
    } else {
        val stepSummary = if (steps.isNotEmpty()) {
            summarizeToolGroup(
                steps = steps,
                parentIsStreaming = false,
                maxBuckets = if (thinkingRaw.isNotEmpty()) 2 else 3,
            )
        } else {
            ""
        }
        when {
            steps.size > 1 && steps.all(::isSuccessfulRead) -> stepSummary
            thinkingRaw.isNotEmpty() && stepSummary.isNotEmpty() -> "${L("已思考", "Thought")} · $stepSummary"
            thinkingRaw.isNotEmpty() -> L("已思考", "Thought")
            stepSummary.isNotEmpty() -> stepSummary
            else -> L("执行过程", "Trace")
        }
    }
    val rightMeta = when {
        isStreaming -> if (steps.isNotEmpty()) L("第 ${steps.size} 步", "Step ${steps.size}") else ""
        isFatalError -> L("失败", "Failed")
        steps.isNotEmpty() -> {
            val totalMs = steps.sumOf { it.durationMs.coerceAtLeast(0L) }
            if (totalMs > 0L) {
                formatDurationMsCompact(totalMs)
            } else {
                val lastDur = steps.last().durationLabel.trim()
                val lowerDur = lastDur.lowercase()
                if (lastDur.isEmpty() ||
                    lastDur == "失败" ||
                    lastDur == "异常" ||
                    lastDur == "未就绪" ||
                    lastDur == "运行中" ||
                    lastDur == "执行中" ||
                    lastDur == "已完成" ||
                    lastDur == "完成" ||
                    lastDur == "已拦截" ||
                    lastDur == "已拒绝" ||
                    lowerDur == "failed" ||
                    lowerDur == "error" ||
                    lowerDur == "running" ||
                    lowerDur == "completed" ||
                    lowerDur == "done" ||
                    lowerDur == "blocked" ||
                    lowerDur == "rejected" ||
                    lowerDur.startsWith("exit ")
                ) {
                    ""
                } else {
                    MiloL10n.localize(lastDur)
                }
            }
        }
        else -> ""
    }
    return TraceHeaderPresentation(
        title = traceTitle,
        rightMeta = rightMeta,
        isFatalError = isFatalError,
        hasStepWarning = hasStepWarning,
    )
}

internal fun isAssistantErrorText(msgText: String): Boolean {
    val trimmed = msgText.trim()
    if (trimmed.isEmpty()) return false
    return trimmed.startsWith("执行失败：") ||
        trimmed.startsWith("执行异常：") ||
        trimmed.startsWith("直连调用失败：") ||
        trimmed.startsWith("直连失败：") ||
        trimmed.startsWith("直连 API 请求失败：") ||
        trimmed.startsWith("Direct API request failed:") ||
        trimmed.startsWith("子代理输出异常：") ||
        trimmed.startsWith("⚠️ ")
}

internal fun isAssistantInterruptedText(msgText: String): Boolean {
    val trimmed = msgText.trim()
    return trimmed == "_（已停止生成）_" || trimmed == "_（已中断生成）_" ||
        trimmed == "_(Generation stopped)_" || trimmed == "_(Interrupted)_"
}

internal fun stableStepHapticKey(step: BotProcessStep): String {
    val uid = step.uid.trim()
    if (uid.isNotEmpty()) return uid
    return "${step.title.trim()}|${step.command.trim()}"
}

internal fun buildSessionTurnHapticSnapshot(msg: ChatMessage, isRunning: Boolean): TurnHapticSnapshot {
    val thinkingRaw = msg.thinkingText?.trim().orEmpty()
    val steps = filterDisplayProcessSteps(msg.processSteps)
    val textTrimmed = msg.text.trim()
    val isErr = isAssistantErrorText(textTrimmed)
    val isInterrupted = isAssistantInterruptedText(textTrimmed)
    val hasFatalStepError = textTrimmed.isEmpty() && thinkingRaw.isEmpty() &&
        steps.isNotEmpty() && steps.all { it.isWarning }
    val nonWarningStepKeys = steps.filterNot { it.isWarning }.map { stableStepHapticKey(it) }
    val pendingInterventions = buildList {
        val ap = msg.approvalCard
        if (ap != null && ap.decision == ApprovalDecision.PENDING) {
            add("ap:${ap.id}")
        }
    }
    return TurnHapticSnapshot(
        turnId = msg.id,
        isRunning = isRunning,
        thinkingText = thinkingRaw,
        nonWarningStepKeys = nonWarningStepKeys,
        hasFatalStepError = hasFatalStepError,
        answerText = textTrimmed,
        isErrorText = isErr,
        isInterruptedText = isInterrupted,
        pendingInterventionKeys = pendingInterventions,
    )
}

internal fun shouldTriggerModelAcceptedHaptic(msg: ChatMessage): Boolean {
    if (msg.isUser) return false
    val snap = buildSessionTurnHapticSnapshot(msg, isRunning = true)
    if (snap.isErrorText || snap.hasFatalStepError || snap.isInterruptedText) return false
    return snap.thinkingText.isNotEmpty() ||
        snap.nonWarningStepKeys.isNotEmpty() ||
        snap.answerText.isNotEmpty()
}

/**
 * Tab 1: Dual-mode workspace (Root standalone chat with sidebar trigger & dock clearance, OR
 * pushed multi-level stack for 项目 / 定时任务 / 项目会话列表 / 项目内对话 with 120Hz parallax transitions).
 */
class SessionTabView(
    context: Context,
    private val isPushedWorkspace: Boolean = false,
    private val onOpenDrawer: () -> Unit = {},
    private val onNavigateBack: () -> Unit = {},
    private val onRequestComposerMedia: ((ComposerMediaAction, (List<ComposerAttachment>) -> Unit) -> Unit)? = null,
) : FrameLayout(context) {

    private var morphFraction = 0f
    private var openingStartMorph = 0f
    private var isOpeningFlight = false
    private var isModelSheetOpen = false
    private var isPlusSheetOpen = false
    private var manualExpanded = false
    private var fallbackAnimator: ValueAnimator? = null
    private val hardwareImeFallbackRunnable = Runnable {
        if (isAttachedToWindow && composerInput.hasFocus() &&
            !lastImeAnimating && lastImeFraction == 0f && morphFraction < 0.99f
        ) {
            animateFallbackMorph(1f)
        }
    }
    private val stagedAttachments = mutableListOf<ComposerAttachment>()
    private var unsubscribeUploadState: (() -> Unit)? = null
    private var unsubscribeTurnPhase: (() -> Unit)? = null
    private var lastAttachmentsContextKey: String? = null
    private var suppressDraftSync: Boolean = false
    private var lastBoundChatSessionId: String? = null
    private var lastBoundMessageCount: Int = -1
    private var lastBoundMessageSeq: Int = -1
    private var lastBoundRenderRevision: Long = -1L
    private var lastBoundIsRunning: Boolean = false
    private var lastBoundReadOnly: Boolean = false
    private var lastBoundIsDark: Boolean? = null
    private var lastBoundIsEnglish: Boolean = MiloL10n.isEnglish
    private var lastBoundFontScale: ChatFontScale = AppStore.chatFontScale
    private var lastBoundCodeWordWrap: Boolean = AppStore.codeWordWrap
    private var lastBoundUserBubbleColor: Int? = null
    private var lastBoundAccentColor: Int? = null
    private var lastBoundQueuedCount: Int = 0
    private var lastQueuedPromptsSig: String = ""
    private var lastBoundMidTurnMode: MidTurnSendMode = AppStore.midTurnSendMode
    private var lastScrollBtnDark: Boolean? = null
    private var lastTopChromeDark: Boolean? = null
    private var lastNewChatGlassKey: String? = null
    private var lastMoreGlassKey: String? = null
    private var lastChipsSig: ComposerChipsSig? = null
    private var lastAppliedHintText: String? = null
    private var lastAppliedModelTriggerKey: String? = null
    private var lastPlusIconKey: String? = null
    private var lastVoiceIconKey: String? = null
    private var lastComposerColorSig: Long = Long.MIN_VALUE
    private var lastContextRingUpdateMs: Long = 0L
    private var userDetachedFromBottomDuringStream: Boolean = false
    private var pendingPinBottomOnPreDraw: Boolean = false
    private var pendingPinAnchoredToTurn: Boolean = false
    private var isPinPreDrawListenerAttached: Boolean = false
    private var forceBottomOnNextBind: Boolean = false
    private var lastConsumedEntryScrollSeq: Int = -1
    private var entryBottomLatchDeadlineMs: Long = 0L
    private var pinPreDrawSkipCount: Int = 0
    private var streamingPacerMsgId: String? = null
    private var streamingDisplayedLen: Int = 0
    private var lastPacerFrameNs: Long = 0L
    private var isPacerFrameScheduled: Boolean = false
    private val expandedProcessMsgIds = mutableSetOf<String>()
    private val collapsedLiveProcessMsgIds = mutableSetOf<String>()
    private val expandedToolGroupKeys = mutableSetOf<String>()
    private val collapsedLiveToolGroupKeys = mutableSetOf<String>()
    private val streamStartUptimeByMsgId = mutableMapOf<String, Long>()
    private val animatedEntryMsgIds = mutableSetOf<String>()
    private var hasSeededTurnHaptics: Boolean = false
    private val turnHapticOrchestrator = TurnHapticOrchestrator(
        clockMs = { SystemClock.uptimeMillis() },
        scheduleDelayed = { delayMs, block ->
            val r = Runnable { block() }
            postDelayed(r, delayMs)
            val cancel: () -> Unit = { removeCallbacks(r) }
            cancel
        },
        canEmit = {
            val activeHere = if (isPushedWorkspace) AppStore.isPushedSubPageActive else !AppStore.isPushedSubPageActive
            isAttachedToWindow && isShown && hasWindowFocus() && activeHere
        },
        onEmit = { cue ->
            HapticsEngine.playTurnCue(recyclerView, cue)
        },
    )
    private var currentEmptyGreeting: EmptyChatGreeting? = null
    private var lastEmptyGreetingSeq: Int = -1
    private var emptyGreetingEntryAlpha: Float = 1f
    private var emptyGreetingSpaceAlpha: Float = 1f
    private var emptyGreetingEntryOffsetY: Float = 0f
    private var emptyGreetingSpaceOffsetY: Float = 0f
    private var emptyGreetingAnimator: ValueAnimator? = null

    private data class ComposerChipsSig(
        val isPlanMode: Boolean,
        val isMultiAgent: Boolean,
        val attachments: List<ComposerAttachment>,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
    )

    private fun computeTurnAnchorDecoratedTopPx(): Int? {
        val sess = targetChatSession()
        val msgs = sess.messages
        if (msgs.isEmpty()) return null
        val asstIdx = msgs.indexOfLast { !it.isUser }
        if (asstIdx < 0) return null
        val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return null
        val userIdx = if (asstIdx > 0 && msgs[asstIdx - 1].isUser) asstIdx - 1 else -1
        val viewportH = (recyclerView.height - recyclerView.paddingTop - recyclerView.paddingBottom).coerceAtLeast(1)
        val userView = if (userIdx >= 0) lm.findViewByPosition(userIdx) else null
        if (userView != null && lm.getDecoratedMeasuredHeight(userView) <= (viewportH * 0.45f).roundToInt()) {
            return lm.getDecoratedTop(userView)
        }
        val asstView = lm.findViewByPosition(asstIdx)
        return if (asstView != null) lm.getDecoratedTop(asstView) else null
    }

    private var sendStageUserMsgId: String? = null
    private var sendStageSpacerPx: Int = 0
    private var needsSendStageGlide: Boolean = false
    private var sendStageGlideScheduled: Boolean = false
    private var sendStageGlideStartNs: Long = 0L
    private var sendStageGlideTotalDy: Int = 0
    private var sendStageGlideAppliedDy: Int = 0
    private val sendStageGlideCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            sendStageGlideScheduled = false
            if (!isAttachedToWindow || isFrozenForExit || userDetachedFromBottomDuringStream || sendStageUserMsgId == null) {
                return
            }
            if (sendStageGlideStartNs == 0L) {
                sendStageGlideStartNs = frameTimeNanos
            }
            val elapsedMs = (frameTimeNanos - sendStageGlideStartNs) / 1_000_000f
            val rawT = (elapsedMs / 320f).coerceIn(0f, 1f)
            val inv = 1f - rawT
            val eased = 1f - inv * inv * inv
            val targetApplied = kotlin.math.round(sendStageGlideTotalDy * eased).toInt()
            val stepDy = targetApplied - sendStageGlideAppliedDy
            if (stepDy != 0) {
                recyclerView.scrollBy(0, stepDy)
                sendStageGlideAppliedDy = targetApplied
            }
            syncTopScrimScrollAlpha()
            updateScrollToBottomBtnVisibility()
            if (rawT < 1f && sendStageGlideAppliedDy != sendStageGlideTotalDy) {
                scheduleSendStageGlideFrame()
            } else {
                sendStageGlideStartNs = 0L
                sendStageGlideTotalDy = 0
                sendStageGlideAppliedDy = 0
            }
        }
    }

    private fun scheduleSendStageGlideFrame() {
        if (sendStageGlideScheduled || !isAttachedToWindow) return
        sendStageGlideScheduled = true
        Choreographer.getInstance().postFrameCallback(sendStageGlideCallback)
    }

    private fun stopSendStageGlide() {
        if (sendStageGlideScheduled) {
            sendStageGlideScheduled = false
            Choreographer.getInstance().removeFrameCallback(sendStageGlideCallback)
        }
        sendStageGlideStartNs = 0L
        sendStageGlideTotalDy = 0
        sendStageGlideAppliedDy = 0
    }

    private fun armChatSendStage(userMessageId: String?) {
        if (userMessageId.isNullOrEmpty()) return
        stopSendStageGlide()
        sendStageUserMsgId = userMessageId
        needsSendStageGlide = true
        userDetachedFromBottomDuringStream = false
        cancelBottomPinLatch()
        recyclerView.post {
            if (isAttachedToWindow && !isFrozenForExit && sendStageUserMsgId == userMessageId) {
                syncChatSendStage(allowGlide = true)
            }
        }
    }

    private var postLayoutSendStagePending: Boolean = false
    private var postLayoutScrollBtnPending: Boolean = false
    private var postLayoutChatUiSyncScheduled: Boolean = false
    private val postLayoutChatUiSyncRunnable = Runnable {
        val runSendStage = postLayoutSendStagePending
        val runScrollBtn = postLayoutScrollBtnPending
        postLayoutSendStagePending = false
        postLayoutScrollBtnPending = false
        postLayoutChatUiSyncScheduled = false
        if (!isAttachedToWindow || isFrozenForExit) return@Runnable
        if (runSendStage && sendStageUserMsgId != null && !userDetachedFromBottomDuringStream) {
            syncChatSendStage(allowGlide = needsSendStageGlide)
        }
        if (runScrollBtn) {
            updateScrollToBottomBtnVisibility()
        }
    }

    private fun schedulePostLayoutChatUiSync(syncSendStage: Boolean = false, syncScrollBtn: Boolean = false) {
        if (syncSendStage) postLayoutSendStagePending = true
        if (syncScrollBtn) postLayoutScrollBtnPending = true
        if (postLayoutChatUiSyncScheduled) return
        postLayoutChatUiSyncScheduled = true
        recyclerView.post(postLayoutChatUiSyncRunnable)
    }

    private fun invalidateSendStageDecorationsSafely() {
        if (recyclerView.isInLayout || recyclerView.isComputingLayout) {
            recyclerView.post {
                if (isAttachedToWindow && !isFrozenForExit) {
                    recyclerView.invalidateItemDecorations()
                }
            }
        } else {
            recyclerView.invalidateItemDecorations()
        }
    }

    private fun clearChatSendStage() {
        stopSendStageGlide()
        sendStageUserMsgId = null
        needsSendStageGlide = false
        if (sendStageSpacerPx != 0) {
            sendStageSpacerPx = 0
            invalidateSendStageDecorationsSafely()
        }
    }

    private fun syncChatSendStage(allowGlide: Boolean) {
        val stageId = sendStageUserMsgId ?: return
        if (recyclerView.visibility != View.VISIBLE || recyclerView.height <= 0) return
        val userIdx = messagesAdapter.indexOfMessage(stageId)
        if (userIdx < 0) {
            clearChatSendStage()
            return
        }
        val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
        val topAnchorLimit = recyclerView.paddingTop + dp(12f)
        val usableH = (recyclerView.height - topAnchorLimit - recyclerView.paddingBottom).coerceAtLeast(0)
        if (usableH <= 0) return

        val userView = lm.findViewByPosition(userIdx)
        if (userView == null) {
            val provisionalSpacer = (usableH - dp(72f)).coerceAtLeast(0)
            if (sendStageSpacerPx != provisionalSpacer) {
                sendStageSpacerPx = provisionalSpacer
                invalidateSendStageDecorationsSafely()
            }
            if (allowGlide && needsSendStageGlide) {
                lm.scrollToPositionWithOffset(userIdx, dp(12f))
                recyclerView.post {
                    if (isAttachedToWindow && sendStageUserMsgId == stageId) {
                        syncChatSendStage(allowGlide = true)
                    }
                }
            }
            return
        }

        val userH = lm.getDecoratedMeasuredHeight(userView)
        val lastIdx = messagesAdapter.itemCount - 1
        val lastView = lm.findViewByPosition(lastIdx)
        val activeTurnH = if (lastView != null) {
            val rawBottom = lm.getDecoratedBottom(lastView) - sendStageSpacerPx
            (rawBottom - lm.getDecoratedTop(userView)).coerceAtLeast(userH)
        } else {
            // Tail already extends past the viewport bottom -> zero trailing spacer needed
            usableH + 1
        }
        val nextSpacer = ChatScrollMath.computeSendStageSpacerPx(
            usableViewportHeightPx = usableH,
            activeTurnHeightPx = activeTurnH,
            userBubbleHeightPx = userH,
            longPromptContextPeekPx = dp(96f),
        )
        val spacerChanged = kotlin.math.abs(nextSpacer - sendStageSpacerPx) > 1
        if (spacerChanged) {
            sendStageSpacerPx = nextSpacer
            invalidateSendStageDecorationsSafely()
        }

        if (allowGlide && needsSendStageGlide && !userDetachedFromBottomDuringStream) {
            if (spacerChanged) {
                // Let RecyclerView commit the new trailing decoration offset on this layout pass,
                // then glide smoothly at 120Hz without hitting an early clamp.
                recyclerView.post {
                    if (isAttachedToWindow && sendStageUserMsgId == stageId && needsSendStageGlide) {
                        syncChatSendStage(allowGlide = true)
                    }
                }
                return
            }
            needsSendStageGlide = false
            val targetDecoratedTop = ChatScrollMath.computeSendStageTargetDecoratedTopPx(
                userBubbleHeightPx = userH,
                topAnchorLimitPx = topAnchorLimit,
                usableViewportHeightPx = usableH,
                longPromptContextPeekPx = dp(96f),
            )
            val deltaY = lm.getDecoratedTop(userView) - targetDecoratedTop
            if (deltaY > 1) {
                if (!ValueAnimator.areAnimatorsEnabled()) {
                    recyclerView.scrollBy(0, deltaY)
                } else {
                    stopSendStageGlide()
                    DisplayRefreshRateHelper.applyHighFrameRate(recyclerView)
                    sendStageGlideTotalDy = deltaY
                    sendStageGlideAppliedDy = 0
                    sendStageGlideStartNs = 0L
                    scheduleSendStageGlideFrame()
                }
            }
        }
    }

    fun prepareForFreshEntry() {
        clearChatSendStage()
        forceBottomOnNextBind = true
        userDetachedFromBottomDuringStream = false
        entryBottomLatchDeadlineMs = SystemClock.uptimeMillis() + 550L
    }

    private fun isEntryBottomLatchActive(): Boolean =
        entryBottomLatchDeadlineMs > 0L &&
            SystemClock.uptimeMillis() <= entryBottomLatchDeadlineMs &&
            !userDetachedFromBottomDuringStream &&
            !isInChatSearchOpen

    private fun cancelBottomPinLatch() {
        pendingPinBottomOnPreDraw = false
        pendingPinAnchoredToTurn = false
        entryBottomLatchDeadlineMs = 0L
        pinPreDrawSkipCount = 0
        detachPinPreDrawListener()
    }

    private val pinBottomPreDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (!pendingPinBottomOnPreDraw) {
            pinPreDrawSkipCount = 0
            detachPinPreDrawListener()
            return@OnPreDrawListener true
        }
        if (userDetachedFromBottomDuringStream || isInChatSearchOpen || messagesAdapter.itemCount <= 0) {
            cancelBottomPinLatch()
            return@OnPreDrawListener true
        }
        if (recyclerView.visibility != View.VISIBLE || !recyclerView.isShown || recyclerView.width <= 0 || recyclerView.height <= 0) {
            // Keep armed until the pushed/switched chat stage becomes visible and laid out.
            return@OnPreDrawListener true
        }
        if (pendingPinAnchoredToTurn) {
            pendingPinBottomOnPreDraw = false
            pendingPinAnchoredToTurn = false
            pinPreDrawSkipCount = 0
            detachPinPreDrawListener()
            if (recyclerView.layoutManager?.isSmoothScrolling != true) {
                val rem = computeDistanceFromBottomPx()
                val scrollDy = ChatScrollMath.computeAnchoredStreamFollowDeltaPx(
                    distanceFromBottomPx = rem,
                    anchorDecoratedTopPx = computeTurnAnchorDecoratedTopPx(),
                    topAnchorLimitPx = recyclerView.paddingTop + dp(12f),
                )
                if (scrollDy > 0) {
                    recyclerView.scrollBy(0, scrollDy)
                }
            }
            updateScrollToBottomBtnVisibility()
            return@OnPreDrawListener true
        }
        when (ChatScrollMath.snapToBottomImmediate(recyclerView, messagesAdapter.itemCount, dp(72f))) {
            ChatScrollMath.BottomSnapResult.NOT_READY -> true
            ChatScrollMath.BottomSnapResult.REQUESTED_LAYOUT -> {
                if (pinPreDrawSkipCount < 2) {
                    pinPreDrawSkipCount += 1
                    false
                } else {
                    pendingPinBottomOnPreDraw = false
                    pendingPinAnchoredToTurn = false
                    pinPreDrawSkipCount = 0
                    detachPinPreDrawListener()
                    updateScrollToBottomBtnVisibility()
                    true
                }
            }
            ChatScrollMath.BottomSnapResult.SETTLED_AT_BOTTOM -> {
                pendingPinBottomOnPreDraw = false
                pendingPinAnchoredToTurn = false
                pinPreDrawSkipCount = 0
                detachPinPreDrawListener()
                updateScrollToBottomBtnVisibility()
                true
            }
        }
    }

    private val streamPacerCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            isPacerFrameScheduled = false
            if (!isAttachedToWindow || isFrozenForExit) return
            val pacerId = streamingPacerMsgId ?: return
            val sess = targetChatSession()
            val streamingMsg = sess.messages.firstOrNull { it.id == pacerId }
            if (streamingMsg == null || !sess.isRunning) {
                stopStreamPacer()
                return
            }
            val targetLen = streamingMsg.text.length
            if (streamingDisplayedLen >= targetLen) {
                return
            }
            // Pace phrase-wave layout commits at ~32ms (while StreamingInkTextAnimator paints
            // 0% -> 100% opacity at full 120Hz via pixel-only invalidate()!).
            val elapsedMs = if (lastPacerFrameNs > 0L) {
                (frameTimeNanos - lastPacerFrameNs) / 1_000_000f
            } else {
                32f
            }
            if (lastPacerFrameNs > 0L && elapsedMs < 28f && (targetLen - streamingDisplayedLen) < 64) {
                scheduleStreamPacerFrame(resetClock = false)
                return
            }
            val dtMs = elapsedMs.coerceIn(16f, 64f)
            lastPacerFrameNs = frameTimeNanos
            streamingDisplayedLen = ChatScrollMath.computeNextStreamCursor(
                currentLen = streamingDisplayedLen,
                targetText = streamingMsg.text,
                dtMs = dtMs,
            )
            val shownText = if (streamingDisplayedLen >= targetLen) {
                streamingMsg.text
            } else {
                streamingMsg.text.substring(0, streamingDisplayedLen)
            }
            val pos = messagesAdapter.indexOfMessage(pacerId)
            val holder = if (pos >= 0) {
                recyclerView.findViewHolderForAdapterPosition(pos) as? ChatMessagesAdapter.MsgHolder
            } else {
                null
            }
            if (holder != null) {
                holder.updateStreamingMarkdownInPlace(
                    rawText = shownText,
                    codeSnippet = streamingMsg.codeSnippet,
                    codeLanguage = streamingMsg.codeLanguage,
                    highlightQuery = if (pacerId == highlightMessageId) inChatSearchInput.text?.toString() else null,
                )
                if (!userDetachedFromBottomDuringStream && !isInChatSearchOpen) {
                    if (sendStageUserMsgId != null) {
                        syncChatSendStage(allowGlide = false)
                        updateScrollToBottomBtnVisibility()
                    } else {
                        requestSameFramePinToBottom(anchoredToTurn = true)
                    }
                } else {
                    updateScrollToBottomBtnVisibility()
                }
            } else {
                streamingDisplayedLen = targetLen
            }
            if (streamingDisplayedLen < targetLen) {
                scheduleStreamPacerFrame(resetClock = false)
            }
        }
    }

    private fun scheduleStreamPacerFrame(resetClock: Boolean = true) {
        if (isPacerFrameScheduled || !isAttachedToWindow) return
        isPacerFrameScheduled = true
        if (resetClock) {
            lastPacerFrameNs = 0L
        }
        Choreographer.getInstance().postFrameCallback(streamPacerCallback)
    }

    private fun stopStreamPacer() {
        if (isPacerFrameScheduled) {
            isPacerFrameScheduled = false
            Choreographer.getInstance().removeFrameCallback(streamPacerCallback)
        }
        streamingPacerMsgId = null
        streamingDisplayedLen = 0
        lastPacerFrameNs = 0L
    }

    private fun requestSameFramePinToBottom(anchoredToTurn: Boolean = false) {
        if (userDetachedFromBottomDuringStream || isInChatSearchOpen || messagesAdapter.itemCount <= 0) {
            return
        }
        if (anchoredToTurn) {
            // Once turn-anchored streaming starts, disarm any residual 550ms cold-entry bottom latch
            // so RecyclerView layout passes cannot override anchored follow back to a full bottom snap.
            entryBottomLatchDeadlineMs = 0L
        }
        pendingPinAnchoredToTurn = if (pendingPinBottomOnPreDraw) {
            pendingPinAnchoredToTurn && anchoredToTurn
        } else {
            anchoredToTurn
        }
        pendingPinBottomOnPreDraw = true
        pinPreDrawSkipCount = 0
        if (!isPinPreDrawListenerAttached && recyclerView.viewTreeObserver.isAlive) {
            recyclerView.viewTreeObserver.addOnPreDrawListener(pinBottomPreDrawListener)
            isPinPreDrawListenerAttached = true
        }
        recyclerView.invalidate()
    }

    private fun detachPinPreDrawListener() {
        if (isPinPreDrawListenerAttached) {
            isPinPreDrawListenerAttached = false
            if (recyclerView.viewTreeObserver.isAlive) {
                recyclerView.viewTreeObserver.removeOnPreDrawListener(pinBottomPreDrawListener)
            }
        }
    }

    private var lastImeBottom = 0
    private var lastNavBottom = 0
    private var lastUpperIme = 0
    private var lastImeFraction = 0f
    private var lastImeAnimating = false
    private var isListPaddedForOpenIme = false
    private var isListPaddedForExpandedRest = false
    private var activeLiftScale = 0f
    private var hasFlightLiftScale = false
    private var wasPinnedAtImeOpen = false
    private data class InChatSearchHit(
        val messageIndex: Int,
        val messageId: String,
        val occurrenceInMessage: Int,
    )

    private var isInChatSearchOpen = false
    private var searchMatchHits: List<InChatSearchHit> = emptyList()
    private var currentMatchCursor = 0
    private var highlightMessageId: String? = null
    private var lastRenderedSessionId: String? = null
    private var topSafeInsetPx = 0

    // 120Hz C++20 spring parallax push/pop transition state across all 4 ChatSubPages
    private var currentNavDepth = 1f
    private var isPredictiveBackActive = false
    private var navLayersActive = false
    private var hasRenderedOnce = false
    private var prevSubPage: ChatSubPage = ChatSubPage.CHAT
    private var prevSettingsRoute: SettingsRoute = SettingsRoute.ROOT
    private var prevViewingProjectId: String? = null
    private var prevSessionProjectId: String? = null
    private var prevSessionIdForNav: String? = null
    private var transitionUnderView: View? = null
    private var transitionOverView: View? = null
    private var settledTargetPage: ChatSubPage = ChatSubPage.CHAT
    private var underShowsComposer: Boolean = true
    private var overShowsComposer: Boolean = true
    private val navSpring = ChoreographerSpringAnimator(
        stiffness = 460f,
        dampingRatio = 0.98f,
        onUpdate = { pos -> applyNavDepth((pos / 1000f).coerceIn(0f, 1f)) },
        onSettle = {
            val settledPop = currentNavDepth < 0.5f
            releaseNavLayers()
            applyNavSettled(settledTargetPage)
            if (settledPop && settledTargetPage == ChatSubPage.SETTINGS) {
                viewForSettingsRoute(AppStore.settingsRoute).clearLatchedSelection()
            }
            isNavPopTransition = false
        },
    )

    private var isNavPopTransition: Boolean = false

    var isFrozenForExit: Boolean = false

    val isComposerExpanded: Boolean
        get() = lastImeFraction > 0.05f ||
            isInChatSearchOpen ||
            composerSubagentsTrackView.isExpanded ||
            slashPaletteCard.visibility == View.VISIBLE ||
            (manualExpanded && composerInput.text.isNullOrEmpty() && !hasComposerExtras()) ||
            (isPushedWorkspace && AppStore.chatSubPage == ChatSubPage.PROJECTS_HUB && projectsHubView.hasDismissibleSearch())

    val isPredictiveBackInProgress: Boolean
        get() = isPredictiveBackActive

    private fun activeConfigSessionId(): String? =
        if (isPushedWorkspace && AppStore.viewingProjectId != null) null else targetChatSession().id

    private fun activePlanMode(): Boolean =
        AppStore.currentSessionModelConfig(activeConfigSessionId()).planMode

    private fun activeMultiAgentMode(): Boolean =
        AppStore.currentSessionModelConfig(activeConfigSessionId()).multiAgentMode

    private fun hasComposerExtras(): Boolean =
        stagedAttachments.isNotEmpty() || activePlanMode() || activeMultiAgentMode()

    private fun targetChatSession(): ChatSession {
        if (isPushedWorkspace) return AppStore.activeSession()
        val cur = AppStore.activeSession()
        if (cur.isArchived && cur.id == AppStore.explicitlyViewingArchivedSessionId &&
            cur.projectId == null && cur.parentSessionId == null
        ) {
            return cur
        }
        return AppStore.rootStandaloneSession()
    }

    private val mainFrame = FrameLayout(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }

    private val messageContainer = FrameLayout(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        clipChildren = false
    }

    private val navDimScrimView = View(context).apply {
        setBackgroundColor(0xFF000000.toInt())
        alpha = 0f
        visibility = View.GONE
        isClickable = false
        isFocusable = false
    }

    private val chatEdgeShadowView = LeftEdgeShadowView(context).apply {
        visibility = View.GONE
        isClickable = false
        isFocusable = false
    }

    private val chatStageContainer = FrameLayout(context)

    private val recyclerView = RecyclerView(context).apply {
        itemAnimator = null
        layoutManager = LinearLayoutManager(context)
        clipToPadding = false
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        DisplayRefreshRateHelper.applyHighFrameRate(this)
        addItemDecoration(
            object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(
                    outRect: Rect,
                    view: View,
                    parent: RecyclerView,
                    state: RecyclerView.State,
                ) {
                    val pos = parent.getChildAdapterPosition(view)
                    if (sendStageSpacerPx > 0 && pos >= 0 && pos == state.itemCount - 1) {
                        outRect.bottom = sendStageSpacerPx
                    }
                }
            },
        )
    }

    // Serene empty canvas with time-aware poetic greeting; tapping dismisses keyboard
    private val emptyBackdropView = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }
    private val emptyGreetingContainer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(32f), dp(12f), dp(32f), dp(12f))
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val emptyGreetingQuoteView = TextView(context).apply {
        gravity = Gravity.CENTER
        typeface = fontMedium
        includeFontPadding = false
        maxWidth = dp(328f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val topScrimView = TopFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
    }
    private val bottomScrimView = BottomFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
        maxAlpha = 1f
    }

    // Floating Liquid Glass Top Chrome: [ (= / ←)   Centered Title   (Right Action) ]
    private val floatingTopBar = FrameLayout(context).apply {
        setPadding(dp(14f), dp(8f), dp(14f), dp(6f))
        clipChildren = false
        clipToPadding = false
    }

    private val drawerTriggerBtn = LiquidGlassFrameLayout(context)
    private val drawerIcon = ImageView(context)

    private val headerTitleView = TextView(context).apply {
        textSize = 17f
        typeface = fontSemibold
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private val topRightActionsRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val newChatBtn = LiquidGlassFrameLayout(context)
    private val newChatIcon = ImageView(context)
    private val sessionMoreBtn = LiquidGlassFrameLayout(context)
    private val sessionMoreIcon = ImageView(context)

    private val inChatSearchBar = LiquidGlassLinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12f), 0, dp(8f), 0)
        visibility = View.GONE
    }
    private val inChatSearchIcon = ImageView(context)
    private val inChatSearchInput = EditText(context).apply {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            isAutoHandwritingEnabled = false
        }
        hint = L("在聊天中查找…", "Find in chat…")
        textSize = 13.5f
        typeface = fontRegular
        background = null
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setPadding(0, 0, 0, 0)
    }
    private val inChatSearchCountView = TextView(context).apply {
        textSize = 11.5f
        typeface = fontMedium
        fontFeatureSettings = "tnum"
    }
    private val inChatPrevBtn = TextView(context).apply {
        text = "↑"
        contentDescription = L("上一处匹配", "Previous match")
        textSize = 14f
        typeface = fontMedium
        minWidth = dp(36f)
        minHeight = dp(36f)
        gravity = Gravity.CENTER
        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
    }
    private val inChatNextBtn = TextView(context).apply {
        text = "↓"
        contentDescription = L("下一处匹配", "Next match")
        textSize = 14f
        typeface = fontMedium
        minWidth = dp(36f)
        minHeight = dp(36f)
        gravity = Gravity.CENTER
        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
    }
    private val inChatCloseBtn = ImageView(context).apply {
        contentDescription = L("关闭查找", "Close find")
        setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
    }

    // Bottom Zero-Layout-Pass GPU Morph Composer (ChatGPT-calibrated 48dp collapsed pill & 18dp side margins)
    private val composerWrapper = FrameLayout(context).apply {
        setPadding(
            dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP),
            dp(BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP),
            dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP),
            dp(BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP),
        )
        clipChildren = false
        clipToPadding = false
    }

    private val composerCard = ComposerMorphCard(context)

    private val composerChipsRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val composerChipsScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        visibility = View.GONE
        addView(
            composerChipsRow,
            FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
    }

    private val slashPaletteList = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val slashPaletteScroll = MaxHeightScrollView(context, dp(216f)).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(
            slashPaletteList,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }
    private val slashPaletteCard = FrameLayout(context).apply {
        setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
        visibility = View.GONE
        isClickable = true
        isFocusable = false
        addView(
            slashPaletteScroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        applySoftShadow(this, 14f)
    }

    private val archivedReadOnlyIcon = ImageView(context)
    private val archivedReadOnlyLabel = TextView(context).apply {
        textSize = 13.5f
        typeface = fontMedium
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val archivedRestoreBtn = TextView(context).apply {
        textSize = 13f
        typeface = fontSemibold
        gravity = Gravity.CENTER
        minHeight = dp(44f)
        minWidth = dp(84f)
        setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
        isClickable = true
        isFocusable = true
    }
    private val archivedReadOnlyCard = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(52f)
        setPadding(dp(14f), dp(6f), dp(10f), dp(6f))
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        addView(
            archivedReadOnlyIcon,
            LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(8f) },
        )
        addView(
            archivedReadOnlyLabel,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10f) },
        )
        addView(
            archivedRestoreBtn,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        applySoftShadow(this, 8f)
    }

    private var isQueuedPromptsExpanded = false
    private var lastQueuedSessionId: String? = null
    private val queuedPromptsList = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val queuedPromptsCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        addView(
            queuedPromptsList,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        applySoftShadow(this, 10f)
    }

    private val dictation = ComposerDictation()
    private val isVoiceListening get() = dictation.listening
    private val speechController by lazy { com.nexusai.app.core.MiloSpeechController(context) }

    private var lastKnownTrackVisible = false
    private val composerSubagentsTrackView = ComposerSubagentsTrackView(
        context = context,
        onSelectSession = { sessionId ->
            collapseComposer()
            AppStore.selectSession(sessionId)
        },
        onDetachSubagent = { subagent ->
            if (AppStore.detachSubagent(subagent.id)) {
                MiloToast.show(
                    context,
                    L("已分离「${subagent.title}」为独立会话", "Detached \"${subagent.title}\" as standalone chat"),
                )
            }
        },
        onArchiveSubagent = { subagent ->
            if (AppStore.archiveSubagent(subagent.id)) {
                MiloToast.show(
                    context,
                    L("已归档「${subagent.title}」", "Archived \"${subagent.title}\""),
                )
            }
        },
        onArchiveFinished = {
            val count = AppStore.archiveFinishedSubagents(targetChatSession().id)
            if (count > 0) {
                MiloToast.show(
                    context,
                    L(
                        "已归档 $count 个已完成的 subagent",
                        "Archived $count finished subagent${if (count == 1) "" else "s"}",
                    ),
                )
            }
        },
    )

    private val composerInput = EditText(context).apply {
        imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            isAutoHandwritingEnabled = false
        }
        hint = L("询问 Milo", "Ask Milo")
        textSize = 15.5f
        typeface = fontRegular
        background = null
        minHeight = dp(BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP)
        maxLines = 5
        gravity = Gravity.TOP or Gravity.START
        setPadding(dp(16f), dp(13f), dp(16f), dp(46f))
    }

    private val bottomActionRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4f), 0, dp(2f), 0)
        isClickable = false
        isFocusable = false
    }

    private val plusBtn = FrameLayout(context)
    private val plusIcon = ImageView(context)

    private val inlineModelTrigger = ModelTriggerCapsuleLayout(context).apply {
        visibility = View.INVISIBLE
        alpha = 0f
        isClickable = false
    }

    private val inlineContextTrigger = FrameLayout(context).apply {
        visibility = View.INVISIBLE
        alpha = 0f
        isClickable = false
    }
    private val contextRingView = ContextRingView(context)
    private val composerMiddleHost = ComposerMiddleTriggerHost(context).apply {
        trailingView = inlineContextTrigger
    }

    private val micBtn = FrameLayout(context)
    private val micIcon = ImageView(context)

    private val midTurnAltBtn = TextView(context).apply {
        minimumWidth = dp(44f)
        isSingleLine = true
        textSize = 12f
        typeface = fontMedium
        gravity = Gravity.CENTER
        setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
        visibility = View.GONE
    }
    private val runningStopBtn = FrameLayout(context).apply {
        visibility = View.GONE
        contentDescription = L("停止生成", "Stop generating")
    }
    private val runningStopIcon = ImageView(context)

    private val actionCircleBtn = FrameLayout(context)
    private val actionCircleIcon = ImageView(context)

    private val scrollToBottomBtn = LiquidGlassFrameLayout(context).apply {
        visibility = View.GONE
        alpha = 0f
        contentDescription = L("回到底部", "Scroll to bottom")
    }
    private val scrollToBottomIcon = ImageView(context)

    private val messagesAdapter = ChatMessagesAdapter()
    private val projectsHubView = ProjectsHubView(context).apply {
        visibility = View.GONE
    }
    private val scheduledTasksView = ScheduledTasksView(context).apply {
        visibility = View.GONE
    }
    private val settingsEvenView = SettingsView(context).apply {
        visibility = View.GONE
    }
    private val settingsOddView = SettingsView(context).apply {
        visibility = View.GONE
    }

    private fun viewForSettingsRoute(route: SettingsRoute): SettingsView =
        if (route.depth % 2 == 0) settingsEvenView else settingsOddView
    private val projectOverviewView = ProjectOverviewView(
        context = context,
        onCollapseComposer = { collapseComposer() },
    ).apply {
        visibility = View.GONE
    }

    init {
        drawerTriggerBtn.addView(drawerIcon, LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
        drawerTriggerBtn.setOnClickListener {
            collapseComposer()
            if (isPushedWorkspace) {
                onNavigateBack()
            } else {
                onOpenDrawer()
            }
        }

        headerTitleView.setOnClickListener {
            if (isPushedWorkspace &&
                (AppStore.chatSubPage == ChatSubPage.CHAT ||
                    (AppStore.chatSubPage == ChatSubPage.SETTINGS && AppStore.settingsRoute.parent != null))
            ) {
                collapseComposer()
                onNavigateBack()
            }
        }

        newChatBtn.addView(newChatIcon, LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
        newChatBtn.setOnClickListener { btn ->
            collapseComposer()
            if (!isPushedWorkspace) {
                AppStore.openOrReuseBlankStandaloneSession()
                return@setOnClickListener
            }
            when (AppStore.chatSubPage) {
                ChatSubPage.PROJECTS_HUB -> {
                    MonochromeDialog.showCreateProject(context) { name, desc ->
                        val proj = AppStore.createProject(name = name, subtitle = desc, fromProjectsHub = true)
                        MiloToast.show(context, L("已创建项目「${proj.name}」", "Created project \"${proj.name}\""))
                    }
                }
                ChatSubPage.SCHEDULED_TASKS -> {
                    MonochromeDialog.showScheduledTaskEditor(context) { title, prompt, cadence, timeLabel, targetSessionId ->
                        val task = AppStore.createScheduledTask(title, prompt, cadence, timeLabel, targetSessionId)
                        MiloToast.show(context, L("已创建定时任务「${task.title}」", "Created scheduled task \"${task.title}\""))
                    }
                }
                ChatSubPage.PROJECT_OVERVIEW -> {
                    val viewingProj = AppStore.viewingProjectId?.let { id ->
                        AppStore.projects.firstOrNull { p -> p.id == id }
                    }
                    if (viewingProj != null) {
                        ProjectOptionsSheet.show(context, btn, viewingProj)
                    }
                }
                ChatSubPage.CHAT -> {
                    val curProjId = targetChatSession().projectId
                    if (curProjId != null) {
                        AppStore.openOrReuseBlankProjectSession(curProjId)
                    }
                }
                ChatSubPage.SETTINGS -> {
                    if (AppStore.settingsRoute == SettingsRoute.SUBSCRIPTIONS && !AppStore.isRefreshingHostModels) {
                        com.nexusai.app.ui.components.MiloToast.show(context, L("正在刷新提供商与用量…", "Refreshing providers & usage…"))
                        AppStore.refreshHostSubscriptionsAsync { ok, activeCount ->
                            post {
                                val msg = if (ok) {
                                    L("已刷新 $activeCount 个已启用通道", "Refreshed $activeCount enabled provider(s)")
                                } else {
                                    L("未能连接宿主机，当前显示本地缓存", "Unable to reach host; showing cached state")
                                }
                                com.nexusai.app.ui.components.MiloToast.show(context, msg)
                            }
                        }
                    }
                }
            }
        }

        sessionMoreBtn.addView(sessionMoreIcon, LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
        sessionMoreBtn.setOnClickListener { btn ->
            collapseComposer()
            SessionContextMenu.showForActiveConversation(
                context = context,
                anchorBtn = btn,
                session = targetChatSession(),
                onStartInChatSearch = { openInChatSearch() },
            )
        }

        topRightActionsRow.addView(newChatBtn, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        topRightActionsRow.addView(
            sessionMoreBtn,
            LinearLayout.LayoutParams(dp(40f), dp(40f)).apply {
                marginStart = dp(6f)
            },
        )

        floatingTopBar.addView(
            drawerTriggerBtn,
            LayoutParams(dp(40f), dp(40f), Gravity.START or Gravity.CENTER_VERTICAL),
        )
        floatingTopBar.addView(
            headerTitleView,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(40f), Gravity.CENTER).apply {
                marginStart = dp(58f)
                marginEnd = dp(58f)
            },
        )
        floatingTopBar.addView(
            topRightActionsRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL),
        )

        inChatSearchBar.addView(
            inChatSearchIcon,
            LinearLayout.LayoutParams(dp(15f), dp(15f)).apply { marginEnd = dp(8f) },
        )
        inChatSearchBar.addView(
            inChatSearchInput,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        inChatSearchBar.addView(
            inChatSearchCountView,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6f)
                marginEnd = dp(4f)
            },
        )
        inChatSearchBar.addView(inChatPrevBtn)
        inChatSearchBar.addView(inChatNextBtn)
        inChatSearchBar.addView(inChatCloseBtn, LinearLayout.LayoutParams(dp(36f), dp(36f)))

        inChatSearchInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    updateInChatSearchMatches()
                }
            },
        )
        inChatSearchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                if (searchMatchHits.isNotEmpty()) {
                    jumpToCurrentMatch()
                }
                true
            } else {
                false
            }
        }
        inChatPrevBtn.setOnClickListener {
            stepInChatSearch(-1)
        }
        inChatNextBtn.setOnClickListener {
            stepInChatSearch(1)
        }
        inChatCloseBtn.setOnClickListener {
            closeInChatSearch()
        }

        recyclerView.adapter = messagesAdapter
        recyclerView.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val dist = computeDistanceFromBottomPx()
                    val isUserScroll = rv.scrollState == RecyclerView.SCROLL_STATE_DRAGGING ||
                        rv.scrollState == RecyclerView.SCROLL_STATE_SETTLING
                    val nextDetached = ChatScrollMath.resolveUserDetachedOnScroll(
                        currentlyDetached = userDetachedFromBottomDuringStream,
                        dy = dy,
                        isUserGestureOrFling = isUserScroll,
                        distanceFromBottomPx = dist,
                        reattachThresholdPx = dp(16f),
                    )
                    if (nextDetached) {
                        cancelBottomPinLatch()
                    }
                    userDetachedFromBottomDuringStream = nextDetached
                    syncTopScrimScrollAlpha()
                    updateScrollToBottomBtnVisibility()
                }

                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        stopSendStageGlide()
                        cancelBottomPinLatch()
                        composerSubagentsTrackView.collapseIfExpanded()
                        if (lastImeFraction > 0.05f ||
                            (manualExpanded && composerInput.text.isNullOrEmpty() && !hasComposerExtras())
                        ) {
                            collapseComposer()
                        }
                    }
                }
            },
        )
        recyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (sendStageUserMsgId != null && !userDetachedFromBottomDuringStream) {
                schedulePostLayoutChatUiSync(syncSendStage = true, syncScrollBtn = true)
            } else {
                if (!pendingPinBottomOnPreDraw && isEntryBottomLatchActive() && messagesAdapter.itemCount > 0 && recyclerView.canScrollVertically(1)) {
                    requestSameFramePinToBottom(anchoredToTurn = false)
                }
                schedulePostLayoutChatUiSync(syncScrollBtn = true)
            }
            syncTopScrimScrollAlpha()
            syncFloatingComposerOverlays()
        }

        emptyGreetingContainer.addView(
            emptyGreetingQuoteView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        emptyBackdropView.addView(
            emptyGreetingContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        emptyBackdropView.setOnClickListener {
            composerSubagentsTrackView.collapseIfExpanded()
            if (lastImeFraction > 0.05f ||
                (manualExpanded && composerInput.text.isNullOrEmpty() && !hasComposerExtras())
            ) {
                collapseComposer()
            } else if (composerInput.hasFocus()) {
                composerInput.clearFocus()
            }
        }

        chatStageContainer.addView(recyclerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        chatStageContainer.addView(emptyBackdropView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        messageContainer.addView(projectsHubView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        messageContainer.addView(scheduledTasksView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        messageContainer.addView(settingsEvenView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        messageContainer.addView(settingsOddView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        messageContainer.addView(projectOverviewView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        messageContainer.addView(navDimScrimView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        messageContainer.addView(chatEdgeShadowView, LayoutParams(dp(16f), LayoutParams.MATCH_PARENT))
        messageContainer.addView(chatStageContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        composerCard.onMeasured = {
            applyMorphProgress(morphFraction)
            syncFloatingComposerOverlays()
            if (!lastImeAnimating && isListPaddedForOpenIme) {
                val atBottom = !recyclerView.canScrollVertically(1)
                updateListPadding()
                if (atBottom && !userDetachedFromBottomDuringStream && messagesAdapter.itemCount > 0) {
                    requestSameFramePinToBottom()
                }
            } else if (!lastImeAnimating && lastImeFraction == 0f && isListPaddedForExpandedRest) {
                updateListPadding()
            }
        }
        composerInput.setOnFocusChangeListener { _, hasFocus ->
            removeCallbacks(hardwareImeFallbackRunnable)
            if (hasFocus) {
                if (!lastImeAnimating && lastImeFraction == 0f && morphFraction < 0.5f) {
                    postDelayed(hardwareImeFallbackRunnable, 150L)
                }
                updateSlashCommandPalette()
            }
        }
        composerInput.setOnClickListener {
            removeCallbacks(hardwareImeFallbackRunnable)
            if (!lastImeAnimating && lastImeFraction == 0f && morphFraction < 0.5f) {
                postDelayed(hardwareImeFallbackRunnable, 150L)
            }
            updateSlashCommandPalette()
        }
        composerInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (!suppressDraftSync) {
                        cancelComposerDictation()
                        val viewingProjId = if (isPushedWorkspace) AppStore.viewingProjectId else null
                        AppStore.updateComposerDraftText(
                            sessionId = activeConfigSessionId(),
                            viewingProjId = viewingProjId,
                            text = s?.toString().orEmpty(),
                        )
                    }
                    updateActionButtonVisual()
                    updateContextWindowVisual()
                    updateSlashCommandPalette()
                    if (!suppressDraftSync && !s.isNullOrEmpty() && morphFraction < 0.99f && !lastImeAnimating) {
                        animateFallbackMorph(1f)
                    }
                }
            },
        )

        plusBtn.addView(plusIcon, LayoutParams(dp(18.5f), dp(18.5f), Gravity.CENTER))
        plusBtn.setOnClickListener { btn ->
            if (!lastImeAnimating && morphFraction < 0.5f) {
                manualExpanded = true
                animateFallbackMorph(1f)
            }
            var awaitingMedia = false
            isPlusSheetOpen = true
            updateScrollToBottomBtnVisibility()
            val targetId = activeConfigSessionId()
            ComposerPlusSheet.show(
                context = context,
                anchorView = btn,
                targetSessionId = targetId,
                onDismiss = {
                    if (!awaitingMedia) {
                        isPlusSheetOpen = false
                        updateScrollToBottomBtnVisibility()
                        if (!lastImeAnimating && lastImeFraction == 0f &&
                            composerInput.text.isNullOrEmpty() && !hasComposerExtras()
                        ) {
                            manualExpanded = false
                            animateFallbackMorph(0f)
                        }
                    }
                },
                onMediaAction = { action ->
                    val requester = onRequestComposerMedia ?: run {
                        isPlusSheetOpen = false
                        updateScrollToBottomBtnVisibility()
                        return@show
                    }
                    awaitingMedia = true
                    requester(action) { picked ->
                        awaitingMedia = false
                        isPlusSheetOpen = false
                        updateScrollToBottomBtnVisibility()
                        if (picked.isNotEmpty()) {
                            stagedAttachments.addAll(picked)
                            picked.forEach { AppStore.startAttachmentPreUpload(it) }
                            persistCurrentStagedAttachments()
                            applyComposerTheme()
                            if (!lastImeAnimating && morphFraction < 0.5f) {
                                manualExpanded = true
                                animateFallbackMorph(1f)
                            }
                        } else if (!lastImeAnimating && lastImeFraction == 0f &&
                            composerInput.text.isNullOrEmpty() && !hasComposerExtras()
                        ) {
                            manualExpanded = false
                            animateFallbackMorph(0f)
                        }
                    }
                },
                onPlanModeToggled = { enabled ->
                    isPlusSheetOpen = false
                    updateScrollToBottomBtnVisibility()
                    applyComposerTheme()
                    if (enabled && !lastImeAnimating && morphFraction < 0.5f) {
                        manualExpanded = true
                        animateFallbackMorph(1f)
                    } else if (!enabled && !lastImeAnimating && lastImeFraction == 0f &&
                        composerInput.text.isNullOrEmpty() && !hasComposerExtras()
                    ) {
                        manualExpanded = false
                        animateFallbackMorph(0f)
                    }
                },
                onMultiAgentToggled = { enabled ->
                    isPlusSheetOpen = false
                    updateScrollToBottomBtnVisibility()
                    applyComposerTheme()
                    if (enabled && !lastImeAnimating && morphFraction < 0.5f) {
                        manualExpanded = true
                        animateFallbackMorph(1f)
                    } else if (!enabled && !lastImeAnimating && lastImeFraction == 0f &&
                        composerInput.text.isNullOrEmpty() && !hasComposerExtras()
                    ) {
                        manualExpanded = false
                        animateFallbackMorph(0f)
                    }
                },
            )
        }

        inlineModelTrigger.setOnClickListener { trigger ->
            isModelSheetOpen = true
            updateScrollToBottomBtnVisibility()
            val targetId = activeConfigSessionId()
            ModelSelectorSheet.show(context, trigger, targetSessionId = targetId) {
                isModelSheetOpen = false
                updateScrollToBottomBtnVisibility()
                if (!lastImeAnimating && lastImeFraction == 0f &&
                    composerInput.text.isNullOrEmpty() && !hasComposerExtras()
                ) {
                    manualExpanded = false
                    animateFallbackMorph(0f)
                }
            }
        }

        inlineContextTrigger.addView(
            contextRingView,
            LayoutParams(dp(18f), dp(18f), Gravity.CENTER),
        )
        inlineContextTrigger.setOnClickListener { trigger ->
            isModelSheetOpen = true
            updateScrollToBottomBtnVisibility()
            ContextWindowSheet.show(
                context = context,
                anchorView = trigger,
                draftText = composerInput.text?.toString().orEmpty(),
                targetSessionId = activeConfigSessionId(),
                stagedAttachmentCount = stagedAttachments.size,
            ) {
                isModelSheetOpen = false
                updateScrollToBottomBtnVisibility()
                if (!lastImeAnimating && lastImeFraction == 0f &&
                    composerInput.text.isNullOrEmpty() && !hasComposerExtras()
                ) {
                    manualExpanded = false
                    animateFallbackMorph(0f)
                }
            }
        }

        fun toggleVoiceDictation() {
            if (isVoiceListening) {
                dictation.stop()
                speechController.stopListening()
                applyVoiceVisualState()
                return
            }
            val token = dictation.request()
            val sessionId = activeConfigSessionId()
            val projectId = if (isPushedWorkspace) AppStore.viewingProjectId else null
            com.nexusai.app.MainActivity.ensurePermission(context, android.Manifest.permission.RECORD_AUDIO) { granted ->
                if (!granted) {
                    if (dictation.finish(token)) MiloToast.show(context, L("需要麦克风权限才能使用语音输入", "Microphone permission required for voice input"))
                    return@ensurePermission
                }
                if (!dictation.begin(token)) return@ensurePermission
                val base = composerInput.text?.toString().orEmpty()
                fun acceptTranscript(text: String) {
                    if (text.isBlank()) return
                    val combined = if (base.isBlank()) text else "$base $text"
                    suppressDraftSync = true
                    try {
                        composerInput.setText(combined)
                        composerInput.setSelection(combined.length)
                    } finally {
                        suppressDraftSync = false
                    }
                    AppStore.updateComposerDraftText(sessionId, projectId, combined)
                }
                if (!lastImeAnimating && morphFraction < 0.99f) {
                    manualExpanded = true
                    animateFallbackMorph(1f)
                }
                applyVoiceVisualState()
                MiloToast.show(context, L("请说话，再次点击结束", "Speak now, tap again to finish"))
                speechController.startListening(
                    onPartial = { partial ->
                        if (dictation.acceptsPartial(token)) acceptTranscript(partial)
                    },
                    onFinal = { finalText ->
                        if (dictation.finish(token)) {
                            acceptTranscript(finalText)
                            applyVoiceVisualState()
                        }
                    },
                    onError = { err ->
                        if (dictation.finish(token)) {
                            applyVoiceVisualState()
                            MiloToast.show(context, MiloL10n.localize(err))
                        }
                    },
                )
            }
        }

        micBtn.addView(micIcon, LayoutParams(dp(18.5f), dp(18.5f), Gravity.CENTER))
        micBtn.setOnClickListener { toggleVoiceDictation() }

        plusBtn.installComposerPressFeedback()
        micBtn.installComposerPressFeedback()
        inlineModelTrigger.installComposerPressFeedback()
        inlineContextTrigger.installComposerPressFeedback()
        actionCircleBtn.installComposerPressFeedback()
        runningStopBtn.installComposerPressFeedback()
        midTurnAltBtn.installComposerPressFeedback()
        actionCircleBtn.addView(actionCircleIcon, LayoutParams(dp(17f), dp(17f), Gravity.CENTER))
        runningStopBtn.addView(runningStopIcon, LayoutParams(dp(21f), dp(21f), Gravity.CENTER))

        fun submitComposerWithBehavior(triggerView: View, explicitBehavior: String?) {
            cancelComposerDictation()
            val text = composerInput.text?.toString().orEmpty()
            val attachmentsToSend = AppStore.resolveStagedAttachments(stagedAttachments)
            if (explicitBehavior == null && attachmentsToSend.isEmpty() && text.trimStart().startsWith("/")) {
                if (executeComposerSlashCommand(triggerView, text)) {
                    return
                }
            }
            if (text.isBlank() && attachmentsToSend.isEmpty()) return
            if (AppStore.hasFailedAttachments(attachmentsToSend)) {
                MiloToast.show(
                    context,
                    L("有附件上传失败，请点击重试或移除后再发送", "Some attachments failed to upload; retry or remove them first"),
                )
                return
            }
            if (AppStore.hasUploadingAttachments(attachmentsToSend)) {
                MiloToast.show(
                    context,
                    L("附件正在上传中，请等待上传完成后再发送", "Attachments are uploading; wait until complete"),
                )
                return
            }
            val viewingProjId = if (isPushedWorkspace) AppStore.viewingProjectId else null
            val currentTargetSess = targetChatSession()
            if (viewingProjId == null && (currentTargetSess.isLocked || currentTargetSess.isArchived)) {
                HapticsEngine.destructiveWarning(triggerView)
                MiloToast.show(
                    context,
                    if (currentTargetSess.isArchived) {
                        L("会话已归档，请先恢复后再发送", "Chat is archived; restore it before sending")
                    } else {
                        L("会话已锁定，请先解锁后再发送", "Chat is locked; unlock it before sending")
                    },
                )
                return
            }
            val wasRunning = viewingProjId == null && AppStore.isSessionOrChildRunning(currentTargetSess)
            val resolvedBehavior = explicitBehavior ?: "auto"
            val cfgSessionId = activeConfigSessionId()
            if (viewingProjId != null) {
                val created = AppStore.startNewChatInProject(viewingProjId, text, attachmentsToSend)
                if (created == null) {
                    val toastMsg = AppStore.consumeLastToastMessage()?.takeIf { it.isNotBlank() }
                        ?: L("未连接电脑，未发送，已保留内容和附件", "Not connected; draft and attachments preserved")
                    HapticsEngine.destructiveWarning(triggerView)
                    MiloToast.show(context, toastMsg)
                    return
                }
                suppressDraftSync = true
                composerInput.setText("")
                suppressDraftSync = false
                stagedAttachments.clear()
                AppStore.updateComposerDraftText(cfgSessionId, viewingProjId, "")
                AppStore.updateComposerAttachments(cfgSessionId, viewingProjId, emptyList())
                rebuildComposerChips()
                updateActionButtonVisual()
                userDetachedFromBottomDuringStream = false
                HapticsEngine.messageSendPulse(triggerView)
                collapseComposer()
                val startedSess = targetChatSession()
                if (startedSess.isRunning) {
                    startedSess.messages.lastOrNull { !it.isUser }?.id?.let { aid ->
                        turnHapticOrchestrator.trackTurn(aid, preConnected = AppStore.hasRecentModelConnected(aid))
                    }
                }
            } else {
                if (!isPushedWorkspace) {
                    val root = AppStore.rootStandaloneSession()
                    if (AppStore.activeSessionId != root.id) {
                        AppStore.selectSession(root.id)
                    }
                }
                val prevLastAsstId = targetChatSession().messages.lastOrNull { !it.isUser }?.id
                val sent = AppStore.sendChatMessage(text, attachmentsToSend, behavior = resolvedBehavior)
                if (!sent) {
                    val toastMsg = AppStore.consumeLastToastMessage()?.takeIf { it.isNotBlank() }
                        ?: L("未连接电脑，未发送，已保留内容和附件", "Not connected; draft and attachments preserved")
                    HapticsEngine.destructiveWarning(triggerView)
                    MiloToast.show(context, toastMsg)
                    return
                }
                suppressDraftSync = true
                composerInput.setText("")
                suppressDraftSync = false
                stagedAttachments.clear()
                AppStore.updateComposerDraftText(cfgSessionId, viewingProjId, "")
                AppStore.updateComposerAttachments(cfgSessionId, viewingProjId, emptyList())
                rebuildComposerChips()
                updateActionButtonVisual()
                userDetachedFromBottomDuringStream = false
                HapticsEngine.messageSendPulse(triggerView)
                val postSendSess = targetChatSession()
                if (!wasRunning) {
                    val sentUserId = postSendSess.messages.lastOrNull { it.isUser }?.id
                    if (sentUserId != null) {
                        armChatSendStage(sentUserId)
                    }
                }
                if (postSendSess.isRunning) {
                    val newAsstId = postSendSess.messages.lastOrNull { !it.isUser }?.id
                    if (newAsstId != null && newAsstId != prevLastAsstId) {
                        turnHapticOrchestrator.trackTurn(newAsstId, preConnected = AppStore.hasRecentModelConnected(newAsstId))
                    }
                }
                if (wasRunning) {
                    val willSteer = when (resolvedBehavior) {
                        "steer" -> true
                        "queue" -> false
                        else -> AppStore.midTurnSendMode == MidTurnSendMode.STEER
                    }
                    MiloToast.show(
                        context,
                        if (willSteer) L("已发送实时引导", "Sent live steer") else L("已加入待执行队列", "Added to queue"),
                    )
                }
            }
        }

        midTurnAltBtn.setOnClickListener { btn ->
            val altBehavior = if (AppStore.midTurnSendMode == MidTurnSendMode.STEER) "queue" else "steer"
            submitComposerWithBehavior(btn, altBehavior)
        }
        runningStopBtn.setOnClickListener { btn ->
            if (!(isPushedWorkspace && AppStore.viewingProjectId != null) &&
                AppStore.isSessionOrChildRunning(targetChatSession())
            ) {
                turnHapticOrchestrator.cancelActiveTurns()
                AppStore.stopSessionGeneration(targetChatSession().id)
                MiloToast.show(context, L("已停止生成", "Stopped generating"))
            }
        }
        actionCircleBtn.setOnClickListener {
            val text = composerInput.text?.toString().orEmpty()
            val attachmentsToSend = stagedAttachments.toList()
            if (isVoiceListening && text.isBlank() && attachmentsToSend.isEmpty()) {
                toggleVoiceDictation()
            } else if (text.isNotBlank() || attachmentsToSend.isNotEmpty()) {
                submitComposerWithBehavior(it, null)
            } else if (!(isPushedWorkspace && AppStore.viewingProjectId != null) &&
                AppStore.isSessionOrChildRunning(targetChatSession())
            ) {
                turnHapticOrchestrator.cancelActiveTurns()
                AppStore.stopSessionGeneration(targetChatSession().id)
                MiloToast.show(context, L("已停止生成", "Stopped generating"))
            } else {
                toggleVoiceDictation()
            }
        }

        scrollToBottomBtn.addView(
            scrollToBottomIcon,
            LayoutParams(dp(16f), dp(16f), Gravity.CENTER),
        )
        scrollToBottomBtn.onTouchDownPriority = {
            scrollToBottomBtn.parent?.requestDisallowInterceptTouchEvent(true)
            if (recyclerView.scrollState == RecyclerView.SCROLL_STATE_SETTLING) {
                recyclerView.stopScroll()
            }
        }
        scrollToBottomBtn.setOnClickListener { btn ->
            clearChatSendStage()
            cancelBottomPinLatch()
            userDetachedFromBottomDuringStream = false
            ChatScrollMath.scrollToBottomSmoothly(recyclerView, messagesAdapter.itemCount)
        }

        composerMiddleHost.addView(inlineModelTrigger, LayoutParams(LayoutParams.WRAP_CONTENT, dp(44f)))
        composerMiddleHost.addView(
            inlineContextTrigger,
            LayoutParams(dp(44f), dp(44f)).apply {
                marginStart = dp(2f)
            },
        )
        bottomActionRow.addView(plusBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginEnd = dp(2f) })
        bottomActionRow.addView(
            composerMiddleHost,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) },
        )
        bottomActionRow.addView(
            midTurnAltBtn,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(44f)).apply { marginEnd = dp(5f) },
        )
        bottomActionRow.addView(
            runningStopBtn,
            LinearLayout.LayoutParams(dp(44f), dp(44f)).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = dp(5f)
            },
        )
        bottomActionRow.addView(micBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginEnd = 0 })
        bottomActionRow.addView(
            actionCircleBtn,
            LinearLayout.LayoutParams(dp(44f), dp(44f)).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
        )

        drawerTriggerBtn.contentDescription = if (isPushedWorkspace) L("返回", "Back") else L("打开会话列表", "Open sidebar")
        newChatBtn.contentDescription = L("新建对话", "New Chat")
        sessionMoreBtn.contentDescription = L("会话更多操作", "More chat options")
        plusBtn.contentDescription = L("添加附件", "Add attachment")
        micBtn.contentDescription = L("语音输入", "Voice input")
        runningStopBtn.contentDescription = L("停止生成", "Stop generating")
        actionCircleBtn.contentDescription = L("发送消息", "Send message")
        scrollToBottomBtn.contentDescription = L("回到底部", "Scroll to bottom")

        composerCard.addView(composerInput, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        composerCard.addView(
            composerChipsScroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                topMargin = dp(10f)
                marginStart = dp(12f)
                marginEnd = dp(12f)
            },
        )
        composerCard.addView(
            bottomActionRow,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP), Gravity.BOTTOM),
        )
        composerWrapper.addView(composerCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        archivedRestoreBtn.setOnClickListener {
            val cur = targetChatSession()
            if (cur.isArchived) {
                AppStore.toggleSessionArchived(cur.id)
                MiloToast.show(context, L("已恢复对话", "Restored chat"))
            }
        }
        composerWrapper.addView(archivedReadOnlyCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        composerSubagentsTrackView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncFloatingComposerOverlays()
            schedulePostLayoutChatUiSync(syncScrollBtn = true)
        }
        queuedPromptsCard.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncFloatingComposerOverlays()
            schedulePostLayoutChatUiSync(syncScrollBtn = true)
        }
        slashPaletteCard.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncFloatingComposerOverlays()
            schedulePostLayoutChatUiSync(syncScrollBtn = true)
        }

        floatingTopBar.translationZ = dpF(8f)
        composerSubagentsTrackView.translationZ = dpF(6f)
        composerWrapper.translationZ = dpF(6f)

        mainFrame.addView(messageContainer)
        mainFrame.addView(
            topScrimView,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(140f), Gravity.TOP),
        )
        mainFrame.addView(
            bottomScrimView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        mainFrame.addView(
            floatingTopBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP),
        )
        mainFrame.addView(
            inChatSearchBar,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(42f), Gravity.TOP).apply {
                topMargin = dp(58f)
                marginStart = dp(14f)
                marginEnd = dp(14f)
            },
        )
        mainFrame.addView(
            scrollToBottomBtn,
            LayoutParams(dp(40f), dp(40f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
        )
        mainFrame.addView(
            composerSubagentsTrackView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                marginStart = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
                marginEnd = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
            },
        )
        mainFrame.addView(
            queuedPromptsCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                marginStart = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
                marginEnd = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
            },
        )
        mainFrame.addView(
            slashPaletteCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                marginStart = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
                marginEnd = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
            },
        )
        mainFrame.addView(
            composerWrapper,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
        )
        mainFrame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncFloatingComposerOverlays()
        }

        addView(mainFrame)

        applyMorphProgress(0f)
        render()
    }

    fun collapseComposerIfExpanded(): Boolean {
        if (isInChatSearchOpen) {
            closeInChatSearch()
            return true
        }
        if (composerSubagentsTrackView.collapseIfExpanded()) {
            return true
        }
        if (slashPaletteCard.visibility == View.VISIBLE) {
            slashPaletteCard.visibility = View.GONE
            return true
        }
        if (isPushedWorkspace && AppStore.chatSubPage == ChatSubPage.PROJECTS_HUB &&
            projectsHubView.clearSearchFocusAndHideIme()
        ) {
            return true
        }
        if (lastImeFraction > 0.05f ||
            (manualExpanded && composerInput.text.isNullOrEmpty() && !hasComposerExtras())
        ) {
            collapseComposer()
            return true
        }
        if (composerInput.hasFocus()) {
            composerInput.clearFocus()
        }
        return false
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            floatingTopBar.setPadding(dp(14f), topPx + dp(8f), dp(14f), dp(6f))
            (inChatSearchBar.layoutParams as? LayoutParams)?.let { lp ->
                val targetTopMargin = topPx + dp(58f)
                if (lp.topMargin != targetTopMargin) {
                    lp.topMargin = targetTopMargin
                    inChatSearchBar.layoutParams = lp
                }
            }
            projectsHubView.setTopSafeInset(topPx)
            scheduledTasksView.setTopSafeInset(topPx)
            projectOverviewView.setTopSafeInset(topPx)
            settingsEvenView.setTopSafeInset(topPx)
            settingsOddView.setTopSafeInset(topPx)
            updateTopScrimHeight(topPx + if (isInChatSearchOpen) dp(168f) else dp(132f))
            updateListPadding()
            syncEmptyGreetingPosition()
        }
    }

    private fun chatHorizontalPadPx(): Int = dp(18f)

    private fun chatTopPadPx(): Int =
        topSafeInsetPx + if (isInChatSearchOpen) dp(118f) else dp(72f)

    private fun persistCurrentStagedAttachments() {
        val viewingProjId = if (isPushedWorkspace) AppStore.viewingProjectId else null
        AppStore.updateComposerAttachments(
            sessionId = activeConfigSessionId(),
            viewingProjId = viewingProjId,
            attachments = stagedAttachments.toList(),
        )
    }

    private fun computeDistanceFromBottomPx(): Int =
        ChatScrollMath.computeDistanceFromBottomPx(recyclerView, messagesAdapter.itemCount, dp(72f))

    private var scrollToBottomHiding = false

    private fun hideScrollToBottomBtnImmediately() {
        scrollToBottomHiding = false
        scrollToBottomBtn.animate().cancel()
        scrollToBottomBtn.isClickable = false
        scrollToBottomBtn.alpha = 0f
        scrollToBottomBtn.scaleX = 0.88f
        scrollToBottomBtn.scaleY = 0.88f
        scrollToBottomBtn.visibility = View.GONE
    }

    private fun updateScrollToBottomBtnVisibility() {
        val p = AppStore.palette
        val subPage = if (isPushedWorkspace) AppStore.chatSubPage else ChatSubPage.CHAT
        val isChatPage = subPage == ChatSubPage.CHAT &&
            (!isPushedWorkspace || AppStore.viewingProjectId == null) &&
            recyclerView.visibility == View.VISIBLE
        val hasBlockingOverlay = composerSubagentsTrackView.isExpanded ||
            slashPaletteCard.visibility == View.VISIBLE ||
            isInChatSearchOpen ||
            isModelSheetOpen ||
            isPlusSheetOpen
        val canScrollDown = recyclerView.canScrollVertically(1)
        val dist = computeDistanceFromBottomPx()
        val shouldShow = ChatScrollMath.shouldShowScrollToBottomButton(
            isChatVisible = isChatPage,
            hasBlockingOverlay = hasBlockingOverlay,
            itemCount = messagesAdapter.itemCount,
            canScrollDown = canScrollDown,
            distanceFromBottomPx = dist,
            thresholdPx = dp(196f),
        )
        if (shouldShow) {
            val needsEnterAnim = scrollToBottomBtn.visibility != View.VISIBLE || scrollToBottomHiding
            scrollToBottomHiding = false
            scrollToBottomBtn.isClickable = true
            if (scrollToBottomBtn.visibility != View.VISIBLE || lastScrollBtnDark != p.isDark) {
                lastScrollBtnDark = p.isDark
                scrollToBottomBtn.background = roundedBg(
                    fillColor = if (p.isDark) 0xF22A2A2A.toInt() else 0xFAFFFFFF.toInt(),
                    radiusPx = dpF(20f),
                    strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                    strokeColor = p.borderStrong,
                )
                applySoftShadow(scrollToBottomBtn, 4f, p.isDark)
                scrollToBottomIcon.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_DOWN, p.textPrimary, dpF(2.0f)))
            }
            if (needsEnterAnim) {
                scrollToBottomBtn.animate().cancel()
                if (scrollToBottomBtn.visibility != View.VISIBLE) {
                    scrollToBottomBtn.alpha = 0f
                    scrollToBottomBtn.scaleX = 0.88f
                    scrollToBottomBtn.scaleY = 0.88f
                    scrollToBottomBtn.visibility = View.VISIBLE
                }
                if (ValueAnimator.areAnimatorsEnabled()) {
                    scrollToBottomBtn.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(MiloMotion.QUICK_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .withEndAction(null)
                        .start()
                } else {
                    scrollToBottomBtn.alpha = 1f
                    scrollToBottomBtn.scaleX = 1f
                    scrollToBottomBtn.scaleY = 1f
                }
                syncFloatingComposerOverlays()
            }
        } else if (scrollToBottomBtn.visibility == View.VISIBLE && !scrollToBottomHiding) {
            scrollToBottomBtn.isClickable = false
            if (ValueAnimator.areAnimatorsEnabled()) {
                scrollToBottomHiding = true
                scrollToBottomBtn.animate().cancel()
                scrollToBottomBtn.animate()
                    .alpha(0f)
                    .scaleX(0.88f)
                    .scaleY(0.88f)
                    .setDuration(MiloMotion.PRESS_UP_MS)
                    .setInterpolator(MiloMotion.EASE_OUT)
                    .withEndAction {
                        if (scrollToBottomHiding) {
                            scrollToBottomHiding = false
                            scrollToBottomBtn.visibility = View.GONE
                        }
                    }
                    .start()
            } else {
                hideScrollToBottomBtnImmediately()
            }
        }
    }

    private fun expandedWrapperHeightPx(): Int =
        composerWrapper.height.let {
            if (it >= dp(86f)) it else dp(
                BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP +
                    BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP +
                    BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP,
            )
        }

    private fun extraComposerExpandPx(): Int =
        (
            expandedWrapperHeightPx() - dp(
                BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP +
                    BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP +
                    BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP,
            )
        ).coerceAtLeast(dp(42f))

    private fun composerRestOffsetPx(navBottom: Int = lastNavBottom): Float {
        val density = resources.displayMetrics.density
        return if (isPushedWorkspace) {
            BorderlessDockMath.computePushedComposerRestOffsetPx(navBottom, density)
        } else {
            BorderlessDockMath.computeDockedComposerRestOffsetPx(navBottom, density)
        }
    }

    private fun trackClearancePx(): Int {
        var extra = if (composerSubagentsTrackView.hasVisiblePills) dp(40f) else 0
        if (queuedPromptsCard.visibility == View.VISIBLE) {
            val qh = queuedPromptsCard.height.let { if (it > 0) it else dp(52f) }
            extra += qh + dp(8f)
        }
        return extra
    }

    private fun restListBottomPad(): Int =
        composerRestOffsetPx().roundToInt() +
            dp(
                BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP +
                    BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP +
                    BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP +
                    14f,
            ) +
            trackClearancePx() +
            (if (isListPaddedForExpandedRest) extraComposerExpandPx() else 0)

    private fun openListBottomPad(imePx: Int): Int =
        imePx + expandedWrapperHeightPx() + dp(14f) + trackClearancePx()

    private fun isNearBottomForImeAvoidance(): Boolean =
        messagesAdapter.itemCount > 0 &&
            (!recyclerView.canScrollVertically(1) || computeDistanceFromBottomPx() <= dp(36f))

    private fun computeLiftScale(targetDeltaPx: Int): Float {
        if (targetDeltaPx <= 0 || recyclerView.visibility != View.VISIBLE || messagesAdapter.itemCount == 0) {
            return 0f
        }
        if (recyclerView.canScrollVertically(1)) {
            return ChatScrollMath.computeImeOpenLiftScale(
                targetDeltaPx = targetDeltaPx,
                itemCount = messagesAdapter.itemCount,
                canScrollDown = true,
                distanceFromBottomPx = computeDistanceFromBottomPx(),
                nearBottomThresholdPx = dp(36f),
            )
        }
        val childCount = recyclerView.childCount
        if (childCount == 0) return 0f
        val lastChild = recyclerView.getChildAt(childCount - 1) ?: return 0f
        val lm = recyclerView.layoutManager
        val lastPos = (lm as? LinearLayoutManager)?.getPosition(lastChild) ?: RecyclerView.NO_POSITION
        val stageSpacer = if (sendStageUserMsgId != null && lastPos == messagesAdapter.itemCount - 1) {
            sendStageSpacerPx.coerceAtLeast(0)
        } else {
            0
        }
        val lastBottom = (lm?.getDecoratedBottom(lastChild) ?: lastChild.bottom) - stageSpacer
        val floorY = (recyclerView.height - restListBottomPad()).coerceAtLeast(0)
        val freeSpace = (floorY - lastBottom).coerceAtLeast(0)
        return ChatScrollMath.computeImeOpenLiftScale(
            targetDeltaPx = targetDeltaPx,
            itemCount = messagesAdapter.itemCount,
            canScrollDown = false,
            distanceFromBottomPx = 0,
            nearBottomThresholdPx = dp(36f),
            freeSpaceAboveRestComposerPx = freeSpace,
        )
    }

    private fun switchListPaddingFromOpenToFlight(closedFromImePx: Int) {
        isListPaddedForExpandedRest = false
        val restPad = restListBottomPad()
        val openPad = openListBottomPad(closedFromImePx)
        val openDelta = (openPad - restPad).coerceAtLeast(1)
        val offset = recyclerView.computeVerticalScrollOffset().coerceAtLeast(0)
        val distFromBottom = computeDistanceFromBottomPx()
        val unscroll = minOf(offset, (openDelta - distFromBottom).coerceAtLeast(0)).coerceAtLeast(0)
        activeLiftScale = (unscroll.toFloat() / openDelta.toFloat()).coerceIn(0f, 1f)
        hasFlightLiftScale = true
        isListPaddedForOpenIme = false
        if (unscroll > 0) {
            recyclerView.scrollBy(0, -unscroll)
        }
        val hPad = chatHorizontalPadPx()
        recyclerView.setPadding(hPad, chatTopPadPx(), hPad, restPad)
    }

    /**
     * Single-clock 1:1 frame sync driven directly by WindowInsetsAnimationCompat.
     */
    fun onImeFrame(
        imeBottom: Int,
        navBottom: Int,
        upperImeBottom: Int,
        imeFraction: Float,
        isAnimating: Boolean,
    ) {
        val wasAnimating = lastImeAnimating
        lastImeBottom = imeBottom
        lastNavBottom = navBottom
        lastUpperIme = upperImeBottom
        lastImeFraction = imeFraction
        lastImeAnimating = isAnimating
        if (isAnimating || imeFraction > 0f) {
            removeCallbacks(hardwareImeFallbackRunnable)
        }
        if (!isAnimating && imeFraction <= 0f) {
            hasFlightLiftScale = false
            isOpeningFlight = false
            openingStartMorph = 0f
        }

        val searchOwnsIme = isInChatSearchOpen && inChatSearchInput.hasFocus()
        val composerImeBottom = if (searchOwnsIme) 0 else imeBottom
        val composerImeFraction = if (searchOwnsIme) 0f else imeFraction
        val composerImeAnimating = if (searchOwnsIme) false else isAnimating

        val effectiveComposerFraction = if (!composerImeAnimating && composerImeBottom > navBottom + dp(60f) && composerImeFraction <= 0f) {
            1f
        } else {
            composerImeFraction.coerceIn(0f, 1f)
        }
        val restOffset = composerRestOffsetPx(navBottom)
        val openTarget = max(max(upperImeBottom.toFloat(), composerImeBottom.toFloat()), restOffset)
        val bottomOffset = when {
            effectiveComposerFraction <= 0f && composerImeBottom <= navBottom + dp(60f) -> restOffset
            composerImeBottom >= upperImeBottom && composerImeBottom > navBottom + dp(60f) -> max(composerImeBottom.toFloat(), restOffset)
            else -> restOffset + effectiveComposerFraction * (openTarget - restOffset)
        }
        val composerChanged = abs(composerWrapper.translationY + bottomOffset) > 0.25f
        if (composerChanged) {
            composerWrapper.translationY = -bottomOffset
        }
        val keyboardOpen = composerImeBottom > navBottom + dp(60f)
        val hideHeader = composerWrapper.visibility == View.VISIBLE && BorderlessDockMath.composerOverlapsHeader(
            keyboardOpen, height, bottomOffset, composerWrapper.height, floatingTopBar.bottom,
        )
        floatingTopBar.visibility = if (hideHeader) View.INVISIBLE else View.VISIBLE
        if (!composerImeAnimating && height > 0) {
            val limit = if (keyboardOpen) BorderlessDockMath.composerLineLimit(
                height - topSafeInsetPx - composerImeBottom,
                composerWrapper.paddingTop + composerWrapper.paddingBottom + composerInput.paddingTop + composerInput.paddingBottom,
                composerInput.lineHeight,
            ) else 5
            if (composerInput.maxLines != limit) composerInput.maxLines = limit
        }
        if (isPushedWorkspace && AppStore.chatSubPage == ChatSubPage.PROJECTS_HUB) {
            projectsHubView.updateImeAndBottomInsets(navBottom, imeBottom)
        }

        if (isListPaddedForOpenIme && composerImeAnimating && composerImeBottom < upperImeBottom) {
            isOpeningFlight = false
            openingStartMorph = 0f
            wasPinnedAtImeOpen = false
            switchListPaddingFromOpenToFlight(upperImeBottom)
        } else if (composerImeAnimating && !isListPaddedForOpenIme) {
            if (!wasAnimating) {
                isOpeningFlight = true
                openingStartMorph = morphFraction
                wasPinnedAtImeOpen = isNearBottomForImeAvoidance()
            }
            if (!hasFlightLiftScale && (upperImeBottom > navBottom + dp(60f) || (!wasAnimating && composerImeFraction > 0f))) {
                val estUpper = maxOf(upperImeBottom, composerImeBottom, navBottom + dp(280f))
                val openDelta = (openListBottomPad(estUpper) - restListBottomPad()).coerceAtLeast(1)
                activeLiftScale = computeLiftScale(openDelta)
                hasFlightLiftScale = true
            }
        }

        val lockedMorph = when {
            !composerInput.text.isNullOrEmpty() || hasComposerExtras() || isModelSheetOpen || isPlusSheetOpen || manualExpanded -> 1f
            composerImeAnimating && isOpeningFlight && composerInput.hasFocus() ->
                (openingStartMorph + (1f - openingStartMorph) * effectiveComposerFraction).coerceIn(0f, 1f)
            else -> effectiveComposerFraction
        }
        val effectiveMorph = if (composerImeAnimating || effectiveComposerFraction > 0f) {
            fallbackAnimator?.cancel()
            applyMorphProgress(lockedMorph)
            lockedMorph
        } else if (lockedMorph >= 1f) {
            if (morphFraction < 0.99f && fallbackAnimator?.isRunning != true) {
                animateFallbackMorph(1f)
            }
            max(morphFraction, 0f)
        } else if (morphFraction > 0f && !composerInput.hasFocus()) {
            applyMorphProgress(0f)
            0f
        } else {
            morphFraction
        }

        if (!isListPaddedForOpenIme) {
            val extraExpandPx = extraComposerExpandPx().toFloat()
            val paddedExtraPx = if (isListPaddedForExpandedRest) extraExpandPx else 0f
            val unpaddedExtraDelta = (effectiveMorph * extraExpandPx - paddedExtraPx).coerceAtLeast(0f)
            val imeDelta = (bottomOffset - restOffset).coerceAtLeast(0f)
            val liftScale = when {
                hasFlightLiftScale || composerImeAnimating -> activeLiftScale
                effectiveComposerFraction > 0.01f -> computeLiftScale((openListBottomPad(max(composerImeBottom, upperImeBottom)) - restListBottomPad()).coerceAtLeast(1))
                unpaddedExtraDelta > 0.5f -> computeLiftScale(unpaddedExtraDelta.roundToInt())
                else -> 0f
            }
            val totalLift = (imeDelta + unpaddedExtraDelta) * liftScale
            if (abs(recyclerView.translationY + totalLift) > 0.25f) {
                recyclerView.translationY = -totalLift
            }
        } else {
            if (recyclerView.translationY != 0f) {
                recyclerView.translationY = 0f
            }
        }
        syncFloatingComposerOverlays()
        syncTopScrimScrollAlpha()
    }

    private fun settleRestListPaddingForMorph() {
        val wantExpandedPad = morphFraction > 0.95f
        val lm = recyclerView.layoutManager as? LinearLayoutManager
        val firstChild = recyclerView.getChildAt(0)
        val shouldPreserveAnchor = lm != null && firstChild != null &&
            (abs(recyclerView.translationY) > 0.5f || (isListPaddedForExpandedRest != wantExpandedPad && recyclerView.canScrollVertically(-1)))
        val anchorPos = if (shouldPreserveAnchor) lm!!.getPosition(firstChild!!) else RecyclerView.NO_POSITION
        val targetScreenTop = if (shouldPreserveAnchor) {
            (lm!!.getDecoratedTop(firstChild!!) + recyclerView.translationY).roundToInt()
        } else {
            0
        }
        isListPaddedForExpandedRest = wantExpandedPad
        recyclerView.translationY = 0f
        updateListPadding(preserveBottomOnGrow = !shouldPreserveAnchor)
        if (lm != null && anchorPos != RecyclerView.NO_POSITION) {
            lm.scrollToPositionWithOffset(anchorPos, targetScreenTop - chatTopPadPx())
        }
        updateScrollToBottomBtnVisibility()
    }

    fun onImeAnimationSettled(imeVisible: Boolean) {
        val pinnedBeforeOpen = wasPinnedAtImeOpen
        lastImeAnimating = false
        hasFlightLiftScale = false
        isOpeningFlight = false
        openingStartMorph = 0f
        wasPinnedAtImeOpen = false
        removeCallbacks(hardwareImeFallbackRunnable)
        val searchOwnsIme = isInChatSearchOpen && inChatSearchInput.hasFocus()
        val imeReallyOpen = !searchOwnsIme && imeVisible && lastImeBottom > lastNavBottom + dp(60f)
        if (imeReallyOpen) {
            isListPaddedForExpandedRest = false
            if (!isListPaddedForOpenIme) {
                val shouldSnapBottom = (pinnedBeforeOpen || isNearBottomForImeAvoidance()) && sendStageUserMsgId == null
                val lm = recyclerView.layoutManager as? LinearLayoutManager
                val firstChild = recyclerView.getChildAt(0)
                val anchorPos = if (lm != null && firstChild != null) lm.getPosition(firstChild) else RecyclerView.NO_POSITION
                val targetScreenTop = if (lm != null && firstChild != null) {
                    (lm.getDecoratedTop(firstChild) + recyclerView.translationY).roundToInt()
                } else {
                    0
                }
                val topPad = chatTopPadPx()
                isListPaddedForOpenIme = true
                recyclerView.translationY = 0f
                updateListPadding(preserveBottomOnGrow = false)
                if (lm != null && anchorPos != RecyclerView.NO_POSITION) {
                    lm.scrollToPositionWithOffset(anchorPos, targetScreenTop - topPad)
                }
                if (shouldSnapBottom && recyclerView.canScrollVertically(1)) {
                    val rem = computeDistanceFromBottomPx()
                    if (rem in 1..dp(96f)) {
                        recyclerView.scrollBy(0, rem)
                    } else if (rem > dp(96f)) {
                        ChatScrollMath.snapToBottomImmediate(recyclerView, messagesAdapter.itemCount, dp(96f))
                    }
                }
            } else {
                updateListPadding(preserveBottomOnGrow = true)
            }
            recyclerView.post { updateScrollToBottomBtnVisibility() }
            return
        }

        isListPaddedForOpenIme = false
        activeLiftScale = 0f
        if (composerInput.text.isNullOrEmpty() && !hasComposerExtras() && !isModelSheetOpen && !isPlusSheetOpen) {
            manualExpanded = false
            composerInput.clearFocus()
            applyMorphProgress(0f)
        }
        settleRestListPaddingForMorph()
    }

    private fun animateFallbackMorph(target: Float) {
        val resolvedTarget = target.coerceIn(0f, 1f)
        fallbackAnimator?.cancel()
        if (!isListPaddedForOpenIme && isListPaddedForExpandedRest && resolvedTarget < morphFraction - 0.05f) {
            isListPaddedForExpandedRest = false
            val extra = extraComposerExpandPx()
            val offset = recyclerView.computeVerticalScrollOffset().coerceAtLeast(0)
            val distFromBottom = computeDistanceFromBottomPx()
            val unscroll = minOf(offset, (extra - distFromBottom).coerceAtLeast(0)).coerceAtLeast(0)
            val scale = (unscroll.toFloat() / extra.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
            if (unscroll > 0) {
                recyclerView.scrollBy(0, -unscroll)
            }
            updateListPadding()
            recyclerView.translationY = -(morphFraction * extra) * scale
        }
        if (abs(morphFraction - resolvedTarget) < 0.01f) {
            applyMorphProgress(resolvedTarget)
            if (!lastImeAnimating && lastImeFraction == 0f && !isListPaddedForOpenIme) {
                settleRestListPaddingForMorph()
            } else if (!isListPaddedForOpenIme) {
                val extraExpandPx = extraComposerExpandPx().toFloat()
                val paddedExtra = if (isListPaddedForExpandedRest) extraExpandPx else 0f
                recyclerView.translationY = -(resolvedTarget * extraExpandPx - paddedExtra).coerceAtLeast(0f) * computeLiftScale(extraExpandPx.roundToInt())
            }
            return
        }
        val extraExpandPx = extraComposerExpandPx().toFloat()
        val paddedExtra = if (isListPaddedForExpandedRest) extraExpandPx else 0f
        val liftScale = if (!isListPaddedForOpenIme) {
            val curShift = -recyclerView.translationY
            val curDelta = (morphFraction * extraExpandPx - paddedExtra).coerceAtLeast(0f)
            if (curDelta > 1f && curShift > 0f) {
                (curShift / curDelta).coerceIn(0f, 1f)
            } else {
                computeLiftScale(extraExpandPx.roundToInt())
            }
        } else {
            0f
        }
        var cancelled = false
        fallbackAnimator = ValueAnimator.ofFloat(morphFraction, resolvedTarget).apply {
            duration = MiloMotion.STANDARD_MS
            interpolator = MiloMotion.EASE_OUT
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                applyMorphProgress(v)
                if (!isListPaddedForOpenIme) {
                    recyclerView.translationY = -(v * extraExpandPx - paddedExtra).coerceAtLeast(0f) * liftScale
                }
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (!cancelled && !lastImeAnimating && lastImeFraction == 0f && !isListPaddedForOpenIme) {
                            settleRestListPaddingForMorph()
                        }
                    }
                },
            )
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            if (w != oldw && emptyBackdropView.visibility == View.VISIBLE) {
                currentEmptyGreeting?.let { updateEmptyGreetingQuoteText(it) }
            }
            syncFloatingComposerOverlays()
        }
    }

    private fun applyMorphProgress(t: Float) {
        val clamped = t.coerceIn(0f, 1f)
        morphFraction = clamped
        composerCard.setMorph(clamped)

        val cardHeight = composerCard.height.toFloat().let {
            if (it > 0f) it else dpF(BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP)
        }
        val maxTopInset = (cardHeight - dpF(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP)).coerceAtLeast(dpF(42f))
        composerInput.translationY = (maxTopInset + dpF(0.5f)) * (1f - clamped)
        composerInput.translationX = dpF(28f) * (1f - clamped)

        val labelAlpha = ((clamped - 0.18f) / 0.82f).coerceIn(0f, 1f)
        val revealOffset = dpF(5f) * (1f - clamped)
        val interactive = clamped > 0.6f
        val vis = if (labelAlpha <= 0.02f) View.INVISIBLE else View.VISIBLE

        composerChipsScroll.alpha = labelAlpha
        composerChipsScroll.translationY = -dpF(4f) * (1f - clamped)

        inlineModelTrigger.alpha = labelAlpha
        inlineModelTrigger.translationY = revealOffset
        inlineModelTrigger.visibility = vis
        inlineModelTrigger.isClickable = interactive

        inlineContextTrigger.alpha = labelAlpha
        inlineContextTrigger.translationY = revealOffset
        inlineContextTrigger.visibility = vis
        inlineContextTrigger.isClickable = interactive

        syncFloatingComposerOverlays()
    }

    private fun collapseComposer() {
        removeCallbacks(hardwareImeFallbackRunnable)
        composerSubagentsTrackView.collapseIfExpanded()
        manualExpanded = false
        composerInput.clearFocus()
        slashPaletteCard.visibility = View.GONE
        projectsHubView.clearSearchFocusAndHideIme()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val targetToken = if (isInChatSearchOpen && inChatSearchInput.hasFocus()) {
            inChatSearchInput.clearFocus()
            inChatSearchInput.windowToken
        } else {
            composerInput.windowToken
        }
        val hiding = imm?.hideSoftInputFromWindow(targetToken, 0) == true
        if (!hiding && composerInput.text.isNullOrEmpty() && !hasComposerExtras() && lastImeFraction == 0f) {
            animateFallbackMorph(0f)
        }
    }

    private fun updateListPadding(preserveBottomOnGrow: Boolean = true) {
        val searchImeOpen = isInChatSearchOpen && inChatSearchInput.hasFocus() && lastImeBottom > lastNavBottom + dp(60f)
        val chatTop = chatTopPadPx()
        val chatBottom = when {
            isListPaddedForOpenIme -> openListBottomPad(lastImeBottom)
            searchImeOpen -> lastImeBottom + dp(24f)
            else -> restListBottomPad()
        }
        val hPad = chatHorizontalPadPx()
        val prevBottom = recyclerView.paddingBottom
        val padGrowth = chatBottom - prevBottom
        val wasNearBottomBeforeGrow = preserveBottomOnGrow &&
            padGrowth > 0 &&
            sendStageUserMsgId == null &&
            abs(recyclerView.translationY) < 0.5f &&
            recyclerView.scrollState == RecyclerView.SCROLL_STATE_IDLE &&
            isNearBottomForImeAvoidance()
        if (recyclerView.paddingLeft != hPad ||
            recyclerView.paddingTop != chatTop ||
            recyclerView.paddingRight != hPad ||
            prevBottom != chatBottom
        ) {
            recyclerView.setPadding(hPad, chatTop, hPad, chatBottom)
            if (wasNearBottomBeforeGrow && recyclerView.canScrollVertically(1)) {
                val rem = minOf(padGrowth, computeDistanceFromBottomPx())
                if (rem > 0) {
                    recyclerView.scrollBy(0, rem)
                }
            }
        }
        val overviewBottom = if (lastImeBottom > lastNavBottom + dp(60f)) {
            openListBottomPad(lastImeBottom)
        } else {
            restListBottomPad()
        }
        projectOverviewView.updateBottomPadding(overviewBottom)
        if (isPushedWorkspace) {
            projectsHubView.updateImeAndBottomInsets(lastNavBottom, lastImeBottom)
            scheduledTasksView.updateBottomPadding(lastNavBottom + dp(24f))
            settingsEvenView.updateBottomPadding(lastNavBottom + dp(28f))
            settingsOddView.updateBottomPadding(lastNavBottom + dp(28f))
        }
        updateScrollToBottomBtnVisibility()
    }

    private fun localizeUploadProgress(raw: String): String {
        if (!MiloL10n.isEnglish) return raw
        return when {
            raw == "准备中…" -> "Preparing…"
            raw == "已上传" -> "Uploaded"
            raw == "上传失败" -> "Upload failed"
            raw.startsWith("上传中 ") -> "Uploading ${raw.removePrefix("上传中 ")}"
            else -> MiloL10n.localize(raw)
        }
    }

    private fun rebuildComposerChips() {
        val p = AppStore.palette
        val isPlanMode = activePlanMode()
        val isMultiAgent = activeMultiAgentMode()
        val resolvedStaged = AppStore.resolveStagedAttachments(stagedAttachments)
        val sig = ComposerChipsSig(isPlanMode, isMultiAgent, resolvedStaged, p.isDark, MiloL10n.isEnglish)
        if (lastChipsSig == sig) return
        lastChipsSig = sig
        composerChipsRow.removeAllViews()

        val hasChips = isPlanMode || isMultiAgent || resolvedStaged.isNotEmpty()
        composerChipsScroll.visibility = if (hasChips) View.VISIBLE else View.GONE

        val hasTallStatusChip = resolvedStaged.any {
            it.uploadStatus == AttachmentUploadStatus.PREPARING ||
                it.uploadStatus == AttachmentUploadStatus.UPLOADING ||
                it.uploadStatus == AttachmentUploadStatus.FAILED
        }
        val desiredTopPad = when {
            !hasChips -> dp(13f)
            hasTallStatusChip -> dp(55f)
            else -> dp(47f)
        }
        val desiredMinH = when {
            !hasChips -> dp(BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP)
            hasTallStatusChip -> dp(134f)
            else -> dp(126f)
        }
        if (composerInput.paddingTop != desiredTopPad || composerInput.minimumHeight != desiredMinH) {
            composerInput.setPadding(dp(16f), desiredTopPad, dp(16f), dp(46f))
            composerInput.minHeight = desiredMinH
        }
        if (!hasChips) return

        fun addChip(
            icon: AppIcon,
            label: String,
            isAccent: Boolean,
            attachment: ComposerAttachment? = null,
            onTap: (() -> Unit)? = null,
            onRemove: () -> Unit,
        ) {
            val uploadStatus = attachment?.uploadStatus ?: AttachmentUploadStatus.IDLE
            val isFailed = uploadStatus == AttachmentUploadStatus.FAILED
            val isUploading = uploadStatus == AttachmentUploadStatus.UPLOADING || uploadStatus == AttachmentUploadStatus.PREPARING
            val isUploaded = uploadStatus == AttachmentUploadStatus.UPLOADED
            val contentTint = when {
                isFailed -> p.danger
                isAccent -> p.accent
                else -> p.textPrimary
            }
            val iconTint = when {
                isFailed -> p.danger
                isAccent -> p.accent
                else -> p.textSecondary
            }
            val closeTint = when {
                isFailed -> p.danger
                isAccent -> p.accent
                else -> p.textMuted
            }
            val chipBg = when {
                isFailed -> roundedBg(
                    fillColor = ColorUtils.setAlphaComponent(p.danger, if (p.isDark) 36 else 22),
                    radiusPx = dpF(12f),
                    strokeWidthPx = dp(0.85f).coerceAtLeast(1),
                    strokeColor = ColorUtils.setAlphaComponent(p.danger, 140),
                )
                isAccent -> roundedBg(
                    fillColor = p.accentSoft,
                    radiusPx = dpF(12f),
                    strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                    strokeColor = ColorUtils.setAlphaComponent(p.accent, 90),
                )
                else -> roundedBg(
                    fillColor = p.bgElevated,
                    radiusPx = dpF(12f),
                    strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                    strokeColor = p.border,
                )
            }
            val chipOuter = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = chipBg
                setPadding(dp(8f), dp(4.5f), dp(4f), dp(4.5f))
                setOnClickListener {
                    if (onTap != null) onTap() else onRemove()
                }
            }
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (attachment != null && AttachmentMediaPreview.isVisualMedia(attachment)) {
                val thumbSize = dp(20f)
                val thumbIv = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dpF(5f))
                        }
                    }
                }
                AttachmentMediaPreview.bindThumbnail(thumbIv, attachment, thumbSize * 2, thumbSize * 2)
                chip.addView(
                    thumbIv,
                    LinearLayout.LayoutParams(thumbSize, thumbSize).apply {
                        marginEnd = dp(6f)
                    },
                )
            } else {
                chip.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f)).apply {
                            marginEnd = dp(5f)
                        }
                        setImageDrawable(AppIconDrawable(icon, iconTint, dpF(1.75f)))
                    },
                )
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            textCol.addView(
                TextView(context).apply {
                    text = label
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(contentTint)
                    maxLines = 1
                    maxWidth = dp(154f)
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                },
            )
            if (isUploading || isFailed) {
                val sub = when {
                    isFailed -> {
                        val rawLabel = attachment?.formattedUploadProgressLabel() ?: "上传失败"
                        L("$rawLabel · 点按重试", "${localizeUploadProgress(rawLabel)} · Tap to retry")
                    }
                    else -> attachment?.formattedUploadProgressLabel()?.let { localizeUploadProgress(it) } ?: L("上传中…", "Uploading…")
                }
                textCol.addView(
                    TextView(context).apply {
                        text = sub
                        textSize = MiloTypography.BADGE
                        typeface = fontRegular
                        setTextColor(if (isFailed) p.danger else p.textMuted)
                        maxLines = 1
                        maxWidth = dp(154f)
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
            }
            chip.addView(textCol)
            if (isUploaded) {
                chip.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f)).apply {
                            marginStart = dp(4f)
                        }
                        contentDescription = L("已上传", "Uploaded")
                        setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.success, dpF(2.1f)))
                    },
                )
            } else if (isFailed) {
                chip.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f)).apply {
                            marginStart = dp(4f)
                        }
                        contentDescription = L("点击重试上传", "Tap to retry upload")
                        setImageDrawable(AppIconDrawable(AppIcon.REFRESH, p.danger, dpF(2.0f)))
                    },
                )
            }
            val closeHit = FrameLayout(context).apply {
                setPadding(dp(5f), dp(2f), dp(3f), dp(2f))
                contentDescription = if (isUploading) {
                    L("取消上传 ${attachment?.name.orEmpty()}", "Cancel upload ${attachment?.name.orEmpty()}")
                } else {
                    L("移除 ${attachment?.name ?: label}", "Remove ${attachment?.name ?: label}")
                }
                if (onTap != null) {
                    setOnClickListener {
                        onRemove()
                    }
                }
                addView(
                    ImageView(context).apply {
                        layoutParams = FrameLayout.LayoutParams(dp(11f), dp(11f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(AppIcon.CLOSE, closeTint, dpF(1.9f)))
                    },
                )
            }
            chip.addView(closeHit)
            chipOuter.addView(chip)
            if (isUploading) {
                val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    isIndeterminate = uploadStatus == AttachmentUploadStatus.PREPARING || (attachment?.sizeBytes ?: 0L) <= 0L
                    progress = ((attachment?.uploadProgress ?: 0f) * 100f).toInt().coerceIn(2, 100)
                    progressTintList = ColorStateList.valueOf(p.accent)
                    indeterminateTintList = ColorStateList.valueOf(p.accent)
                }
                chipOuter.addView(
                    bar,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2.5f)).apply {
                        topMargin = dp(3f)
                        marginEnd = dp(4f)
                    },
                )
            }
            composerChipsRow.addView(
                chipOuter,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (composerChipsRow.childCount > 0) {
                        marginStart = dp(6f)
                    }
                },
            )
        }

        if (isPlanMode) {
            addChip(icon = AppIcon.PLAN, label = L("计划模式", "Plan Mode"), isAccent = true) {
                AppStore.setSessionPlanMode(false, targetSessionId = activeConfigSessionId())
                if (!lastImeAnimating && lastImeFraction == 0f &&
                    composerInput.text.isNullOrEmpty() && !hasComposerExtras() && !composerInput.hasFocus()
                ) {
                    manualExpanded = false
                    animateFallbackMorph(0f)
                }
            }
        }
        if (isMultiAgent) {
            addChip(icon = AppIcon.USERS, label = L("多 Agent 协同", "Multi-Agent"), isAccent = true) {
                AppStore.setSessionMultiAgentMode(false, targetSessionId = activeConfigSessionId())
                if (!lastImeAnimating && lastImeFraction == 0f &&
                    composerInput.text.isNullOrEmpty() && !hasComposerExtras() && !composerInput.hasFocus()
                ) {
                    manualExpanded = false
                    animateFallbackMorph(0f)
                }
            }
        }
        val visualStaged = resolvedStaged.filter { AttachmentMediaPreview.isVisualMedia(it) }
        resolvedStaged.forEach { att ->
            val icon = when (att.kind) {
                AttachmentKind.IMAGE -> AppIcon.IMAGE
                AttachmentKind.FILE -> AppIcon.FILE
                AttachmentKind.VIDEO -> AppIcon.VIDEO
                AttachmentKind.CAMERA_PHOTO -> AppIcon.CAMERA
            }
            val sizeSuffix = att.formattedSizeLabel()?.let { " · $it" } ?: ""
            addChip(
                icon = icon,
                label = "${att.name}$sizeSuffix",
                isAccent = false,
                attachment = att,
                onTap = {
                    if (att.uploadStatus == AttachmentUploadStatus.FAILED) {
                        AppStore.retryAttachmentPreUpload(att)
                    } else {
                        AttachmentMediaPreview.openOrPreviewAttachment(context, att, visualStaged)
                    }
                },
            ) {
                AppStore.cancelAttachmentPreUpload(att.id)
                stagedAttachments.removeAll { it.id == att.id }
                persistCurrentStagedAttachments()
                applyComposerTheme()
                if (!lastImeAnimating && lastImeFraction == 0f &&
                    composerInput.text.isNullOrEmpty() && !hasComposerExtras() && !composerInput.hasFocus()
                ) {
                    manualExpanded = false
                    animateFallbackMorph(0f)
                }
            }
        }
    }

    private fun applyComposerTheme() {
        val p = AppStore.palette
        val viewingProj = if (isPushedWorkspace) {
            AppStore.viewingProjectId?.let { id -> AppStore.projects.firstOrNull { it.id == id } }
        } else {
            null
        }
        val session = targetChatSession()

        val showArchivedReadOnly = viewingProj == null && session.isArchived
        if (showArchivedReadOnly) {
            if (isComposerExpanded || composerInput.hasFocus()) {
                collapseComposer()
            }
            composerCard.visibility = View.GONE
            archivedReadOnlyCard.visibility = View.VISIBLE
            archivedReadOnlyCard.background = roundedBg(
                fillColor = p.composerBg,
                radiusPx = dpF(MiloRadius.LG),
                strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            archivedReadOnlyIcon.setImageDrawable(AppIconDrawable(AppIcon.ARCHIVE, p.warning, dpF(1.75f)))
            archivedReadOnlyLabel.text = L("已归档 · 只读查看", "Archived · Read-only")
            archivedReadOnlyLabel.setTextColor(p.textSecondary)
            archivedRestoreBtn.text = L("恢复对话", "Restore Chat")
            archivedRestoreBtn.contentDescription = L("恢复对话", "Restore Chat")
            archivedRestoreBtn.setTextColor(p.onAccent)
            archivedRestoreBtn.background = roundedBg(
                fillColor = p.accent,
                radiusPx = dpF(MiloRadius.PILL),
            )
            archivedRestoreBtn.applyPressFeedback(p, isCircle = false)
        } else {
            archivedReadOnlyCard.visibility = View.GONE
            composerCard.visibility = View.VISIBLE
        }

        val project = if (isPushedWorkspace) {
            viewingProj ?: AppStore.projects.firstOrNull { it.id == session.projectId }
        } else {
            null
        }
        val cfg = if (isPushedWorkspace && viewingProj != null) {
            AppStore.currentSessionModelConfig()
        } else {
            AppStore.currentSessionModelConfig(session.id)
        }

        val isSessionRunningNow = !(isPushedWorkspace && AppStore.viewingProjectId != null) &&
            AppStore.isSessionOrChildRunning(session)
        val hintText = when {
            isSessionRunningNow -> if (AppStore.midTurnSendMode == MidTurnSendMode.STEER) {
                L("运行中 · 发送将实时引导…", "Running · Send will live-steer…")
            } else {
                L("运行中 · 发送将加入队列…", "Running · Send will queue…")
            }
            cfg.planMode && cfg.multiAgentMode -> L("计划 + 多 Agent · 描述复杂目标…", "Plan + Multi-Agent · Describe complex goal…")
            cfg.multiAgentMode -> L("多 Agent 协同 · 描述需并行拆解的任务…", "Multi-Agent · Describe tasks to run in parallel…")
            cfg.planMode && viewingProj != null -> L("计划模式 · 描述新任务目标…", "Plan Mode · Describe new task goal…")
            cfg.planMode -> L("计划模式 · 输入任务目标…", "Plan Mode · Enter task goal…")
            viewingProj != null -> L("新聊天", "New Chat")
            project != null -> L("询问 ${project.name}", "Ask ${project.name}")
            else -> L("询问 Milo", "Ask Milo")
        }
        if (lastAppliedHintText != hintText) {
            lastAppliedHintText = hintText
            composerInput.hint = hintText
        }
        val colorSig = (p.textPrimary.toLong() shl 32) xor
            (p.textMuted.toLong() and 0xFFFF_FFFFL) xor
            (p.composerBg.toLong() shl 16) xor
            p.border.toLong()
        if (lastComposerColorSig != colorSig) {
            lastComposerColorSig = colorSig
            composerInput.setTextColor(p.textPrimary)
            composerInput.setHintTextColor(p.textSecondary)
            composerCard.setColors(p.composerBg, p.border)
        }

        val plusKey = "${p.textPrimary}|${MiloL10n.isEnglish}"
        if (lastPlusIconKey != plusKey) {
            lastPlusIconKey = plusKey
            plusBtn.contentDescription = L("添加附件", "Add attachment")
            plusIcon.setImageDrawable(AppIconDrawable(AppIcon.PLUS, p.textPrimary, dpF(1.9f)))
        }
        val triggerText = AppStore.composerModelTriggerText(cfg)
        val triggerKey = "${cfg.providerName}|${p.isDark}|${p.textPrimary}|$triggerText"
        if (lastAppliedModelTriggerKey != triggerKey) {
            lastAppliedModelTriggerKey = triggerKey
            inlineModelTrigger.setCapsuleColor(p.bgElevated)
            inlineModelTrigger.logoView.setImageDrawable(ProviderLogoDrawable(cfg.providerName, p.textPrimary))
            inlineModelTrigger.setModelLabel(triggerText, cfg.providerName, cfg.modelName)
            inlineModelTrigger.labelView.setTextColor(p.textPrimary)
            inlineModelTrigger.chevronView.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_DOWN, p.textMuted, dpF(1.8f)))
        }
        inlineContextTrigger.background = null
        applyVoiceVisualState()

        rebuildComposerChips()
        bindSubagentsTrack()
        bindQueuedPromptsOverlay()
        updateContextWindowVisual()
        updateActionButtonVisual()
        updateSlashCommandPalette()
    }

    private fun cancelComposerDictation() {
        if (!dictation.cancel()) return
        speechController.cancelListening()
        applyVoiceVisualState()
    }

    private fun applyVoiceVisualState() {
        val p = AppStore.palette
        val voiceKey = "$isVoiceListening|${p.textPrimary}|${MiloL10n.isEnglish}"
        if (lastVoiceIconKey != voiceKey) {
            lastVoiceIconKey = voiceKey
            if (isVoiceListening) {
                micIcon.setImageDrawable(AppIconDrawable(AppIcon.MIC, p.danger, dpF(1.9f)))
                micBtn.contentDescription = L("停止语音输入", "Stop voice input")
            } else {
                micIcon.setImageDrawable(AppIconDrawable(AppIcon.MIC, p.textPrimary, dpF(1.85f)))
                micBtn.contentDescription = L("语音输入", "Voice input")
            }
        }
        updateActionButtonVisual()
    }

    private fun bindQueuedPromptsOverlay() {
        val p = AppStore.palette
        val subPage = if (isPushedWorkspace) AppStore.chatSubPage else ChatSubPage.CHAT
        val viewingProj = if (isPushedWorkspace) AppStore.viewingProjectId else null
        val session = targetChatSession()
        val showQueue = subPage == ChatSubPage.CHAT && viewingProj == null && !session.isArchived && !session.isLocked && session.queuedPrompts.isNotEmpty()
        if (!showQueue) {
            isQueuedPromptsExpanded = false
            lastQueuedSessionId = null
            if (queuedPromptsCard.visibility != View.GONE) {
                queuedPromptsCard.visibility = View.GONE
                lastBoundQueuedCount = 0
                lastQueuedPromptsSig = ""
                updateListPadding()
                syncFloatingComposerOverlays()
            }
            return
        }

        if (lastQueuedSessionId != session.id || session.queuedPrompts.size <= 1) {
            isQueuedPromptsExpanded = false
            lastQueuedSessionId = session.id
        }

        val queueSig = buildString {
            append(session.id).append('|')
            append(isQueuedPromptsExpanded).append('|')
            append(p.isDark).append('|').append(p.bgSurface).append('|').append(p.accent).append('|')
            append(AppStore.midTurnSendMode.ordinal).append('|').append(MiloL10n.isEnglish).append('|')
            session.queuedPrompts.forEach { q ->
                append(q.id).append(':').append(q.text.hashCode()).append(':').append(q.isLockedDispatched).append(':').append(q.attachments.size).append(',')
            }
        }
        queuedPromptsCard.visibility = View.VISIBLE
        queuedPromptsCard.alpha = composerWrapper.alpha
        if (queueSig == lastQueuedPromptsSig && queuedPromptsList.childCount > 0) {
            return
        }
        lastQueuedPromptsSig = queueSig
        queuedPromptsCard.background = roundedBg(
            fillColor = p.bgSurface,
            radiusPx = dpF(16f),
            strokeWidthPx = dp(0.75f).coerceAtLeast(1),
            strokeColor = p.borderStrong,
        )
        queuedPromptsList.removeAllViews()

        val totalCount = session.queuedPrompts.size
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(2f))
        }
        header.addView(
            TextView(context).apply {
                text = L("待执行队列 ($totalCount)", "Queue ($totalCount)")
                textSize = 12f
                typeface = fontSemibold
                setTextColor(p.textSecondary)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            TextView(context).apply {
                text = if (AppStore.midTurnSendMode == MidTurnSendMode.STEER) {
                    L("当前默认：引导", "Default: Steer")
                } else {
                    L("当前默认：排队", "Default: Queue")
                }
                textSize = 12f
                typeface = fontRegular
                setTextColor(p.textMuted)
            },
        )
        queuedPromptsList.addView(header)

        val visibleItems = ChatQueuePresentationMath.visibleItems(session.queuedPrompts, isQueuedPromptsExpanded)
        val rowsHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        visibleItems.forEachIndexed { idx, q ->
            val labelText = q.text.trim().ifEmpty {
                L(
                    "[附件] ${q.attachments.firstOrNull()?.name.orEmpty()}",
                    "[Attachment] ${q.attachments.firstOrNull()?.name.orEmpty()}",
                )
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(44f)
            }
            row.addView(
                TextView(context).apply {
                    text = if (totalCount > 1) "${idx + 1}. $labelText" else "• $labelText"
                    textSize = 13.5f
                    typeface = fontRegular
                    setTextColor(p.textPrimary)
                    maxLines = if (isQueuedPromptsExpanded) 2 else 1
                    ellipsize = TextUtils.TruncateAt.END
                    contentDescription = L(
                        "第 ${idx + 1} 条排队消息：$labelText",
                        "Queued item ${idx + 1}: $labelText",
                    )
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) },
            )

            val steerTouchBox = FrameLayout(context).apply {
                minimumWidth = dp(44f)
                minimumHeight = dp(44f)
                isClickable = true
                isFocusable = true
                contentDescription = L(
                    "将第 ${idx + 1} 条转为实时引导：$labelText",
                    "Promote queued item ${idx + 1} to live steer: $labelText",
                )
                applyPressFeedback(p, isCircle = false)
                addView(
                    TextView(context).apply {
                        text = L("引导", "Steer")
                        textSize = 12.5f
                        typeface = fontMedium
                        setTextColor(p.accent)
                        background = roundedBg(
                            fillColor = p.accentSoft,
                            radiusPx = dpF(10f),
                            strokeWidthPx = dp(0.5f).coerceAtLeast(1),
                            strokeColor = ColorUtils.setAlphaComponent(p.accent, 80),
                        )
                        setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                    },
                    FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
                )
                setOnClickListener { btn ->
                    if (!AppStore.promoteSessionQueuedPromptToSteer(session.id, q.id)) {
                        HapticsEngine.destructiveWarning(btn)
                        MiloToast.show(
                            context,
                            AppStore.consumeLastToastMessage()?.takeIf { it.isNotBlank() }
                                ?: L("当前无法转为实时引导", "Cannot promote to steer right now"),
                        )
                    }
                }
            }
            row.addView(
                steerTouchBox,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(44f)),
            )

            val removeBtn = FrameLayout(context).apply {
                minimumWidth = dp(44f)
                minimumHeight = dp(44f)
                isClickable = true
                isFocusable = true
                contentDescription = L(
                    "移除第 ${idx + 1} 条排队消息：$labelText",
                    "Remove queued item ${idx + 1}: $labelText",
                )
                applyPressFeedback(p, isCircle = true)
                setOnClickListener { btn ->
                    if (!AppStore.removeSessionQueuedPrompt(session.id, q.id)) {
                        HapticsEngine.destructiveWarning(btn)
                        MiloToast.show(context, AppStore.consumeLastToastMessage() ?: L("当前无法移除", "Cannot remove right now"))
                    }
                }
                addView(
                    ImageView(context).apply {
                        setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textSecondary, dpF(1.8f)))
                    },
                    FrameLayout.LayoutParams(dp(14f), dp(14f), Gravity.CENTER),
                )
            }
            row.addView(
                removeBtn,
                LinearLayout.LayoutParams(dp(44f), dp(44f)),
            )
            rowsHost.addView(row)
        }

        if (isQueuedPromptsExpanded && visibleItems.size > 3) {
            val scroll = MaxHeightScrollView(context, dp(220f)).apply {
                isVerticalScrollBarEnabled = true
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(rowsHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            queuedPromptsList.addView(
                scroll,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        } else {
            queuedPromptsList.addView(
                rowsHost,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        }

        val toggleTitle = ChatQueuePresentationMath.toggleLabel(totalCount, isQueuedPromptsExpanded, MiloL10n.isEnglish)
        if (toggleTitle != null) {
            val toggleDivider = View(context).apply {
                setBackgroundColor(p.border)
            }
            queuedPromptsList.addView(
                toggleDivider,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(0.75f).coerceAtLeast(1)).apply {
                    topMargin = dp(2f)
                },
            )
            val toggleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(44f)
                isClickable = true
                isFocusable = true
                contentDescription = if (isQueuedPromptsExpanded) {
                    L("收起待执行队列，当前共 $totalCount 条", "Collapse queue of $totalCount items")
                } else {
                    L("查看全部 $totalCount 条排队消息，剩余 ${totalCount - 1} 条已折叠", "View all $totalCount queued items, ${totalCount - 1} collapsed")
                }
                applyPressFeedback(p, isCircle = false)
                setOnClickListener {
                    isQueuedPromptsExpanded = !isQueuedPromptsExpanded
                    bindQueuedPromptsOverlay()
                    updateListPadding()
                    syncFloatingComposerOverlays()
                }
            }
            toggleRow.addView(
                TextView(context).apply {
                    text = toggleTitle
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.accent)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            toggleRow.addView(
                ImageView(context).apply {
                    setImageDrawable(
                        AppIconDrawable(
                            if (isQueuedPromptsExpanded) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN,
                            p.textSecondary,
                            dpF(1.8f),
                        ),
                    )
                },
                LinearLayout.LayoutParams(dp(15f), dp(15f)),
            )
            queuedPromptsList.addView(
                toggleRow,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        }

        if (lastBoundQueuedCount != session.queuedPrompts.size) {
            lastBoundQueuedCount = session.queuedPrompts.size
            updateListPadding()
        }
        syncFloatingComposerOverlays()
    }

    private fun bindSubagentsTrack() {
        val subPage = if (isPushedWorkspace) AppStore.chatSubPage else ChatSubPage.CHAT
        val viewingProj = if (isPushedWorkspace) AppStore.viewingProjectId else null
        val session = targetChatSession()
        val showTrack = subPage == ChatSubPage.CHAT && viewingProj == null
        val parent = if (showTrack) AppStore.parentSessionFor(session) else null
        val subagents = if (showTrack) AppStore.subagentsForParent(session.id) else emptyList()
        composerSubagentsTrackView.bind(
            currentSession = session,
            parentSession = parent,
            subagents = subagents,
            visibleInCurrentPage = showTrack,
        )
        val nextVisible = composerSubagentsTrackView.hasVisiblePills
        if (lastKnownTrackVisible != nextVisible) {
            lastKnownTrackVisible = nextVisible
            updateListPadding()
        }
        composerSubagentsTrackView.alpha = composerWrapper.alpha
        syncFloatingComposerOverlays()
    }

    private fun updateContextWindowVisual() {
        val nowMs = SystemClock.uptimeMillis()
        if (AppStore.isDispatchingStreamingTick && nowMs - lastContextRingUpdateMs < 350L) {
            return
        }
        lastContextRingUpdateMs = nowMs
        val p = AppStore.palette
        val draft = composerInput.text?.toString().orEmpty()
        val breakdown = AppStore.computeActiveContextBreakdown(
            draftText = draft,
            stagedAttachmentCount = stagedAttachments.size,
            targetSessionId = activeConfigSessionId(),
        )
        val ringColor = when {
            breakdown.usageFraction >= 0.88f -> p.danger
            breakdown.usageFraction >= 0.65f -> p.warning
            else -> p.accent
        }
        val trackColor = ColorUtils.setAlphaComponent(p.textMuted, if (p.isDark) 76 else 52)
        val percent = (breakdown.usageFraction * 100).toInt().coerceIn(0, 100)
        inlineContextTrigger.contentDescription = L("上下文用量，已使用 $percent%", "Context usage, $percent% used")
        contextRingView.update(breakdown.usageFraction, trackColor, ringColor)
    }

    private fun updateActionButtonVisual() {
        val p = AppStore.palette
        val hasContent = !composerInput.text.isNullOrBlank() || stagedAttachments.isNotEmpty()
        val isRunning = !(isPushedWorkspace && AppStore.viewingProjectId != null) &&
            AppStore.isSessionOrChildRunning(targetChatSession())
        val showRunningOverrides = isRunning && hasContent
        midTurnAltBtn.visibility = if (showRunningOverrides) View.VISIBLE else View.GONE
        runningStopBtn.visibility = if (showRunningOverrides) View.VISIBLE else View.GONE
        micBtn.visibility = if (dictation.showMic(hasContent, isRunning)) View.VISIBLE else View.GONE
        if (showRunningOverrides) {
            midTurnAltBtn.text = if (AppStore.midTurnSendMode == MidTurnSendMode.STEER) L("排队", "Queue") else L("引导", "Steer")
            midTurnAltBtn.setTextColor(p.textPrimary)
            midTurnAltBtn.background = android.graphics.drawable.InsetDrawable(roundedBg(p.bgElevated, dpF(16f)), 0, dp(6f), 0, dp(6f))
            midTurnAltBtn.setPadding(dp(9f), 0, dp(9f), 0)
            runningStopBtn.contentDescription = L("停止生成", "Stop generating")
            runningStopBtn.background = android.graphics.drawable.InsetDrawable(circleBg(
                fillColor = p.bgElevated,
                strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            ), dp(5f))
            runningStopIcon.setImageDrawable(AppIconDrawable(AppIcon.STOP, p.danger, dpF(1.85f)))
        }
        when {
            hasContent -> {
                actionCircleBtn.background = android.graphics.drawable.InsetDrawable(circleBg(p.textPrimary), dp(5f))
                actionCircleIcon.setImageDrawable(AppIconDrawable(AppIcon.SEND_UP, p.bgSurface, dpF(2.1f)))
                actionCircleBtn.contentDescription = L("发送消息", "Send message")
            }
            isVoiceListening -> {
                actionCircleBtn.background = android.graphics.drawable.InsetDrawable(circleBg(p.danger), dp(5f))
                actionCircleIcon.setImageDrawable(AppIconDrawable(AppIcon.STOP, 0xFFFFFFFF.toInt(), dpF(1.85f)))
                actionCircleBtn.contentDescription = L("停止语音输入", "Stop voice input")
            }
            isRunning -> {
                actionCircleBtn.background = android.graphics.drawable.InsetDrawable(circleBg(p.textPrimary), dp(5f))
                actionCircleIcon.setImageDrawable(AppIconDrawable(AppIcon.STOP, p.bgSurface, dpF(1.85f)))
                actionCircleBtn.contentDescription = L("停止生成", "Stop generating")
            }
            else -> {
                actionCircleBtn.background = android.graphics.drawable.InsetDrawable(if (p.isDark) {
                    circleBg(p.voiceCircleBg, dp(0.75f).coerceAtLeast(1), p.borderStrong)
                } else {
                    circleBg(p.voiceCircleBg)
                }, dp(5f))
                actionCircleIcon.setImageDrawable(AppIconDrawable(AppIcon.VOICE, 0xFFFFFFFF.toInt(), dpF(1.9f)))
                actionCircleBtn.contentDescription = L("语音输入", "Voice input")
            }
        }
    }

    private fun syncFloatingComposerOverlays() {
        val cardH = composerCard.height.let {
            if (it > 0) it else dp(BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP)
        }
        val wrapperH = composerWrapper.height.let {
            if (it > 0) it else cardH + dp(
                BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP +
                    BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP,
            )
        }
        val collapsedInset =
            (cardH - dpF(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP)).coerceAtLeast(0f) * (1f - morphFraction)
        val composerVisualTopOffset =
            composerWrapper.translationY - wrapperH + dpF(BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP) + collapsedInset
        val trackReserve = if (composerSubagentsTrackView.visibility == View.VISIBLE && composerSubagentsTrackView.hasVisiblePills) {
            composerSubagentsTrackView.collapsedPillHeightPx.toFloat() + dpF(6f)
        } else {
            0f
        }
        val queueReserve = if (queuedPromptsCard.visibility == View.VISIBLE) {
            queuedPromptsCard.height.let { if (it > 0) it.toFloat() else dpF(48f) } + dpF(8f)
        } else {
            0f
        }

        if (composerSubagentsTrackView.visibility == View.VISIBLE) {
            composerSubagentsTrackView.translationY = composerVisualTopOffset - dpF(8f)
        }
        if (queuedPromptsCard.visibility == View.VISIBLE) {
            queuedPromptsCard.translationY = composerVisualTopOffset - dpF(8f) - trackReserve
        }
        if (slashPaletteCard.visibility == View.VISIBLE) {
            slashPaletteCard.translationY = composerVisualTopOffset - dpF(8f) - trackReserve - queueReserve
        }
        if (scrollToBottomBtn.visibility == View.VISIBLE) {
            scrollToBottomBtn.translationY = composerVisualTopOffset - dpF(10f) - trackReserve - queueReserve
        }
        val containerH = mainFrame.height
        if (containerH > 0) {
            val navOnlyAnchor = containerH - lastNavBottom + dpF(4f)
            val compAnchor = containerH + composerVisualTopOffset + dpF(16f)
            val compAlpha = if (composerWrapper.visibility == View.VISIBLE) {
                composerWrapper.alpha.coerceIn(0f, 1f)
            } else {
                0f
            }
            bottomScrimView.featherHeightDp = 24f + 14f * compAlpha
            bottomScrimView.updateAnchorTop(navOnlyAnchor + (compAnchor - navOnlyAnchor) * compAlpha)
            syncEmptyGreetingPosition(
                containerH = containerH,
                composerVisualTopOffset = composerVisualTopOffset,
                trackReserve = trackReserve,
                queueReserve = queueReserve,
            )
        }
    }

    private fun applyEmptyGreetingTransform() {
        emptyGreetingContainer.alpha = (emptyGreetingEntryAlpha * emptyGreetingSpaceAlpha).coerceIn(0f, 1f)
        emptyGreetingContainer.translationY = emptyGreetingSpaceOffsetY + emptyGreetingEntryOffsetY
    }

    private fun syncEmptyGreetingPosition(
        containerH: Int = mainFrame.height,
        composerVisualTopOffset: Float? = null,
        trackReserve: Float = 0f,
        queueReserve: Float = 0f,
    ) {
        if (emptyBackdropView.visibility != View.VISIBLE || containerH <= 0) return
        val resolvedComposerTopOffset = composerVisualTopOffset ?: run {
            val cardH = composerCard.height.let {
                if (it > 0) it else dp(BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP)
            }
            val wrapperH = composerWrapper.height.let {
                if (it > 0) it else cardH + dp(
                    BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP +
                        BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP,
                )
            }
            val collapsedInset =
                (cardH - dpF(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP)).coerceAtLeast(0f) * (1f - morphFraction)
            composerWrapper.translationY - wrapperH + dpF(BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP) + collapsedInset
        }
        val topBoundY = chatTopPadPx().toFloat()
        val bottomBoundY = (containerH + resolvedComposerTopOffset - trackReserve - queueReserve).coerceAtLeast(topBoundY)
        val freeSpan = (bottomBoundY - topBoundY).coerceAtLeast(0f)
        val opticalCenterY = topBoundY + freeSpan * 0.46f
        emptyGreetingSpaceOffsetY = opticalCenterY - containerH * 0.5f

        val contentH = emptyGreetingContainer.height.let { if (it > 0) it.toFloat() else dpF(48f) }
        emptyGreetingSpaceAlpha = when {
            slashPaletteCard.visibility == View.VISIBLE -> 0f
            freeSpan <= contentH + dpF(10f) -> 0f
            freeSpan < contentH + dpF(42f) -> ((freeSpan - (contentH + dpF(10f))) / dpF(32f)).coerceIn(0f, 1f)
            else -> 1f
        }
        applyEmptyGreetingTransform()
    }

    private fun updateEmptyGreetingQuoteText(greeting: EmptyChatGreeting) {
        val availableWidth = (
            (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - dp(64f)
            ).coerceIn(dp(180f), dp(328f)).toFloat()
        emptyGreetingQuoteView.maxWidth = availableWidth.roundToInt()
        val formatted = MiloEmptyGreetingCatalog.formatForDisplayWidth(
            text = greeting.text,
            availableWidthPx = availableWidth,
            measureSingleLineWidth = { s -> emptyGreetingQuoteView.paint.measureText(s) },
        )
        if (emptyGreetingQuoteView.text?.toString() != formatted) {
            emptyGreetingQuoteView.text = formatted
        }
    }

    private fun playEmptyGreetingEntrance() {
        emptyGreetingAnimator?.cancel()
        emptyGreetingEntryAlpha = 0f
        emptyGreetingEntryOffsetY = dpF(6f)
        applyEmptyGreetingTransform()
        emptyGreetingAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MiloMotion.GREETING_MS
            interpolator = MiloMotion.EASE_OUT
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                emptyGreetingEntryAlpha = v
                emptyGreetingEntryOffsetY = dpF(6f) * (1f - v)
                applyEmptyGreetingTransform()
            }
            start()
        }
    }

    private fun bindEmptyGreeting(
        session: ChatSession,
        pal: ThemePalette,
        isEnglish: Boolean,
        fontScale: ChatFontScale,
        forceRoll: Boolean = false,
        animateRoll: Boolean = false,
    ) {
        val nowSlot = GreetingTimeSlot.fromHour(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
        val seqNow = AppStore.emptyGreetingRefreshSeq
        val needsRoll = forceRoll ||
            currentEmptyGreeting == null ||
            lastEmptyGreetingSeq != seqNow ||
            lastBoundChatSessionId != session.id ||
            lastBoundMessageCount > 0 ||
            currentEmptyGreeting?.isEnglishUI != isEnglish ||
            currentEmptyGreeting?.slot != nowSlot

        val greeting = if (needsRoll) {
            val prevText = currentEmptyGreeting?.text
            MiloEmptyGreetingCatalog.pickForNow(
                isEnglish = isEnglish,
                excluding = prevText,
            ).also {
                currentEmptyGreeting = it
                lastEmptyGreetingSeq = seqNow
            }
        } else {
            currentEmptyGreeting!!
        }

        val dampedScale = 1f + (fontScale.scaleFactor - 1f) * 0.45f
        val quoteColor = ColorUtils.setAlphaComponent(pal.textPrimary, if (pal.isDark) 238 else 232)

        emptyGreetingQuoteView.setTextColor(quoteColor)
        if (greeting.isLatinText) {
            emptyGreetingQuoteView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21.5f * dampedScale)
            emptyGreetingQuoteView.letterSpacing = -0.01f
            emptyGreetingQuoteView.setLineSpacing(dpF(7f), 1.0f)
        } else {
            emptyGreetingQuoteView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f * dampedScale)
            emptyGreetingQuoteView.letterSpacing = 0.055f
            emptyGreetingQuoteView.setLineSpacing(dpF(9f), 1.0f)
        }
        updateEmptyGreetingQuoteText(greeting)

        emptyGreetingContainer.contentDescription = greeting.text

        if (needsRoll && animateRoll && isAttachedToWindow && isShown) {
            playEmptyGreetingEntrance()
        } else if (emptyGreetingAnimator?.isRunning != true) {
            emptyGreetingEntryAlpha = 1f
            emptyGreetingEntryOffsetY = 0f
        }
        syncEmptyGreetingPosition()
    }

    fun refreshEmptyGreetingIfShowing(animate: Boolean = false) {
        if (isFrozenForExit) return
        val subPage = if (isPushedWorkspace) AppStore.chatSubPage else ChatSubPage.CHAT
        val viewingProj = if (isPushedWorkspace) AppStore.viewingProjectId else null
        if (subPage != ChatSubPage.CHAT || viewingProj != null) return
        val session = targetChatSession()
        if (session.messages.isNotEmpty()) return
        bindEmptyGreeting(
            session = session,
            pal = AppStore.palette,
            isEnglish = MiloL10n.isEnglish,
            fontScale = AppStore.chatFontScale,
            forceRoll = true,
            animateRoll = animate,
        )
    }

    private fun updateSlashCommandPalette() {
        val isShownTab = composerWrapper.visibility == View.VISIBLE
        val rawInput = composerInput.text?.toString().orEmpty()
        val matched = if (isShownTab && stagedAttachments.isEmpty()) {
            AppStore.matchSlashCommands(rawInput)
        } else {
            emptyList()
        }
        if (matched.isEmpty()) {
            if (slashPaletteCard.visibility != View.GONE) {
                slashPaletteCard.visibility = View.GONE
                updateScrollToBottomBtnVisibility()
                syncFloatingComposerOverlays()
            }
            return
        }
        composerSubagentsTrackView.collapseIfExpanded()

        val p = AppStore.palette
        val cfg = AppStore.currentSessionModelConfig(activeConfigSessionId())
        slashPaletteCard.background = roundedBg(
            fillColor = p.bgSurface,
            radiusPx = dpF(18f),
            strokeWidthPx = dp(0.5f).coerceAtLeast(1),
            strokeColor = p.borderStrong,
        )
        slashPaletteList.removeAllViews()

        matched.forEachIndexed { idx, cmd ->
            val isActiveToggle = (cmd == SlashCommandId.PLAN && cfg.planMode) ||
                (cmd == SlashCommandId.AGENTS && cfg.multiAgentMode) ||
                (cmd == SlashCommandId.FAST && cfg.fastMode)
            val iconTint = if (isActiveToggle) p.accent else p.textSecondary
            val statusText = when {
                cmd == SlashCommandId.PLAN && cfg.planMode -> L("计划模式 · 已开", "Plan Mode · On")
                cmd == SlashCommandId.AGENTS && cfg.multiAgentMode -> L("多 Agent · 已开", "Multi-Agent · On")
                cmd == SlashCommandId.FAST && cfg.fastMode -> L("Fast · 已开", "Fast · On")
                else -> cmd.title
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                if (isActiveToggle) {
                    background = roundedBg(p.accentSoft, dpF(11f))
                }
                setOnClickListener {
                    executeComposerSlashCommand(it, cmd.command)
                }
            }
            row.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(17f), dp(17f)).apply {
                        marginEnd = dp(10f)
                    }
                    setImageDrawable(AppIconDrawable(cmd.icon, iconTint, dpF(1.85f)))
                },
            )
            row.addView(
                TextView(context).apply {
                    text = cmd.command
                    textSize = 13.5f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            row.addView(
                TextView(context).apply {
                    text = statusText
                    textSize = 12.5f
                    typeface = if (isActiveToggle) fontMedium else fontRegular
                    setTextColor(if (isActiveToggle) p.accent else p.textMuted)
                },
            )
            slashPaletteList.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (idx > 0) topMargin = dp(2f)
                },
            )
        }

        slashPaletteCard.visibility = View.VISIBLE
        slashPaletteCard.alpha = composerWrapper.alpha
        updateScrollToBottomBtnVisibility()
        syncFloatingComposerOverlays()
        composerWrapper.post {
            syncFloatingComposerOverlays()
            updateScrollToBottomBtnVisibility()
        }
    }

    private fun executeComposerSlashCommand(anchorOrBtn: View, rawInput: String): Boolean {
        if (!isPushedWorkspace && AppStore.viewingProjectId == null) {
            val root = AppStore.rootStandaloneSession()
            if (AppStore.activeSessionId != root.id) {
                AppStore.selectSession(root.id)
            }
        }
        val outcome = AppStore.executeSlashCommand(
            rawInput = rawInput,
            targetSessionId = activeConfigSessionId(),
            viewingProjectOverride = if (isPushedWorkspace) AppStore.viewingProjectId else null,
        ) ?: return false

        val viewingProjId = if (isPushedWorkspace) AppStore.viewingProjectId else null
        suppressDraftSync = true
        composerInput.setText("")
        suppressDraftSync = false
        AppStore.updateComposerDraftText(activeConfigSessionId(), viewingProjId, "")
        applyComposerTheme()
        handleSlashOutcome(outcome)
        return true
    }

    private fun handleSlashOutcome(outcome: SlashCommandOutcome) {
        if (outcome.openModelSheet) {
            isModelSheetOpen = true
            val targetId = activeConfigSessionId()
            ModelSelectorSheet.show(context, inlineModelTrigger, targetSessionId = targetId) {
                isModelSheetOpen = false
                if (!lastImeAnimating && lastImeFraction == 0f &&
                    composerInput.text.isNullOrEmpty() && !hasComposerExtras()
                ) {
                    manualExpanded = false
                    animateFallbackMorph(0f)
                }
            }
            return
        }
        if (outcome.openScheduleDialog) {
            collapseComposer()
            val preselectedId = if (isPushedWorkspace && AppStore.viewingProjectId != null) {
                null
            } else {
                targetChatSession().id
            }
            MonochromeDialog.showScheduledTaskEditor(
                context = context,
                preselectedSessionId = preselectedId,
            ) { title, prompt, cadence, timeLabel, targetSessionId ->
                val task = AppStore.createScheduledTask(title, prompt, cadence, timeLabel, targetSessionId)
                MiloToast.show(context, L("已创建定时任务「${task.title}」", "Created scheduled task \"${task.title}\""))
            }
            return
        }
        val feedback = outcome.feedback
        val suppressChipFeedback = (outcome.commandId == SlashCommandId.PLAN && activePlanMode()) ||
            (outcome.commandId == SlashCommandId.AGENTS && activeMultiAgentMode())
        if (!feedback.isNullOrBlank() && !suppressChipFeedback) {
            MiloToast.show(context, MiloL10n.localize(feedback))
        }
        if ((outcome.commandId == SlashCommandId.NEW || outcome.commandId == SlashCommandId.FORK) &&
            isPushedWorkspace && AppStore.viewingProjectId != null
        ) {
            collapseComposer()
        }
    }

    private fun viewForSubPage(page: ChatSubPage): View = when (page) {
        ChatSubPage.PROJECTS_HUB -> projectsHubView
        ChatSubPage.PROJECT_OVERVIEW -> projectOverviewView
        ChatSubPage.SCHEDULED_TASKS -> scheduledTasksView
        ChatSubPage.SETTINGS -> viewForSettingsRoute(AppStore.settingsRoute)
        ChatSubPage.CHAT -> chatStageContainer
    }

    private fun subPageShowsComposer(page: ChatSubPage): Boolean = when (page) {
        ChatSubPage.CHAT, ChatSubPage.PROJECT_OVERVIEW -> true
        ChatSubPage.PROJECTS_HUB, ChatSubPage.SCHEDULED_TASKS, ChatSubPage.SETTINGS -> false
    }

    fun onPredictiveBackStarted() {
        val currentPage = AppStore.chatSubPage
        if (currentPage == ChatSubPage.SETTINGS) {
            val curRoute = AppStore.settingsRoute
            val parentRoute = curRoute.parent
            if (parentRoute != null) {
                val under = viewForSettingsRoute(parentRoute).also {
                    it.bindRoute(parentRoute, resetScroll = false)
                }
                val over = viewForSettingsRoute(curRoute)
                navSpring.stop()
                prepareNavTransition(
                    under = under,
                    over = over,
                    underHasComposer = false,
                    overHasComposer = false,
                    settledPage = ChatSubPage.SETTINGS,
                )
                isNavPopTransition = true
                isPredictiveBackActive = true
                applyNavDepth(1f)
                return
            }
        }
        val targetUnderPage = when (currentPage) {
            ChatSubPage.CHAT -> {
                val curSession = AppStore.activeSession()
                if (AppStore.parentSessionFor(curSession) != null) return
                val parentProjId = curSession.projectId ?: return
                val parentProj = AppStore.projects.firstOrNull { it.id == parentProjId } ?: return
                projectOverviewView.bind(parentProj)
                ChatSubPage.PROJECT_OVERVIEW
            }
            ChatSubPage.PROJECT_OVERVIEW -> {
                if (!AppStore.returnToProjectsHubOnBack) return
                projectsHubView.refresh()
                ChatSubPage.PROJECTS_HUB
            }
            ChatSubPage.PROJECTS_HUB, ChatSubPage.SCHEDULED_TASKS, ChatSubPage.SETTINGS -> {
                bindChatStageContent()
                ChatSubPage.CHAT
            }
        }
        val under = viewForSubPage(targetUnderPage)
        val over = viewForSubPage(currentPage)
        navSpring.stop()
        prepareNavTransition(
            under = under,
            over = over,
            underHasComposer = subPageShowsComposer(targetUnderPage),
            overHasComposer = subPageShowsComposer(currentPage),
            settledPage = currentPage,
        )
        isPredictiveBackActive = true
        applyNavDepth(1f)
    }

    fun onPredictiveBackProgressed(progress: Float) {
        if (!isPredictiveBackActive) return
        val targetDepth = (1f - progress * 0.88f).coerceIn(0.05f, 1f)
        applyNavDepth(targetDepth)
    }

    fun onPredictiveBackCancelled() {
        if (!isPredictiveBackActive) return
        isPredictiveBackActive = false
        enableNavLayers()
        navSpring.animateTo(currentNavDepth * 1000f, 1000f)
    }

    private fun enableNavLayers() {
        if (!navLayersActive) {
            navLayersActive = true
            transitionUnderView?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            transitionOverView?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun releaseNavLayers() {
        if (navLayersActive) {
            navLayersActive = false
            transitionUnderView?.setLayerType(View.LAYER_TYPE_NONE, null)
            transitionOverView?.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun prepareNavTransition(
        under: View,
        over: View,
        underHasComposer: Boolean,
        overHasComposer: Boolean,
        settledPage: ChatSubPage,
    ) {
        releaseNavLayers()
        transitionUnderView = under
        transitionOverView = over
        underShowsComposer = underHasComposer
        overShowsComposer = overHasComposer
        settledTargetPage = settledPage

        listOf(
            projectsHubView,
            scheduledTasksView,
            settingsEvenView,
            settingsOddView,
            projectOverviewView,
            chatStageContainer,
        ).forEach { v ->
            if (v !== under && v !== over) {
                v.visibility = View.GONE
                v.translationX = 0f
                v.alpha = 1f
            }
        }
        under.visibility = View.VISIBLE
        navDimScrimView.bringToFront()
        chatEdgeShadowView.bringToFront()
        over.bringToFront()
        enableNavLayers()
    }

    private fun applyNavDepth(depth: Float) {
        val d = depth.coerceIn(0f, 1f)
        currentNavDepth = d
        val under = transitionUnderView ?: return
        val over = transitionOverView ?: return
        val w = messageContainer.width.toFloat().let {
            if (it > 0f) it else resources.displayMetrics.widthPixels.toFloat()
        }

        under.visibility = View.VISIBLE
        under.translationX = -w * 0.28f * d
        under.alpha = 1f - 0.16f * d
        if (isNavPopTransition && under is SettingsView) {
            under.setLatchedSelectionProgress(d)
        }

        navDimScrimView.visibility = View.VISIBLE
        navDimScrimView.alpha = (if (AppStore.palette.isDark) 0.22f else 0.06f) * d

        val childTx = w * (1f - d)
        over.visibility = View.VISIBLE
        over.translationX = childTx
        over.alpha = 1f

        chatEdgeShadowView.visibility = View.VISIBLE
        chatEdgeShadowView.translationX = childTx - dpF(16f)
        chatEdgeShadowView.alpha = ((1f - d) * 1.4f).coerceIn(0f, 1f) * (d * 6f).coerceIn(0f, 1f)

        val compAlpha = when {
            underShowsComposer && overShowsComposer -> 1f
            !underShowsComposer && !overShowsComposer -> 0f
            overShowsComposer -> d
            else -> 1f - d
        }
        if (compAlpha <= 0.01f) {
            composerWrapper.visibility = View.GONE
            composerWrapper.alpha = 0f
            composerSubagentsTrackView.visibility = View.GONE
            composerSubagentsTrackView.alpha = 0f
            queuedPromptsCard.visibility = View.GONE
            queuedPromptsCard.alpha = 0f
            slashPaletteCard.visibility = View.GONE
        } else {
            composerWrapper.visibility = View.VISIBLE
            composerWrapper.alpha = compAlpha
            if (composerSubagentsTrackView.hasVisiblePills) {
                composerSubagentsTrackView.visibility = View.VISIBLE
                composerSubagentsTrackView.alpha = compAlpha
            } else {
                composerSubagentsTrackView.visibility = View.GONE
            }
            if (targetChatSession().queuedPrompts.isNotEmpty() && (!isPushedWorkspace || AppStore.viewingProjectId == null)) {
                queuedPromptsCard.visibility = View.VISIBLE
                queuedPromptsCard.alpha = compAlpha
            } else {
                queuedPromptsCard.visibility = View.GONE
            }
            if (slashPaletteCard.visibility == View.VISIBLE) {
                slashPaletteCard.alpha = compAlpha
            }
        }
        syncFloatingComposerOverlays()
    }

    private fun applyNavSettled(activePage: ChatSubPage) {
        val activeView = viewForSubPage(activePage)
        transitionUnderView = null
        transitionOverView = null
        settledTargetPage = activePage
        currentNavDepth = 1f
        listOf(
            projectsHubView,
            scheduledTasksView,
            settingsEvenView,
            settingsOddView,
            projectOverviewView,
            chatStageContainer,
        ).forEach { v ->
            if (v === activeView) {
                v.visibility = View.VISIBLE
                v.translationX = 0f
                v.alpha = 1f
            } else {
                v.visibility = View.GONE
                v.translationX = 0f
                v.alpha = 1f
            }
        }
        navDimScrimView.visibility = View.GONE
        navDimScrimView.alpha = 0f
        chatEdgeShadowView.visibility = View.GONE

        val showComp = subPageShowsComposer(activePage)
        composerWrapper.visibility = if (showComp) View.VISIBLE else View.GONE
        composerWrapper.alpha = if (showComp) 1f else 0f
        val showTrack = showComp && composerSubagentsTrackView.hasVisiblePills
        composerSubagentsTrackView.visibility = if (showTrack) View.VISIBLE else View.GONE
        composerSubagentsTrackView.alpha = if (showTrack) 1f else 0f
        val showQueue = showComp && (!isPushedWorkspace || AppStore.viewingProjectId == null) &&
            targetChatSession().queuedPrompts.isNotEmpty()
        queuedPromptsCard.visibility = if (showQueue) View.VISIBLE else View.GONE
        queuedPromptsCard.alpha = if (showQueue) 1f else 0f
        if (!showComp) {
            composerSubagentsTrackView.collapseIfExpanded()
            queuedPromptsCard.visibility = View.GONE
            slashPaletteCard.visibility = View.GONE
        } else if (slashPaletteCard.visibility == View.VISIBLE) {
            slashPaletteCard.alpha = 1f
        }
        syncFloatingComposerOverlays()
    }

    private fun buildRenderItemForMessage(
        session: ChatSession,
        msg: ChatMessage,
        streamingAsstId: String?,
        hasValidPrompt: Boolean = false,
        activeSearch: String?,
        isDark: Boolean,
        isEnglish: Boolean,
        fontScale: ChatFontScale,
        wrapCode: Boolean,
        userBubbleColor: Int,
        accentColor: Int,
    ): ChatRenderItem {
        val matchQuery = if (msg.id == highlightMessageId) activeSearch else null
        val isStreaming = msg.id == streamingAsstId
        val displayedForExpand = if (isStreaming && streamingPacerMsgId == msg.id) {
            val end = streamingDisplayedLen.coerceIn(0, msg.text.length)
            if (end >= msg.text.length) msg.text else msg.text.substring(0, end)
        } else {
            msg.text
        }
        val visibleStepsForExpand = filterDisplayProcessSteps(msg.processSteps)
        val isProcessExpanded = resolveEffectiveProcessExpanded(
            isStreaming = isStreaming,
            displayedText = displayedForExpand,
            thinkingRaw = msg.thinkingText?.trim().orEmpty(),
            steps = visibleStepsForExpand.filter { it.afterTextOffset == null || (it.afterTextOffset ?: 0) <= 0 },
            manuallyExpanded = expandedProcessMsgIds.contains(msg.id),
            manuallyCollapsedLive = collapsedLiveProcessMsgIds.contains(msg.id),
        )
        val expandedGroupsForMsg = if (expandedToolGroupKeys.isEmpty()) {
            emptySet()
        } else {
            expandedToolGroupKeys.filter { it.startsWith("${msg.id}#") }.toSet()
        }
        val collapsedLiveGroupsForMsg = if (collapsedLiveToolGroupKeys.isEmpty()) {
            emptySet()
        } else {
            collapsedLiveToolGroupKeys.filter { it.startsWith("${msg.id}#") }.toSet()
        }
        val streamStartUptimeMs = if (isStreaming) {
            streamStartUptimeByMsgId.getOrPut(msg.id) { SystemClock.uptimeMillis() }
        } else {
            0L
        }
        return ChatRenderItem(
            message = msg,
            canRegenerate = !msg.isUser && !isStreaming && !session.isArchived && !session.isLocked && hasValidPrompt,
            resolvedFallbackProvider = session.providerName,
            resolvedFallbackModel = session.modelName,
            isStreaming = isStreaming,
            processExpanded = isProcessExpanded,
            expandedToolGroupKeys = expandedGroupsForMsg,
            collapsedLiveGroupKeys = collapsedLiveGroupsForMsg,
            streamStartUptimeMs = streamStartUptimeMs,
            isDark = isDark,
            isEnglish = isEnglish,
            fontScale = fontScale,
            codeWordWrap = wrapCode,
            userBubbleColor = userBubbleColor,
            accentColor = accentColor,
            highlightQuery = matchQuery,
        )
    }

    private fun submitMessagesToAdapter(session: ChatSession = targetChatSession(), forceReset: Boolean = false) {
        val pal = AppStore.palette
        val isDark = pal.isDark
        val isEnglish = MiloL10n.isEnglish
        val userBubbleColor = pal.userChatBubble
        val accentColor = pal.accent
        val fontScale = AppStore.chatFontScale
        val wrapCode = AppStore.codeWordWrap
        val activeSearch = inChatSearchInput.text?.toString()
        val streamingAsstId = resolveStreamingAssistantId(session)
        var hasValidPrompt = false
        val renderItems = session.messages.map { msg ->
            if (msg.isUser) hasValidPrompt = msg.text.isNotBlank() || msg.attachments.isNotEmpty()
            buildRenderItemForMessage(
                session = session,
                msg = msg,
                streamingAsstId = streamingAsstId,
                hasValidPrompt = hasValidPrompt,
                activeSearch = activeSearch,
                isDark = isDark,
                isEnglish = isEnglish,
                fontScale = fontScale,
                wrapCode = wrapCode,
                userBubbleColor = userBubbleColor,
                accentColor = accentColor,
            )
        }
        messagesAdapter.submit(renderItems, forceReset = forceReset)
    }

    private fun bindChatStageContent() {
        val session = targetChatSession()
        val readOnly = session.isLocked || session.isArchived
        val readOnlyChanged = lastBoundReadOnly != readOnly
        lastBoundReadOnly = readOnly
        val pal = AppStore.palette
        val isDark = pal.isDark
        val isEnglish = MiloL10n.isEnglish
        val userBubbleColor = pal.userChatBubble
        val accentColor = pal.accent
        val fontScale = AppStore.chatFontScale
        val wrapCode = AppStore.codeWordWrap
        if (session.messages.isEmpty()) {
            stopStreamPacer()
            userDetachedFromBottomDuringStream = false
            if (lastBoundChatSessionId != session.id || lastBoundMessageCount != 0 || !hasSeededTurnHaptics) {
                // An empty chat has no history. Cancel any previous conversation's
                // timers and let the first real reply be observed as a live turn.
                turnHapticOrchestrator.reset()
                hasSeededTurnHaptics = true
            }
            if (lastBoundChatSessionId != session.id) {
                animatedEntryMsgIds.clear()
            }
            recyclerView.visibility = View.GONE
            emptyBackdropView.visibility = View.VISIBLE
            val shouldAnimateEmptyRoll = hasRenderedOnce && (
                lastBoundMessageCount > 0 ||
                    (lastBoundChatSessionId != null && lastBoundChatSessionId != session.id) ||
                    (lastEmptyGreetingSeq != -1 && lastEmptyGreetingSeq != AppStore.emptyGreetingRefreshSeq)
                )
            bindEmptyGreeting(
                session = session,
                pal = pal,
                isEnglish = isEnglish,
                fontScale = fontScale,
                forceRoll = false,
                animateRoll = shouldAnimateEmptyRoll,
            )
            messagesAdapter.submit(emptyList(), forceReset = true)
            lastBoundChatSessionId = session.id
            lastBoundMessageCount = 0
            lastBoundMessageSeq = session.messageSeq
            lastBoundRenderRevision = session.renderRevision
            lastBoundIsRunning = session.isRunning
            lastBoundIsDark = isDark
            lastBoundIsEnglish = isEnglish
            lastBoundFontScale = fontScale
            lastBoundCodeWordWrap = wrapCode
            lastBoundUserBubbleColor = userBubbleColor
            lastBoundAccentColor = accentColor
            syncTopScrimScrollAlpha()
            updateScrollToBottomBtnVisibility()
        } else {
            val sessionChanged = lastBoundChatSessionId != session.id
            if (sessionChanged) {
                userDetachedFromBottomDuringStream = false
                animatedEntryMsgIds.clear()
                session.messages.forEach { animatedEntryMsgIds.add(it.id) }
            } else if (lastBoundMessageCount == -1) {
                session.messages.forEach { animatedEntryMsgIds.add(it.id) }
            }
            val settingsChanged = lastBoundIsDark != isDark ||
                lastBoundIsEnglish != isEnglish ||
                lastBoundFontScale != fontScale ||
                lastBoundCodeWordWrap != wrapCode ||
                lastBoundUserBubbleColor != userBubbleColor ||
                lastBoundAccentColor != accentColor
            val countGrew = !sessionChanged && session.messages.size > lastBoundMessageCount
            if (countGrew && session.messages.lastOrNull()?.isUser == true) {
                userDetachedFromBottomDuringStream = false
            }
            val contentMutated = sessionChanged ||
                readOnlyChanged ||
                session.messages.size != lastBoundMessageCount ||
                session.messageSeq != lastBoundMessageSeq ||
                session.renderRevision != lastBoundRenderRevision ||
                lastBoundIsRunning != session.isRunning ||
                settingsChanged

            val streamingAsstIdNow = resolveStreamingAssistantId(session)
            val streamingAsstMsg = streamingAsstIdNow?.let { sid ->
                session.messages.lastOrNull { it.id == sid }
            }
            if (sessionChanged || !hasSeededTurnHaptics) {
                turnHapticOrchestrator.reset()
                for (m in session.messages) {
                    if (!m.isUser) {
                        val isMsgRunning = session.isRunning && m.id == streamingAsstIdNow
                        turnHapticOrchestrator.seedExistingTurn(buildSessionTurnHapticSnapshot(m, isMsgRunning))
                    }
                }
                hasSeededTurnHaptics = true
            } else {
                if (streamingAsstMsg != null) {
                    val tracked = turnHapticOrchestrator.isTracking(streamingAsstMsg.id)
                    // Regeneration can reuse a historical ID. Only a new running
                    // state can restart it, never an old cached connection signal.
                    if (!tracked || !lastBoundIsRunning) {
                        turnHapticOrchestrator.trackTurn(
                            turnId = streamingAsstMsg.id,
                            preConnected = !tracked && AppStore.hasRecentModelConnected(streamingAsstMsg.id),
                        )
                    }
                }
                for (m in session.messages) {
                    if (!m.isUser && turnHapticOrchestrator.needsSnapshot(m.id)) {
                        val isMsgRunning = session.isRunning && m.id == streamingAsstIdNow
                        turnHapticOrchestrator.onTurnSnapshot(buildSessionTurnHapticSnapshot(m, isMsgRunning))
                    }
                }
            }
            if (streamingAsstMsg == null) {
                stopStreamPacer()
                if (!session.isRunning) {
                    session.messages.forEach { streamStartUptimeByMsgId.remove(it.id) }
                }
            } else {
                streamStartUptimeByMsgId.getOrPut(streamingAsstMsg.id) { SystemClock.uptimeMillis() }
                if (streamingPacerMsgId != streamingAsstMsg.id) {
                    streamingPacerMsgId = streamingAsstMsg.id
                    streamingDisplayedLen = if (sessionChanged) streamingAsstMsg.text.length else 0
                } else if (streamingDisplayedLen > streamingAsstMsg.text.length) {
                    streamingDisplayedLen = streamingAsstMsg.text.length
                }
            }

            val prevBoundCount = lastBoundMessageCount
            val activeHereForJump = if (isPushedWorkspace) AppStore.isPushedSubPageActive else !AppStore.isPushedSubPageActive
            val seqTriggeredEntry = activeHereForJump &&
                lastConsumedEntryScrollSeq != AppStore.sessionEntryScrollSeq &&
                session.id == AppStore.activeSessionId
            if (activeHereForJump) {
                lastConsumedEntryScrollSeq = AppStore.sessionEntryScrollSeq
            }
            val entryPin = forceBottomOnNextBind || seqTriggeredEntry
            forceBottomOnNextBind = false
            val hasPendingTargetJump = isInChatSearchOpen || (activeHereForJump && AppStore.hasPendingInChatSearchFor(session.id))

            emptyBackdropView.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
            if (contentMutated) {
                // In-place streaming tail fast-path: when only the active tail assistant message updated
                // on a streaming tick (same message count & tail ID), patch the mounted ViewHolder directly
                // without rebuilding the entire ChatRenderItem list or running DiffUtil!
                val tailUpdatedInPlace = !sessionChanged &&
                    !readOnlyChanged &&
                    !settingsChanged &&
                    lastBoundIsRunning == session.isRunning &&
                    session.messages.size == lastBoundMessageCount &&
                    streamingAsstMsg != null &&
                    session.messages.lastOrNull()?.id == streamingAsstMsg.id &&
                    messagesAdapter.itemCount == session.messages.size &&
                    (AppStore.isDispatchingStreamingTick || AppStore.lastStreamingMessageId == streamingAsstMsg.id) &&
                    run {
                        val tailRenderItem = buildRenderItemForMessage(
                            session = session,
                            msg = streamingAsstMsg,
                            streamingAsstId = streamingAsstIdNow,
                            activeSearch = inChatSearchInput.text?.toString(),
                            isDark = isDark,
                            isEnglish = isEnglish,
                            fontScale = fontScale,
                            wrapCode = wrapCode,
                            userBubbleColor = userBubbleColor,
                            accentColor = accentColor,
                        )
                        messagesAdapter.tryPatchStreamingTailInPlace(tailRenderItem, recyclerView)
                    }
                if (!tailUpdatedInPlace) {
                    submitMessagesToAdapter(session = session, forceReset = sessionChanged || settingsChanged)
                }
            }
            if (streamingAsstMsg != null && streamingDisplayedLen < streamingAsstMsg.text.length) {
                scheduleStreamPacerFrame()
            }
            lastBoundChatSessionId = session.id
            lastBoundMessageCount = session.messages.size
            lastBoundMessageSeq = session.messageSeq
            lastBoundRenderRevision = session.renderRevision
            lastBoundIsRunning = session.isRunning
            lastBoundIsDark = isDark
            lastBoundIsEnglish = isEnglish
            lastBoundFontScale = fontScale
            lastBoundCodeWordWrap = wrapCode
            lastBoundUserBubbleColor = userBubbleColor
            lastBoundAccentColor = accentColor

            if (isInChatSearchOpen && contentMutated && !sessionChanged) {
                updateInChatSearchMatches(preserveCursor = true)
            }
            val lastIdx = session.messages.lastIndex
            if (hasPendingTargetJump) {
                cancelBottomPinLatch()
            } else if (lastIdx >= 0) {
                val lm = recyclerView.layoutManager as? LinearLayoutManager
                val lastVis = lm?.findLastVisibleItemPosition() ?: RecyclerView.NO_POSITION
                val lastMsg = session.messages[lastIdx]
                val isFreshEmptyPlaceholder = countGrew &&
                    session.isRunning &&
                    !lastMsg.isUser &&
                    lastMsg.text.isEmpty() &&
                    lastMsg.thinkingText.isNullOrEmpty() &&
                    lastMsg.processSteps.isEmpty()
                val isColdOrEntryLoad = sessionChanged || entryPin || prevBoundCount <= 0
                if (isColdOrEntryLoad) {
                    clearChatSendStage()
                }
                val isSendStageActive = sendStageUserMsgId != null && !isColdOrEntryLoad
                val needsFullPin = !isSendStageActive && ChatScrollMath.shouldFullPinToBottomOnBind(
                    itemCount = session.messages.size,
                    hasTargetJump = false,
                    contextChanged = sessionChanged,
                    forceEntryPin = entryPin,
                    previousItemCount = prevBoundCount,
                    countGrew = countGrew,
                    lastItemIsFromUser = lastMsg.isUser,
                    isFreshEmptyPlaceholder = isFreshEmptyPlaceholder,
                    userDetachedFromBottom = userDetachedFromBottomDuringStream,
                )
                when {
                    isSendStageActive -> {
                        if (!userDetachedFromBottomDuringStream) {
                            recyclerView.post {
                                if (isAttachedToWindow && !isFrozenForExit && sendStageUserMsgId != null) {
                                    syncChatSendStage(allowGlide = needsSendStageGlide)
                                }
                            }
                        }
                    }
                    needsFullPin -> {
                        userDetachedFromBottomDuringStream = false
                        if (isColdOrEntryLoad) {
                            entryBottomLatchDeadlineMs = SystemClock.uptimeMillis() + 550L
                        }
                        if (isColdOrEntryLoad || (countGrew && lastMsg.isUser) || lastVis < lastIdx) {
                            lm?.scrollToPositionWithOffset(lastIdx, ChatScrollMath.BOTTOM_PIN_OFFSET_PX)
                        }
                        requestSameFramePinToBottom(anchoredToTurn = false)
                    }
                    !userDetachedFromBottomDuringStream && countGrew -> {
                        requestSameFramePinToBottom(anchoredToTurn = true)
                    }
                    !userDetachedFromBottomDuringStream && session.isRunning && contentMutated -> {
                        requestSameFramePinToBottom(anchoredToTurn = true)
                    }
                }
            }
            syncTopScrimScrollAlpha()
            updateScrollToBottomBtnVisibility()
        }
    }

    private fun syncTopScrimScrollAlpha() {
        val subPage = if (isPushedWorkspace) AppStore.chatSubPage else ChatSubPage.CHAT
        if (subPage != ChatSubPage.CHAT || (isPushedWorkspace && AppStore.viewingProjectId != null) || isInChatSearchOpen) {
            if (topScrimView.alpha != 1f) topScrimView.alpha = 1f
            return
        }
        if (recyclerView.visibility != View.VISIBLE || recyclerView.childCount == 0) {
            if (topScrimView.alpha != 0f) topScrimView.alpha = 0f
            return
        }
        val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
        val child0 = recyclerView.getChildAt(0) ?: return
        val targetAlpha = if (lm.getPosition(child0) > 0) {
            1f
        } else {
            val visualTop = lm.getDecoratedTop(child0) + recyclerView.translationY
            val overflowPx = (recyclerView.paddingTop - visualTop).coerceAtLeast(0f)
            smootherStep01(overflowPx / dpF(40f))
        }
        if (abs(topScrimView.alpha - targetAlpha) > 0.005f) {
            topScrimView.alpha = targetAlpha
        }
    }

    private fun updateTopScrimHeight(heightPx: Int) {
        val lp = topScrimView.layoutParams as? LayoutParams ?: return
        if (lp.height != heightPx) {
            lp.height = heightPx
            topScrimView.layoutParams = lp
        }
        topScrimView.invalidate()
    }

    private fun openInChatSearch(initialQuery: String? = null, showKeyboard: Boolean = true) {
        clearChatSendStage()
        isInChatSearchOpen = true
        updateScrollToBottomBtnVisibility()
        cancelBottomPinLatch()
        inChatSearchBar.visibility = View.VISIBLE
        updateTopScrimHeight(topSafeInsetPx + dp(168f))
        syncTopScrimScrollAlpha()
        updateListPadding()
        inChatSearchBar.alpha = 0f
        inChatSearchBar.translationY = -dpF(10f)
        inChatSearchBar.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(MiloMotion.STANDARD_MS)
            .setInterpolator(MiloMotion.EASE_OUT)
            .start()
        applyInChatSearchTheme()
        if (!initialQuery.isNullOrBlank()) {
            inChatSearchInput.setText(initialQuery)
            inChatSearchInput.setSelection(initialQuery.length)
        } else {
            updateInChatSearchMatches()
        }
        if (showKeyboard) {
            inChatSearchInput.requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(inChatSearchInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeInChatSearch() {
        if (!isInChatSearchOpen && inChatSearchBar.visibility == View.GONE) return
        isInChatSearchOpen = false
        updateScrollToBottomBtnVisibility()
        inChatSearchBar.visibility = View.GONE
        updateTopScrimHeight(topSafeInsetPx + dp(132f))
        syncTopScrimScrollAlpha()
        updateListPadding()
        inChatSearchInput.clearFocus()
        inChatSearchInput.setText("")
        searchMatchHits = emptyList()
        currentMatchCursor = 0
        if (highlightMessageId != null) {
            highlightMessageId = null
            submitMessagesToAdapter(forceReset = false)
        }
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(inChatSearchInput.windowToken, 0)
    }

    private fun applyInChatSearchTheme() {
        val p = AppStore.palette
        inChatSearchBar.applyLiquidGlass(p.isDark, dpF(21f), 9f)
        inChatSearchIcon.setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textMuted, dpF(1.8f)))
        inChatSearchInput.hint = L("在聊天中查找…", "Find in chat…")
        inChatSearchInput.setTextColor(p.textPrimary)
        inChatSearchInput.setHintTextColor(p.textSecondary)
        inChatSearchCountView.setTextColor(p.textMuted)
        if (searchMatchHits.isEmpty() && !inChatSearchInput.text.isNullOrBlank()) {
            inChatSearchCountView.text = L("0 命中", "0 hits")
        }
        inChatPrevBtn.contentDescription = L("上一处匹配", "Previous match")
        inChatPrevBtn.setTextColor(p.textSecondary)
        inChatNextBtn.contentDescription = L("下一处匹配", "Next match")
        inChatNextBtn.setTextColor(p.textSecondary)
        inChatCloseBtn.contentDescription = L("关闭查找", "Close find")
        inChatCloseBtn.setImageDrawable(AppIconDrawable(AppIcon.CLOSE_CIRCLE, p.textMuted, dpF(1.75f)))
    }

    private fun countOccurrencesIgnoreCase(text: String, query: String): Int {
        if (text.isEmpty() || query.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (idx < text.length) {
            val found = text.indexOf(query, startIndex = idx, ignoreCase = true)
            if (found < 0) break
            count += 1
            idx = found + query.length
        }
        return count
    }

    private fun updateInChatSearchMatches(preserveCursor: Boolean = false) {
        val session = targetChatSession()
        val q = inChatSearchInput.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) {
            searchMatchHits = emptyList()
            currentMatchCursor = 0
            inChatSearchCountView.text = ""
            highlightMessageId = null
            submitMessagesToAdapter(forceReset = false)
            return
        }
        val prevHit = if (preserveCursor) searchMatchHits.getOrNull(currentMatchCursor) else null
        val hits = ArrayList<InChatSearchHit>()
        session.messages.forEachIndexed { index, msg ->
            val stripped = ChatMarkdownRenderer.stripMarkdownForSearch(msg.text)
            val strippedCount = countOccurrencesIgnoreCase(stripped, q)
            val rawCount = if (strippedCount == 0) countOccurrencesIgnoreCase(msg.text, q) else 0
            val codeCount = msg.codeSnippet?.let { countOccurrencesIgnoreCase(it, q) } ?: 0
            val totalForMsg = (if (strippedCount > 0) strippedCount else rawCount) + codeCount
            for (occ in 0 until totalForMsg) {
                hits.add(InChatSearchHit(index, msg.id, occ))
            }
        }
        searchMatchHits = hits
        if (searchMatchHits.isEmpty()) {
            currentMatchCursor = 0
            inChatSearchCountView.text = L("0 命中", "0 hits")
            highlightMessageId = null
            submitMessagesToAdapter(forceReset = false)
            return
        }
        if (preserveCursor && prevHit != null) {
            val preservedIdx = searchMatchHits.indexOfFirst {
                it.messageId == prevHit.messageId && it.occurrenceInMessage == prevHit.occurrenceInMessage
            }.let { idx ->
                if (idx >= 0) idx else searchMatchHits.indexOfFirst { it.messageId == prevHit.messageId }
            }
            if (preservedIdx >= 0) {
                currentMatchCursor = preservedIdx
                inChatSearchCountView.text = "${currentMatchCursor + 1}/${searchMatchHits.size}"
                highlightMessageId = searchMatchHits[currentMatchCursor].messageId
                submitMessagesToAdapter(forceReset = false)
                return
            }
        }
        currentMatchCursor = searchMatchHits.lastIndex
        jumpToCurrentMatch()
    }

    private fun stepInChatSearch(delta: Int) {
        if (searchMatchHits.isEmpty()) return
        currentMatchCursor = (currentMatchCursor + delta).mod(searchMatchHits.size)
        jumpToCurrentMatch()
    }

    private fun jumpToCurrentMatch() {
        val hit = searchMatchHits.getOrNull(currentMatchCursor) ?: return
        val msgIdx = hit.messageIndex
        inChatSearchCountView.text = "${currentMatchCursor + 1}/${searchMatchHits.size}"
        highlightMessageId = hit.messageId
        submitMessagesToAdapter(forceReset = false)
        if (msgIdx in 0 until messagesAdapter.itemCount) {
            if (recyclerView.translationY != 0f) {
                recyclerView.translationY = 0f
            }
            updateListPadding()
            val lm = recyclerView.layoutManager as? LinearLayoutManager
            if (lm != null) {
                lm.scrollToPositionWithOffset(msgIdx, dp(16f))
            } else {
                recyclerView.smoothScrollToPosition(msgIdx)
            }
        }
    }

    fun render() {
        if (isFrozenForExit) return
        val p = AppStore.palette
        val subPage = if (isPushedWorkspace) AppStore.chatSubPage else ChatSubPage.CHAT
        val viewingProject = if (isPushedWorkspace) {
            AppStore.viewingProjectId?.let { id -> AppStore.projects.firstOrNull { it.id == id } }
        } else {
            null
        }
        val session = targetChatSession()

        // Ultra-fast streaming tick path: when actively streaming in the same settled chat view with
        // unchanged theme/layout chrome, skip top-bar, composer, IME, and scrim work and patch the tail directly!
        if (AppStore.isDispatchingStreamingTick &&
            hasRenderedOnce &&
            subPage == ChatSubPage.CHAT &&
            viewingProject == null &&
            prevSubPage == ChatSubPage.CHAT &&
            lastRenderedSessionId == session.id &&
            !isInChatSearchOpen &&
            !navSpring.isRunning &&
            session.isRunning &&
            lastBoundIsRunning &&
            lastBoundReadOnly == (session.isLocked || session.isArchived) &&
            session.messages.isNotEmpty() &&
            session.messages.size == lastBoundMessageCount &&
            lastBoundIsDark == p.isDark &&
            lastBoundIsEnglish == MiloL10n.isEnglish &&
            lastBoundFontScale == AppStore.chatFontScale &&
            lastBoundCodeWordWrap == AppStore.codeWordWrap &&
            lastBoundUserBubbleColor == p.userChatBubble &&
            lastBoundAccentColor == p.accent
        ) {
            bindChatStageContent()
            return
        }

        val project = if (isPushedWorkspace) {
            viewingProject ?: AppStore.projects.firstOrNull { it.id == session.projectId }
        } else {
            null
        }

        val attachmentContextKey = if (viewingProject != null) "proj_${viewingProject.id}" else session.id
        if (lastAttachmentsContextKey != attachmentContextKey) {
            cancelComposerDictation()
            lastAttachmentsContextKey = attachmentContextKey
            val savedAtts = AppStore.getComposerAttachments(
                sessionId = if (viewingProject != null) null else session.id,
                viewingProjId = viewingProject?.id,
            )
            stagedAttachments.clear()
            stagedAttachments.addAll(savedAtts)
            val savedDraft = AppStore.getComposerDraftText(
                sessionId = if (viewingProject != null) null else session.id,
                viewingProjId = viewingProject?.id,
            )
            if (composerInput.text?.toString().orEmpty() != savedDraft) {
                suppressDraftSync = true
                composerInput.setText(savedDraft)
                composerInput.setSelection(savedDraft.length)
                suppressDraftSync = false
            }
            if (!lastImeAnimating && lastImeFraction == 0f) {
                if (savedDraft.isNotEmpty() || hasComposerExtras()) {
                    applyMorphProgress(1f)
                } else if (!composerInput.hasFocus()) {
                    manualExpanded = false
                    applyMorphProgress(0f)
                }
                isListPaddedForExpandedRest = !isListPaddedForOpenIme && morphFraction > 0.95f
            }
        }

        if (subPage != ChatSubPage.CHAT || (lastRenderedSessionId != null && lastRenderedSessionId != session.id)) {
            closeInChatSearch()
        }
        val prevSessId = lastRenderedSessionId
        lastRenderedSessionId = session.id

        if (subPage == ChatSubPage.PROJECTS_HUB && prevSubPage != ChatSubPage.PROJECTS_HUB && prevSubPage != ChatSubPage.PROJECT_OVERVIEW) {
            projectsHubView.resetSearch()
        }

        if (subPage == ChatSubPage.PROJECTS_HUB || subPage == ChatSubPage.SCHEDULED_TASKS || subPage == ChatSubPage.SETTINGS) {
            if (lastImeFraction > 0.05f || (manualExpanded && composerInput.text.isNullOrEmpty() && !hasComposerExtras())) {
                collapseComposer()
            }
            hideScrollToBottomBtnImmediately()
        } else if (subPage != ChatSubPage.CHAT) {
            hideScrollToBottomBtnImmediately()
        }

        mainFrame.setBackgroundColor(p.bgChat)
        chatStageContainer.setBackgroundColor(p.bgChat)
        chatEdgeShadowView.isDark = p.isDark
        topScrimView.baseColor = p.bgChat
        bottomScrimView.baseColor = p.bgChat

        val settingsRoute = AppStore.settingsRoute
        val canAnimateNav = isPushedWorkspace && hasRenderedOnce && width > 0
        val isPushHubToProj = canAnimateNav &&
            prevSubPage == ChatSubPage.PROJECTS_HUB && subPage == ChatSubPage.PROJECT_OVERVIEW
        val isPushProjToChat = canAnimateNav &&
            prevSubPage == ChatSubPage.PROJECT_OVERVIEW && subPage == ChatSubPage.CHAT &&
            session.projectId == prevViewingProjectId
        val isPushTasksToChat = canAnimateNav &&
            prevSubPage == ChatSubPage.SCHEDULED_TASKS && subPage == ChatSubPage.CHAT &&
            prevSessId != session.id
        val isPushSettingsRoute = canAnimateNav &&
            prevSubPage == ChatSubPage.SETTINGS && subPage == ChatSubPage.SETTINGS &&
            settingsRoute.depth > prevSettingsRoute.depth
        val isPopChatToProj = canAnimateNav &&
            prevSubPage == ChatSubPage.CHAT && subPage == ChatSubPage.PROJECT_OVERVIEW &&
            prevSessionProjectId == viewingProject?.id
        val isPopProjToHub = canAnimateNav &&
            prevSubPage == ChatSubPage.PROJECT_OVERVIEW && subPage == ChatSubPage.PROJECTS_HUB
        val isPopHubToChat = canAnimateNav &&
            prevSubPage == ChatSubPage.PROJECTS_HUB && subPage == ChatSubPage.CHAT &&
            prevSessId == session.id
        val isPopTasksToChat = canAnimateNav &&
            prevSubPage == ChatSubPage.SCHEDULED_TASKS && subPage == ChatSubPage.CHAT &&
            prevSessId == session.id
        val isPopSettingsToChat = canAnimateNav &&
            prevSubPage == ChatSubPage.SETTINGS && subPage == ChatSubPage.CHAT &&
            prevSessId == session.id
        val isPopSettingsRoute = canAnimateNav &&
            prevSubPage == ChatSubPage.SETTINGS && subPage == ChatSubPage.SETTINGS &&
            settingsRoute.depth < prevSettingsRoute.depth
        val isAnyTransition = isPushHubToProj || isPushProjToChat || isPushTasksToChat || isPushSettingsRoute ||
            isPopChatToProj || isPopProjToHub || isPopHubToChat || isPopTasksToChat || isPopSettingsToChat ||
            isPopSettingsRoute

        drawerTriggerBtn.contentDescription = if (isPushedWorkspace) L("返回", "Back") else L("打开会话列表", "Open sidebar")
        sessionMoreBtn.contentDescription = L("会话更多操作", "More chat options")
        scrollToBottomBtn.contentDescription = L("回到底部", "Scroll to bottom")
        if (lastTopChromeDark != p.isDark) {
            lastTopChromeDark = p.isDark
            drawerTriggerBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), MiloRadius.TOP_BAR_BTN_ELEVATION)
            drawerIcon.setImageDrawable(
                AppIconDrawable(
                    if (isPushedWorkspace) AppIcon.ARROW_LEFT else AppIcon.SIDEBAR,
                    p.textPrimary,
                    dpF(1.9f),
                ),
            )
        }

        var showNewChatBtn = false
        var showMoreBtn = false
        var newChatIconKind = AppIcon.NEW_CHAT
        if (!isPushedWorkspace) {
            if (headerTitleView.visibility != View.GONE) headerTitleView.visibility = View.GONE
            if (!headerTitleView.text.isNullOrEmpty()) headerTitleView.text = ""
            if (session.messages.isNotEmpty()) {
                showNewChatBtn = true
                showMoreBtn = true
                newChatIconKind = AppIcon.NEW_CHAT
            }
        } else {
            if (headerTitleView.visibility != View.VISIBLE) headerTitleView.visibility = View.VISIBLE
            headerTitleView.setTextColor(p.textPrimary)
            when (subPage) {
                ChatSubPage.PROJECTS_HUB -> {
                    headerTitleView.text = L("项目", "Projects")
                    showNewChatBtn = AppStore.projects.isNotEmpty()
                    showMoreBtn = false
                    newChatIconKind = AppIcon.PLUS
                }
                ChatSubPage.SCHEDULED_TASKS -> {
                    headerTitleView.text = L("定时任务", "Scheduled Tasks")
                    showNewChatBtn = AppStore.scheduledTasks.isNotEmpty()
                    showMoreBtn = false
                    newChatIconKind = AppIcon.PLUS
                }
                ChatSubPage.SETTINGS -> {
                    headerTitleView.text = AppStore.activeSettingsTitle()
                    val isSubs = settingsRoute == SettingsRoute.SUBSCRIPTIONS
                    showNewChatBtn = isSubs
                    showMoreBtn = false
                    if (isSubs) {
                        newChatIconKind = AppIcon.REFRESH
                        newChatBtn.contentDescription = L("刷新提供商与用量", "Refresh Providers & Usage")
                        newChatBtn.alpha = if (AppStore.isRefreshingHostModels) 0.45f else 1f
                    }
                }
                ChatSubPage.PROJECT_OVERVIEW -> {
                    headerTitleView.text = viewingProject?.name.orEmpty()
                    showNewChatBtn = true
                    showMoreBtn = false
                    newChatIconKind = AppIcon.MORE_VERTICAL
                }
                ChatSubPage.CHAT -> {
                    when {
                        session.parentSessionId != null -> {
                            headerTitleView.visibility = View.VISIBLE
                            if (headerTitleView.text?.toString() != session.title) {
                                headerTitleView.text = session.title
                            }
                            showNewChatBtn = false
                        }
                        project != null -> {
                            headerTitleView.visibility = View.VISIBLE
                            if (headerTitleView.text?.toString() != project.name) {
                                headerTitleView.text = project.name
                            }
                            showNewChatBtn = session.messages.isNotEmpty()
                            newChatIconKind = AppIcon.NEW_CHAT
                        }
                        else -> {
                            if (headerTitleView.visibility != View.GONE) headerTitleView.visibility = View.GONE
                            if (!headerTitleView.text.isNullOrEmpty()) headerTitleView.text = ""
                            showNewChatBtn = false
                        }
                    }
                    showMoreBtn = true
                }
            }
        }

        if (showNewChatBtn) {
            newChatBtn.contentDescription = when {
                !isPushedWorkspace -> L("新建对话", "New Chat")
                subPage == ChatSubPage.PROJECTS_HUB -> L("新建项目", "New Project")
                subPage == ChatSubPage.SCHEDULED_TASKS -> L("新建定时任务", "New Scheduled Task")
                subPage == ChatSubPage.PROJECT_OVERVIEW -> L("项目选项", "Project Options")
                else -> L("新建对话", "New Chat")
            }
            val newKey = "${p.isDark}|${newChatIconKind.name}"
            if (lastNewChatGlassKey != newKey) {
                lastNewChatGlassKey = newKey
                newChatBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), MiloRadius.TOP_BAR_BTN_ELEVATION)
                newChatIcon.setImageDrawable(AppIconDrawable(newChatIconKind, p.textPrimary, if (newChatIconKind == AppIcon.PLUS) dpF(1.9f) else dpF(1.85f)))
            }
        }
        if (showMoreBtn) {
            val moreKey = "${p.isDark}|MORE"
            if (lastMoreGlassKey != moreKey) {
                lastMoreGlassKey = moreKey
                sessionMoreBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), MiloRadius.TOP_BAR_BTN_ELEVATION)
                sessionMoreIcon.setImageDrawable(AppIconDrawable(AppIcon.MORE_VERTICAL, p.textPrimary, dpF(1.85f)))
            }
        }

        newChatBtn.visibility = if (showNewChatBtn) View.VISIBLE else View.GONE
        sessionMoreBtn.visibility = if (showMoreBtn) View.VISIBLE else View.GONE

        val titleLp = headerTitleView.layoutParams as LayoutParams
        val targetSideMargin = if (showNewChatBtn && showMoreBtn) dp(98f) else dp(58f)
        if (titleLp.marginStart != targetSideMargin || titleLp.marginEnd != targetSideMargin) {
            titleLp.marginStart = targetSideMargin
            titleLp.marginEnd = targetSideMargin
            headerTitleView.layoutParams = titleLp
        }

        if (isAnyTransition && showNewChatBtn) {
            newChatIcon.animate().cancel()
            newChatIcon.scaleX = 0.78f
            newChatIcon.scaleY = 0.78f
            newChatIcon.alpha = 0f
            newChatIcon.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(MiloMotion.STANDARD_MS).setInterpolator(MiloMotion.EASE_OUT).start()
        }
        if (isInChatSearchOpen) {
            applyInChatSearchTheme()
        }

        composerWrapper.setBackgroundColor(0x00000000)
        applyComposerTheme()
        updateListPadding()
        onImeFrame(lastImeBottom, lastNavBottom, lastUpperIme, lastImeFraction, lastImeAnimating)

        when (subPage) {
            ChatSubPage.PROJECTS_HUB -> projectsHubView.refresh()
            ChatSubPage.SCHEDULED_TASKS -> scheduledTasksView.refresh()
            ChatSubPage.SETTINGS -> {
                val resetScroll = prevSubPage != ChatSubPage.SETTINGS ||
                    (settingsRoute != prevSettingsRoute && settingsRoute.depth > prevSettingsRoute.depth)
                viewForSettingsRoute(settingsRoute).bindRoute(settingsRoute, resetScroll = resetScroll)
            }
            ChatSubPage.PROJECT_OVERVIEW -> viewingProject?.let { projectOverviewView.bind(it) }
            ChatSubPage.CHAT -> {
                if (isPushedWorkspace && prevSubPage != ChatSubPage.CHAT && !AppStore.lastExitWasBack) {
                    forceBottomOnNextBind = true
                }
                bindChatStageContent()
                val activeHere = if (isPushedWorkspace) AppStore.isPushedSubPageActive else !AppStore.isPushedSubPageActive
                val pendingQuery = if (activeHere) AppStore.consumePendingInChatSearchFor(targetChatSession().id) else null
                if (!pendingQuery.isNullOrBlank()) {
                    openInChatSearch(initialQuery = pendingQuery, showKeyboard = false)
                }
            }
        }

        when {
            isPushSettingsRoute -> {
                isNavPopTransition = false
                val startDepth = if (navSpring.isRunning) currentNavDepth else 0f
                isPredictiveBackActive = false
                prepareNavTransition(
                    under = viewForSettingsRoute(prevSettingsRoute),
                    over = viewForSettingsRoute(settingsRoute),
                    underHasComposer = false,
                    overHasComposer = false,
                    settledPage = ChatSubPage.SETTINGS,
                )
                applyNavDepth(startDepth)
                navSpring.animateTo(startDepth * 1000f, 1000f)
            }
            isPopSettingsRoute -> {
                isNavPopTransition = true
                val startDepth = if (isPredictiveBackActive || navSpring.isRunning) {
                    currentNavDepth.coerceIn(0f, 1f)
                } else {
                    1f
                }
                isPredictiveBackActive = false
                val targetUnder = viewForSettingsRoute(settingsRoute)
                prepareNavTransition(
                    under = targetUnder,
                    over = viewForSettingsRoute(prevSettingsRoute),
                    underHasComposer = false,
                    overHasComposer = false,
                    settledPage = ChatSubPage.SETTINGS,
                )
                applyNavDepth(startDepth)
                navSpring.animateTo(startDepth * 1000f, 0f)
            }
            isPushHubToProj || isPushProjToChat || isPushTasksToChat -> {
                val underPage = prevSubPage
                if (underPage == ChatSubPage.PROJECTS_HUB) projectsHubView.refresh()
                if (underPage == ChatSubPage.SCHEDULED_TASKS) scheduledTasksView.refresh()
                val startDepth = if (navSpring.isRunning) currentNavDepth else 0f
                isPredictiveBackActive = false
                prepareNavTransition(
                    under = viewForSubPage(underPage),
                    over = viewForSubPage(subPage),
                    underHasComposer = subPageShowsComposer(underPage),
                    overHasComposer = subPageShowsComposer(subPage),
                    settledPage = subPage,
                )
                applyNavDepth(startDepth)
                navSpring.animateTo(startDepth * 1000f, 1000f)
            }
            isPopChatToProj || isPopProjToHub || isPopHubToChat || isPopTasksToChat || isPopSettingsToChat -> {
                val overPage = prevSubPage
                val startDepth = if (isPredictiveBackActive || navSpring.isRunning) {
                    currentNavDepth.coerceIn(0f, 1f)
                } else {
                    1f
                }
                isPredictiveBackActive = false
                prepareNavTransition(
                    under = viewForSubPage(subPage),
                    over = viewForSubPage(overPage),
                    underHasComposer = subPageShowsComposer(subPage),
                    overHasComposer = subPageShowsComposer(overPage),
                    settledPage = subPage,
                )
                applyNavDepth(startDepth)
                navSpring.animateTo(startDepth * 1000f, 0f)
            }
            else -> {
                if (!isPredictiveBackActive && !navSpring.isRunning) {
                    navSpring.stop()
                    releaseNavLayers()
                    applyNavSettled(subPage)
                }
            }
        }

        if (subPage == ChatSubPage.CHAT && pendingPinBottomOnPreDraw) {
            recyclerView.invalidate()
        }
        hasRenderedOnce = true
        prevSubPage = subPage
        prevSettingsRoute = settingsRoute
        prevViewingProjectId = viewingProject?.id
        prevSessionProjectId = session.projectId
        prevSessionIdForNav = session.id
        syncTopScrimScrollAlpha()
    }

    private fun copyText(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Milo", text))
        MiloToast.show(context, L("已复制", "Copied"))
    }

    private fun insertSelectionIntoComposer(rawSelection: String) {
        val cleaned = rawSelection.trim()
        if (cleaned.isEmpty()) return
        val existing = composerInput.text?.toString().orEmpty()
        val nextText = if (existing.isBlank()) {
            cleaned
        } else {
            val sep = if (existing.endsWith("\n")) "" else "\n"
            "$existing$sep$cleaned"
        }
        composerInput.setText(nextText)
        composerInput.setSelection(nextText.length)
        manualExpanded = true
        if (!lastImeAnimating && morphFraction < 0.99f) {
            animateFallbackMorph(1f)
        }
        composerInput.requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(composerInput, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        unsubscribeUploadState?.invoke()
        unsubscribeUploadState = AppStore.subscribeUploadState {
            if (stagedAttachments.isNotEmpty()) {
                rebuildComposerChips()
                updateActionButtonVisual()
            }
        }
        unsubscribeTurnPhase?.invoke()
        unsubscribeTurnPhase = AppStore.subscribeTurnPhase { ev ->
            if (ev.targetType != "session" || ev.phase != "connected" || ev.messageId.isBlank()) return@subscribeTurnPhase
            val activeHere = if (isPushedWorkspace) AppStore.isPushedSubPageActive else !AppStore.isPushedSubPageActive
            if (!isAttachedToWindow || !isShown || !activeHere) return@subscribeTurnPhase
            if (ev.sessionId == targetChatSession().id) {
                turnHapticOrchestrator.receiveConnected(ev.messageId)
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        unsubscribeUploadState?.invoke()
        unsubscribeUploadState = null
        unsubscribeTurnPhase?.invoke()
        unsubscribeTurnPhase = null
        turnHapticOrchestrator.reset()
        hasSeededTurnHaptics = false
        dictation.cancel()
        speechController.release()
        stopStreamPacer()
        recyclerView.removeCallbacks(postLayoutChatUiSyncRunnable)
        postLayoutChatUiSyncScheduled = false
        postLayoutSendStagePending = false
        postLayoutScrollBtnPending = false
        clearChatSendStage()
        cancelBottomPinLatch()
        removeCallbacks(hardwareImeFallbackRunnable)
        fallbackAnimator?.cancel()
        emptyGreetingAnimator?.cancel()
        navSpring.stop()
        releaseNavLayers()
        AnchoredPopover.dismissAll()
    }

    private fun showUserMessageMenu(anchor: View, session: ChatSession, msg: ChatMessage) {
        HapticsEngine.longPressActivate(anchor)
        collapseComposer()
        val items = buildList {
            if (msg.text.isNotBlank()) {
                add(
                    SessionContextMenu.MenuActionItem(icon = AppIcon.COPY, label = L("复制文本", "Copy Text")) {
                        copyText(msg.text)
                    },
                )
                add(
                    SessionContextMenu.MenuActionItem(icon = AppIcon.SELECT_TEXT, label = L("选择文本", "Select Text")) {
                        BotSheets.showSelectTextSheet(context, L("我", "Me"), msg.text)
                    },
                )
            }
            add(
                SessionContextMenu.MenuActionItem(icon = AppIcon.EDIT, label = L("编辑并重发", "Edit & Resend")) {
                    if (session.isLocked || session.isArchived) {
                        HapticsEngine.destructiveWarning(anchor)
                        MiloToast.show(
                            context,
                            if (session.isArchived) {
                                L("会话已归档，请先恢复后再编辑", "Chat is archived; restore it before editing")
                            } else {
                                L("会话已锁定，请先解锁后再编辑", "Chat is locked; unlock it before editing")
                            },
                        )
                    } else {
                        MonochromeDialog.showTextValueEditorDialog(
                            context = context,
                            title = L("编辑消息并重发", "Edit Message & Resend"),
                            fieldLabel = L("消息内容", "Message"),
                            initialValue = msg.text,
                            hintText = L("输入修改后的指令…", "Enter updated prompt…"),
                            confirmLabel = L("重新发送", "Resend"),
                            multiLine = true,
                        ) { edited ->
                            if (!AppStore.editAndResendUserMessage(session.id, msg.id, edited)) {
                                MiloToast.show(context, AppStore.consumeLastToastMessage() ?: L("当前无法重发", "Cannot resend right now"))
                            }
                        }
                    }
                },
            )
            add(
                SessionContextMenu.MenuActionItem(icon = AppIcon.FORK, label = L("从此节点分叉", "Fork from Here")) {
                    ForkSessionSheet.show(context, session, msg)
                },
            )
            add(
                SessionContextMenu.MenuActionItem(
                    icon = AppIcon.TRASH,
                    label = L("删除消息", "Delete Message"),
                    isDestructive = true,
                    showDividerAbove = true,
                ) {
                    if (session.isLocked || session.isArchived) {
                        HapticsEngine.destructiveWarning(anchor)
                        MiloToast.show(
                            context,
                            if (session.isArchived) {
                                L("会话已归档，请先恢复后再删除消息", "Chat is archived; restore it before deleting messages")
                            } else {
                                L("会话已锁定，请先解锁后再删除消息", "Chat is locked; unlock it before deleting messages")
                            },
                        )
                    } else {
                        MonochromeDialog.showConfirmDestructive(
                            context = context,
                            title = L("删除消息", "Delete Message"),
                            message = L("确定要永久删除这条消息吗？删除后无法恢复。", "Permanently delete this message? This cannot be undone."),
                            confirmLabel = L("删除", "Delete"),
                        ) {
                            if (AppStore.deleteChatMessage(session.id, msg.id)) {
                                MiloToast.show(context, L("已删除消息", "Message deleted"))
                            }
                        }
                    }
                },
            )
        }
        SessionContextMenu.showCustomMenu(
            context = context,
            anchorView = anchor,
            items = items,
        )
    }

    private data class ChatRenderItem(
        val message: ChatMessage,
        val canRegenerate: Boolean,
        val resolvedFallbackProvider: String,
        val resolvedFallbackModel: String,
        val isStreaming: Boolean = false,
        val processExpanded: Boolean = false,
        val expandedToolGroupKeys: Set<String> = emptySet(),
        val collapsedLiveGroupKeys: Set<String> = emptySet(),
        val streamStartUptimeMs: Long = 0L,
        val isDark: Boolean,
        val isEnglish: Boolean = MiloL10n.isEnglish,
        val fontScale: ChatFontScale,
        val codeWordWrap: Boolean,
        val userBubbleColor: Int,
        val accentColor: Int,
        val highlightQuery: String?,
    )

    private inner class ChatMessagesAdapter : RecyclerView.Adapter<ChatMessagesAdapter.MsgHolder>() {
        private val payloadStream = Any()
        private var items: MutableList<ChatRenderItem> = ArrayList()

        fun indexOfMessage(msgId: String): Int {
            if (items.isNotEmpty() && items[items.lastIndex].message.id == msgId) return items.lastIndex
            return items.indexOfFirst { it.message.id == msgId }
        }

        fun tryPatchStreamingTailInPlace(tailItem: ChatRenderItem, rv: RecyclerView): Boolean {
            if (items.isEmpty() || tailItem.message.isUser) return false
            val tailIdx = items.lastIndex
            val oldTail = items[tailIdx]
            if (oldTail.message.isUser || oldTail.message.id != tailItem.message.id) return false
            if (oldTail == tailItem) return true
            items[tailIdx] = tailItem
            val holder = rv.findViewHolderForAdapterPosition(tailIdx) as? MsgHolder
            if (holder != null && holder.canUpdateAssistantInPlace(tailItem)) {
                holder.bindAssistantInPlace(tailItem)
            } else {
                notifyItemChanged(tailIdx, payloadStream)
            }
            return true
        }

        fun submit(newItems: List<ChatRenderItem>, forceReset: Boolean = false) {
            val oldItems = items
            if (forceReset || oldItems.isEmpty() || newItems.isEmpty()) {
                items = ArrayList(newItems)
                notifyDataSetChanged()
                return
            }
            val diff = DiffUtil.calculateDiff(
                object : DiffUtil.Callback() {
                    override fun getOldListSize(): Int = oldItems.size
                    override fun getNewListSize(): Int = newItems.size
                    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                        oldItems[oldItemPosition].message.id == newItems[newItemPosition].message.id

                    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                        oldItems[oldItemPosition] == newItems[newItemPosition]

                    override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any? {
                        val o = oldItems[oldItemPosition]
                        val n = newItems[newItemPosition]
                        return if (!o.message.isUser && !n.message.isUser && o.message.id == n.message.id) {
                            payloadStream
                        } else {
                            null
                        }
                    }
                },
                false,
            )
            items = ArrayList(newItems)
            diff.dispatchUpdatesTo(this)
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MsgHolder =
            MsgHolder(LinearLayout(parent.context))

        override fun onBindViewHolder(holder: MsgHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun onBindViewHolder(holder: MsgHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && holder.canUpdateAssistantInPlace(items[position])) {
                holder.bindAssistantInPlace(items[position])
            } else {
                holder.bind(items[position])
            }
        }

        override fun onViewRecycled(holder: MsgHolder) {
            holder.onRecycled()
        }

        inner class MsgHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            private var boundMsgId: String? = null
            private var boundIsUser: Boolean? = null
            private var lastHeaderSig: String? = null
            private var lastAttachmentsSig: String? = null
            private var lastCardsSig: String? = null
            private var lastMdVisibleForMsgId: String? = null
            private var lastActionsSig: String? = null
            private var lastBoundRenderItem: ChatRenderItem? = null
            private var lastTimelineSlotKeys: List<String> = emptyList()

            private var assistantSlotsReady = false
            private lateinit var headerHost: FrameLayout
            private lateinit var traceHost: FrameLayout
            private lateinit var traceCardView: ReasoningTraceCardView
            private lateinit var attachmentsHost: FrameLayout
            private lateinit var waitingStatusRow: LiveStreamingStatusRow
            private lateinit var mdBodyCol: LinearLayout
            private lateinit var cardsHost: LinearLayout
            private lateinit var streamingFooterRow: LiveStreamingStatusRow
            private lateinit var actionsHost: FrameLayout

            init {
                root.orientation = LinearLayout.VERTICAL
                root.clipChildren = false
                root.clipToPadding = false
                root.layoutParams = RecyclerView.LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = dp(24f)
                }
                root.setOnClickListener {
                    composerSubagentsTrackView.collapseIfExpanded()
                    if (lastImeFraction > 0.05f ||
                        (manualExpanded && composerInput.text.isNullOrEmpty() && !hasComposerExtras())
                    ) {
                        collapseComposer()
                    }
                }
                root.isFocusable = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    root.defaultFocusHighlightEnabled = false
                }
            }

            fun onRecycled() {
                root.animate().cancel()
                root.alpha = 1f
                root.translationY = 0f
                if (assistantSlotsReady) {
                    mdBodyCol.animate().cancel()
                    mdBodyCol.alpha = 1f
                    mdBodyCol.translationY = 0f
                    waitingStatusRow.bind("", AppStore.palette, active = false)
                    streamingFooterRow.bind("", AppStore.palette, active = false)
                }
            }

            fun canUpdateAssistantInPlace(renderItem: ChatRenderItem): Boolean =
                assistantSlotsReady && boundIsUser == false && !renderItem.message.isUser && boundMsgId == renderItem.message.id

            private fun resetAssistantSlots() {
                assistantSlotsReady = false
                lastHeaderSig = null
                lastAttachmentsSig = null
                lastMdVisibleForMsgId = null
                lastCardsSig = null
                lastActionsSig = null
                lastBoundRenderItem = null
                lastTimelineSlotKeys = emptyList()
            }

            private fun buildMessageAttachmentsView(
                attachments: List<ComposerAttachment>,
                alignEnd: Boolean,
                isSearchMatch: Boolean,
                onLongPress: ((View) -> Unit)? = null,
            ): View {
                val p = AppStore.palette
                val visualAttachments = attachments.filter { AttachmentMediaPreview.isVisualMedia(it) }
                val attRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = (if (alignEnd) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
                }
                val attScroll = HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    overScrollMode = View.OVER_SCROLL_NEVER
                    addView(
                        attRow,
                        FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
                    )
                }
                val singleVisual = visualAttachments.size == 1 && attachments.size == 1
                val cardW = if (singleVisual) dp(186f) else dp(132f)
                val cardH = if (singleVisual) dp(132f) else dp(94f)

                attachments.forEachIndexed { idx, att ->
                    if (AttachmentMediaPreview.isVisualMedia(att)) {
                        val thumbCard = FrameLayout(context).apply {
                            background = roundedBg(
                                fillColor = p.bgElevated,
                                radiusPx = dpF(14f),
                                strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                                strokeColor = if (isSearchMatch) p.accent else p.borderStrong,
                            )
                            clipToOutline = true
                            outlineProvider = object : ViewOutlineProvider() {
                                override fun getOutline(view: View, outline: Outline) {
                                    outline.setRoundRect(0, 0, view.width, view.height, dpF(14f))
                                }
                            }
                            setOnClickListener {
                                val vIdx = visualAttachments.indexOfFirst { v -> v.id == att.id }.coerceAtLeast(0)
                                AttachmentMediaPreview.showFullScreenViewer(context, visualAttachments, vIdx)
                            }
                            if (onLongPress != null) {
                                setMiloLongClickListener {
                                    onLongPress(it)
                                    true
                                }
                            }
                        }
                        val thumbIv = ImageView(context).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                        }
                        thumbCard.addView(thumbIv, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                        if (AttachmentMediaPreview.isVideoAttachment(att)) {
                            thumbCard.addView(
                                FrameLayout(context).apply {
                                    background = roundedBg(0x88000000.toInt(), dpF(15f))
                                    addView(
                                        ImageView(context).apply {
                                            setImageDrawable(AppIconDrawable(AppIcon.PLAY, 0xFFFFFFFF.toInt(), dpF(1.9f)))
                                        },
                                        FrameLayout.LayoutParams(dp(14f), dp(14f), Gravity.CENTER).apply {
                                            marginStart = dp(1f)
                                        },
                                    )
                                },
                                FrameLayout.LayoutParams(dp(30f), dp(30f), Gravity.CENTER),
                            )
                            val durBadge = TextView(context).apply {
                                textSize = MiloTypography.BADGE
                                typeface = android.graphics.Typeface.MONOSPACE
                                fontFeatureSettings = "tnum"
                                setTextColor(0xFFFFFFFF.toInt())
                                setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
                                background = roundedBg(0xAE000000.toInt(), dpF(8f))
                                visibility = View.GONE
                            }
                            thumbCard.addView(
                                durBadge,
                                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                                    bottomMargin = dp(5f)
                                    marginEnd = dp(5f)
                                },
                            )
                            AttachmentMediaPreview.bindThumbnail(
                                imageView = thumbIv,
                                attachment = att,
                                reqWidthPx = cardW * 2,
                                reqHeightPx = cardH * 2,
                                onDurationLoaded = { dur ->
                                    durBadge.text = dur
                                    durBadge.visibility = View.VISIBLE
                                },
                            )
                        } else {
                            AttachmentMediaPreview.bindThumbnail(
                                imageView = thumbIv,
                                attachment = att,
                                reqWidthPx = cardW * 2,
                                reqHeightPx = cardH * 2,
                            )
                        }
                        attRow.addView(
                            thumbCard,
                            LinearLayout.LayoutParams(cardW, cardH).apply {
                                if (idx > 0) marginStart = dp(6f)
                            },
                        )
                    } else {
                        val icon = when (att.kind) {
                            AttachmentKind.IMAGE -> AppIcon.IMAGE
                            AttachmentKind.FILE -> AppIcon.FILE
                            AttachmentKind.VIDEO -> AppIcon.VIDEO
                            AttachmentKind.CAMERA_PHOTO -> AppIcon.CAMERA
                        }
                        val pill = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = roundedBg(
                                fillColor = p.bgElevated,
                                radiusPx = dpF(14f),
                                strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                                strokeColor = if (isSearchMatch) p.accent else p.borderStrong,
                            )
                            setPadding(dp(10f), dp(7f), dp(11f), dp(7f))
                            setOnClickListener {
                                AttachmentMediaPreview.openOrPreviewAttachment(context, att, visualAttachments)
                            }
                            if (onLongPress != null) {
                                setMiloLongClickListener {
                                    onLongPress(it)
                                    true
                                }
                            }
                        }
                        pill.addView(
                            ImageView(context).apply {
                                layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f)).apply {
                                    marginEnd = dp(6f)
                                }
                                setImageDrawable(AppIconDrawable(icon, p.textSecondary, dpF(1.8f)))
                            },
                        )
                        val metaCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                        metaCol.addView(
                            TextView(context).apply {
                                text = att.name
                                textSize = 12.5f
                                typeface = fontMedium
                                setTextColor(p.textPrimary)
                                maxLines = 1
                                maxWidth = dp(170f)
                                ellipsize = TextUtils.TruncateAt.MIDDLE
                            },
                        )
                        val metaLabel = listOfNotNull(att.inferredExtension(), att.formattedSizeLabel()).joinToString(" · ")
                        if (metaLabel.isNotBlank()) {
                            metaCol.addView(
                                TextView(context).apply {
                                    text = metaLabel
                                    textSize = MiloTypography.BADGE
                                    typeface = fontRegular
                                    setTextColor(p.textMuted)
                                    maxLines = 1
                                },
                            )
                        }
                        pill.addView(metaCol)
                        attRow.addView(
                            pill,
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            ).apply {
                                if (idx > 0) marginStart = dp(6f)
                            },
                        )
                    }
                }
                return attScroll
            }

            private fun ensureAssistantSlots() {
                if (assistantSlotsReady) return
                root.removeAllViews()
                root.gravity = Gravity.START
                headerHost = FrameLayout(context)
                traceHost = FrameLayout(context)
                traceCardView = ReasoningTraceCardView(context).apply {
                    onToggleExpand = {
                        val item = lastBoundRenderItem
                        if (item != null) {
                            val id = item.message.id
                            if (item.processExpanded) {
                                expandedProcessMsgIds.remove(id)
                                if (item.isStreaming) {
                                    collapsedLiveProcessMsgIds.add(id)
                                }
                            } else {
                                expandedProcessMsgIds.add(id)
                                collapsedLiveProcessMsgIds.remove(id)
                            }
                            if (recyclerView.isComputingLayout) {
                                recyclerView.post { submitMessagesToAdapter(forceReset = false) }
                            } else {
                                submitMessagesToAdapter(forceReset = false)
                            }
                        }
                    }
                }
                traceHost.addView(
                    traceCardView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
                attachmentsHost = FrameLayout(context).apply {
                    visibility = View.GONE
                }
                waitingStatusRow = LiveStreamingStatusRow(context).apply {
                    setPadding(dp(2f), dp(11f), dp(2f), 0)
                    visibility = View.GONE
                }
                mdBodyCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(2f), dp(10f), dp(2f), 0)
                }
                cardsHost = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                }
                streamingFooterRow = LiveStreamingStatusRow(context).apply {
                    setPadding(dp(2f), dp(7f), dp(2f), 0)
                    visibility = View.GONE
                }
                actionsHost = FrameLayout(context).apply {
                    clipChildren = false
                    clipToPadding = false
                }

                root.addView(
                    headerHost,
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
                )
                root.addView(
                    traceHost,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(7f)
                    },
                )
                root.addView(
                    attachmentsHost,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(8f)
                    },
                )
                root.addView(
                    waitingStatusRow,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
                root.addView(
                    mdBodyCol,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
                root.addView(
                    cardsHost,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(8f)
                    },
                )
                root.addView(
                    streamingFooterRow,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
                root.addView(
                    actionsHost,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                )
                assistantSlotsReady = true
            }

            fun updateStreamingMarkdownInPlace(
                rawText: String,
                codeSnippet: String?,
                codeLanguage: String?,
                highlightQuery: String?,
            ) {
                val item = lastBoundRenderItem ?: return
                if (!assistantSlotsReady) return
                val msg = item.message
                val thinkingRaw = msg.thinkingText?.trim().orEmpty()
                val steps = filterDisplayProcessSteps(msg.processSteps)
                val timelinePlan = buildMessageTimelineSegments(
                    msgId = msg.id,
                    displayedText = rawText,
                    steps = steps,
                    isStreaming = item.isStreaming,
                    fullTextLengthCodePoints = msg.text.codePointCount(0, msg.text.length),
                )
                val topTraceSteps = timelinePlan.legacyTopSteps
                val hasProcessTrace = if (timelinePlan.hasInlineTools) {
                    thinkingRaw.isNotEmpty() || topTraceSteps.isNotEmpty()
                } else {
                    (item.isStreaming && rawText.isBlank()) || thinkingRaw.isNotEmpty() || topTraceSteps.isNotEmpty()
                }
                if (!hasProcessTrace) {
                    if (traceHost.visibility != View.GONE) {
                        traceHost.visibility = View.GONE
                    }
                } else if (traceHost.visibility != View.VISIBLE) {
                    traceHost.visibility = View.VISIBLE
                }
                val midTextStepsRunning = timelinePlan.hasInlineTools &&
                    timelinePlan.segments.filterIsInstance<TimelineSegment.ToolGroup>().any { grp ->
                        grp.steps.any { resolveEffectiveStepStatus(it, parentIsStreaming = true) == "running" }
                    }
                val topHasRunningStep = topTraceSteps.any { resolveEffectiveStepStatus(it, parentIsStreaming = true) == "running" }
                val topTraceStreaming = item.isStreaming && !midTextStepsRunning && (rawText.isBlank() || topHasRunningStep)
                val effectiveExpanded = resolveEffectiveProcessExpanded(
                    isStreaming = item.isStreaming && !midTextStepsRunning,
                    displayedText = rawText,
                    thinkingRaw = thinkingRaw,
                    steps = topTraceSteps,
                    manuallyExpanded = expandedProcessMsgIds.contains(msg.id),
                    manuallyCollapsedLive = collapsedLiveProcessMsgIds.contains(msg.id),
                )
                if (hasProcessTrace && (effectiveExpanded != item.processExpanded || (rawText.isNotEmpty() && topTraceStreaming != item.isStreaming))) {
                    val traceInfo = computeTraceHeaderPresentation(
                        isStreaming = topTraceStreaming,
                        msgText = rawText,
                        thinkingRaw = thinkingRaw,
                        steps = topTraceSteps,
                        isExpanded = effectiveExpanded,
                    )
                    traceCardView.bind(
                        msgId = msg.id,
                        isStreaming = topTraceStreaming,
                        isExpanded = effectiveExpanded,
                        traceTitle = traceInfo.title,
                        rightMeta = traceInfo.rightMeta,
                        isFatalError = traceInfo.isFatalError,
                        thinkingRaw = thinkingRaw,
                        steps = topTraceSteps,
                        streamStartUptimeMs = item.streamStartUptimeMs,
                        palette = AppStore.palette,
                        allMessageSteps = steps,
                    )
                }
                renderMarkdownAndWaiting(
                    renderItem = item,
                    displayedText = rawText,
                    codeSnippet = codeSnippet,
                    codeLanguage = codeLanguage,
                    highlightQuery = highlightQuery,
                    isStreaming = item.isStreaming,
                    hasProcessTrace = hasProcessTrace,
                    processExpanded = effectiveExpanded,
                    thinkingRaw = thinkingRaw,
                    steps = steps,
                    timelinePlan = timelinePlan,
                )
            }

            private fun renderMarkdownAndWaiting(
                renderItem: ChatRenderItem,
                displayedText: String,
                codeSnippet: String?,
                codeLanguage: String?,
                highlightQuery: String?,
                isStreaming: Boolean,
                hasProcessTrace: Boolean,
                processExpanded: Boolean,
                thinkingRaw: String,
                steps: List<BotProcessStep>,
                timelinePlan: MessageTimelinePlan,
            ) {
                val p = AppStore.palette
                val hasThinkingOrSteps = thinkingRaw.isNotEmpty() || steps.isNotEmpty()
                val hasVisibleSegments = timelinePlan.segments.isNotEmpty() || !codeSnippet.isNullOrBlank()

                if (!hasVisibleSegments && isStreaming) {
                    mdBodyCol.animate().cancel()
                    mdBodyCol.alpha = 1f
                    mdBodyCol.translationY = 0f
                    mdBodyCol.visibility = View.GONE
                    streamingFooterRow.visibility = View.GONE
                    streamingFooterRow.bind("", p, active = false)
                    val waitLabel = resolveBottomStreamingHint(
                        isStreaming = true,
                        displayedText = displayedText,
                        thinkingRaw = thinkingRaw,
                        steps = steps,
                        hasInlineTools = timelinePlan.hasInlineTools,
                    )
                    if (waitLabel != null && !(hasProcessTrace && processExpanded && hasThinkingOrSteps)) {
                        waitingStatusRow.visibility = View.VISIBLE
                        waitingStatusRow.bind(waitLabel, p, active = true, textSizeSp = 13.5f)
                    } else {
                        waitingStatusRow.visibility = View.GONE
                        waitingStatusRow.bind("", p, active = false)
                    }
                } else {
                    waitingStatusRow.visibility = View.GONE
                    waitingStatusRow.bind("", p, active = false)
                    val wasHidden = mdBodyCol.visibility != View.VISIBLE
                    mdBodyCol.visibility = View.VISIBLE

                    if (!timelinePlan.hasInlineTools) {
                        if (lastTimelineSlotKeys.isNotEmpty()) {
                            mdBodyCol.removeAllViews()
                            lastTimelineSlotKeys = emptyList()
                        }
                        ChatMarkdownRenderer.renderInto(
                            container = mdBodyCol,
                            text = displayedText,
                            extraCodeSnippet = codeSnippet,
                            extraCodeLang = codeLanguage,
                            highlightQuery = highlightQuery,
                            selectableText = !isStreaming,
                            streamingTailFade = isStreaming,
                            askLabel = L("询问 Milo", "Ask Milo"),
                            onAskAboutSelection = { selected -> insertSelectionIntoComposer(selected) },
                            onCopyCode = { copyText(it) },
                        )
                    } else {
                        renderSegmentedTimeline(
                            renderItem = renderItem,
                            plan = timelinePlan,
                            extraCodeSnippet = codeSnippet,
                            extraCodeLang = codeLanguage,
                            highlightQuery = highlightQuery,
                            isStreaming = isStreaming,
                            thinkingRaw = thinkingRaw,
                            allSteps = steps,
                            palette = p,
                        )
                    }

                    lastMdVisibleForMsgId = boundMsgId
                    mdBodyCol.animate().cancel()
                    mdBodyCol.alpha = 1f
                    mdBodyCol.translationY = 0f

                    val footerHint = resolveBottomStreamingHint(
                        isStreaming = isStreaming,
                        displayedText = displayedText,
                        thinkingRaw = thinkingRaw,
                        steps = steps,
                        hasInlineTools = timelinePlan.hasInlineTools,
                    )
                    if (footerHint != null) {
                        streamingFooterRow.visibility = View.VISIBLE
                        streamingFooterRow.bind(footerHint, p, active = true, textSizeSp = 12.5f)
                    } else {
                        streamingFooterRow.visibility = View.GONE
                        streamingFooterRow.bind("", p, active = false)
                    }
                }
            }

            private fun renderSegmentedTimeline(
                renderItem: ChatRenderItem,
                plan: MessageTimelinePlan,
                extraCodeSnippet: String?,
                extraCodeLang: String?,
                highlightQuery: String?,
                isStreaming: Boolean,
                thinkingRaw: String,
                allSteps: List<BotProcessStep>,
                palette: ThemePalette,
            ) {
                val segs = plan.segments
                val lastTextIdx = segs.indexOfLast { it is TimelineSegment.TextChunk }
                val needsStandaloneCode = !extraCodeSnippet.isNullOrBlank() && lastTextIdx < 0
                val desiredKeys = buildList {
                    segs.forEachIndexed { idx, seg ->
                        when (seg) {
                            is TimelineSegment.TextChunk -> add("md:$idx")
                            is TimelineSegment.ToolGroup -> add("tg:${seg.groupKey}")
                        }
                    }
                    if (needsStandaloneCode) add("md:code")
                }

                if (lastTimelineSlotKeys != desiredKeys) {
                    val isPurePrefixAppend = lastTimelineSlotKeys.isNotEmpty() &&
                        desiredKeys.size > lastTimelineSlotKeys.size &&
                        mdBodyCol.childCount == lastTimelineSlotKeys.size &&
                        lastTimelineSlotKeys.indices.all { lastTimelineSlotKeys[it] == desiredKeys[it] }

                    fun createTimelineSlotView(key: String): View = if (key.startsWith("tg:")) {
                        InlineToolGroupCardView(context).apply {
                            tag = key
                            onToggleExpand = { groupKey, currentlyExpanded, _ ->
                                if (currentlyExpanded) {
                                    expandedToolGroupKeys.remove(groupKey)
                                } else {
                                    expandedToolGroupKeys.add(groupKey)
                                }
                                collapsedLiveToolGroupKeys.remove(groupKey)
                                if (recyclerView.isComputingLayout) {
                                    recyclerView.post { submitMessagesToAdapter(forceReset = false) }
                                } else {
                                    submitMessagesToAdapter(forceReset = false)
                                }
                            }
                        }
                    } else {
                        LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            tag = key
                        }
                    }

                    if (isPurePrefixAppend) {
                        for (slotIdx in lastTimelineSlotKeys.size until desiredKeys.size) {
                            val key = desiredKeys[slotIdx]
                            mdBodyCol.addView(
                                createTimelineSlotView(key),
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                    if (slotIdx > 0) topMargin = dp(10f)
                                },
                            )
                        }
                    } else {
                        val existingCards = mutableMapOf<String, InlineToolGroupCardView>()
                        val existingMdCols = mutableMapOf<String, LinearLayout>()
                        for (i in 0 until mdBodyCol.childCount) {
                            val child = mdBodyCol.getChildAt(i)
                            val key = child.tag as? String ?: continue
                            if (child is InlineToolGroupCardView) {
                                existingCards[key] = child
                            } else if (child is LinearLayout) {
                                existingMdCols[key] = child
                            }
                        }
                        mdBodyCol.removeAllViews()
                        desiredKeys.forEachIndexed { slotIdx, key ->
                            val v: View = if (key.startsWith("tg:")) {
                                existingCards[key] ?: createTimelineSlotView(key)
                            } else {
                                existingMdCols[key] ?: createTimelineSlotView(key)
                            }
                            mdBodyCol.addView(
                                v,
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                    if (slotIdx > 0) topMargin = dp(10f)
                                },
                            )
                        }
                    }
                    lastTimelineSlotKeys = desiredKeys
                }

                segs.forEachIndexed { idx, seg ->
                    val child = mdBodyCol.getChildAt(idx) ?: return@forEachIndexed
                    when (seg) {
                        is TimelineSegment.TextChunk -> {
                            val mdSlot = child as? LinearLayout ?: return@forEachIndexed
                            val attachSnippet = idx == lastTextIdx
                            ChatMarkdownRenderer.renderInto(
                                container = mdSlot,
                                text = seg.text,
                                extraCodeSnippet = if (attachSnippet) extraCodeSnippet else null,
                                extraCodeLang = if (attachSnippet) extraCodeLang else null,
                                highlightQuery = highlightQuery,
                                selectableText = !isStreaming,
                                streamingTailFade = isStreaming && idx == lastTextIdx,
                                askLabel = L("询问 Milo", "Ask Milo"),
                                onAskAboutSelection = { selected -> insertSelectionIntoComposer(selected) },
                                onCopyCode = { copyText(it) },
                            )
                        }
                        is TimelineSegment.ToolGroup -> {
                            val card = child as? InlineToolGroupCardView ?: return@forEachIndexed
                            val expanded = renderItem.expandedToolGroupKeys.contains(seg.groupKey)
                            card.bind(
                                groupKey = seg.groupKey,
                                steps = seg.steps,
                                allMessageSteps = allSteps,
                                thinkingText = thinkingRaw,
                                parentIsStreaming = isStreaming,
                                isExpanded = expanded,
                                palette = palette,
                            )
                        }
                    }
                }
                if (needsStandaloneCode) {
                    val codeSlot = mdBodyCol.getChildAt(segs.size) as? LinearLayout
                    if (codeSlot != null) {
                        ChatMarkdownRenderer.renderInto(
                            container = codeSlot,
                            text = "",
                            extraCodeSnippet = extraCodeSnippet,
                            extraCodeLang = extraCodeLang,
                            highlightQuery = highlightQuery,
                            selectableText = !isStreaming,
                            askLabel = L("询问 Milo", "Ask Milo"),
                            onAskAboutSelection = { selected -> insertSelectionIntoComposer(selected) },
                            onCopyCode = { copyText(it) },
                        )
                    }
                }
            }

            fun bind(renderItem: ChatRenderItem) {
                val msg = renderItem.message
                val p = AppStore.palette
                val isSearchMatch = renderItem.highlightQuery != null
                val activeQuery = renderItem.highlightQuery

                if (animatedEntryMsgIds.add(msg.id) &&
                    ValueAnimator.areAnimatorsEnabled() &&
                    recyclerView.isAttachedToWindow
                ) {
                    root.animate().cancel()
                    root.alpha = 0f
                    root.translationY = dpF(8f)
                    root.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(MiloMotion.STANDARD_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .start()
                } else {
                    root.animate().cancel()
                    root.alpha = 1f
                    root.translationY = 0f
                }

                if (msg.isUser) {
                    boundMsgId = msg.id
                    boundIsUser = true
                    resetAssistantSlots()
                    root.removeAllViews()
                    root.gravity = Gravity.END
                    root.setPadding(0, 0, 0, 0)
                    root.background = null
                    if (msg.attachments.isNotEmpty()) {
                        val attScroll = buildMessageAttachmentsView(
                            attachments = msg.attachments,
                            alignEnd = true,
                            isSearchMatch = isSearchMatch,
                            onLongPress = { v -> showUserMessageMenu(v, targetChatSession(), msg) },
                        )
                        root.addView(
                            attScroll,
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                            ).apply {
                                if (msg.text.isNotBlank()) bottomMargin = dp(6f)
                            },
                        )
                    }
                    if (msg.text.isNotBlank() || msg.attachments.isEmpty()) {
                        val fontScale = AppStore.chatFontScale.scaleFactor
                        val bubble = TextView(context).apply {
                            text = ChatMarkdownRenderer.formatUserText(
                                context = context,
                                text = msg.text,
                                highlightQuery = activeQuery,
                                textColor = p.userChatBubbleText,
                                scaleFactor = fontScale,
                            )
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * fontScale)
                            setTextColor(p.userChatBubbleText)
                            applyReadableBodyStyle()
                            setLineSpacing(dpF(5.5f), 1f)
                            setPadding(dp(16f), dp(11.5f), dp(16f), dp(11.5f))
                            background = when {
                                isSearchMatch ->
                                    roundedBg(p.userChatBubble, dpF(20f), dp(1.5f).coerceAtLeast(1), p.accent)
                                bubbleNeedsContrastOutline(p.userChatBubble, p.bgChat) ->
                                    roundedBg(p.userChatBubble, dpF(20f), dp(0.8f).coerceAtLeast(1), p.borderStrong)
                                else ->
                                    roundedBg(p.userChatBubble, dpF(20f))
                            }
                            maxWidth = (context.resources.displayMetrics.widthPixels * 0.80f).toInt()
                            setMiloLongClickListener {
                                showUserMessageMenu(it, targetChatSession(), msg)
                                true
                            }
                        }
                        ChatMarkdownRenderer.attachLinkTapSupport(bubble)
                        root.addView(bubble, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    }
                } else {
                    if (boundIsUser != false || boundMsgId != msg.id) {
                        resetAssistantSlots()
                        lastMdVisibleForMsgId = if (renderItem.isStreaming && msg.text.isBlank()) null else msg.id
                    }
                    boundMsgId = msg.id
                    boundIsUser = false
                    lastBoundRenderItem = renderItem
                    ensureAssistantSlots()
                    bindAssistantInPlace(renderItem)
                }
            }

            fun bindAssistantInPlace(renderItem: ChatRenderItem) {
                val msg = renderItem.message
                val p = AppStore.palette
                val isSearchMatch = renderItem.highlightQuery != null
                val activeQuery = renderItem.highlightQuery
                lastBoundRenderItem = renderItem

                root.gravity = Gravity.START
                if (isSearchMatch) {
                    root.setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                    root.background = roundedBg(p.accentSoft, dpF(16f))
                } else {
                    root.setPadding(0, 0, 0, 0)
                    root.background = null
                }

                val tagParts = msg.modelTag?.split("·")?.map { it.trim() }.orEmpty()
                val resolvedProvider = msg.providerName
                    ?: tagParts.firstOrNull()?.takeIf { it in AppStore.availableProviders() }
                    ?: renderItem.resolvedFallbackProvider
                val resolvedModel = msg.modelName
                    ?: tagParts.getOrNull(1)?.takeIf { it.isNotEmpty() }
                    ?: msg.modelTag?.takeIf { !it.contains("·") }
                    ?: renderItem.resolvedFallbackModel
                val rawEffortFromTag = tagParts.firstOrNull {
                    it.startsWith("思考:") || it.startsWith("推理:") ||
                        it.startsWith("Thinking:") || it.startsWith("Reasoning:")
                }?.substringAfter(":")?.trim()?.takeIf { it.isNotEmpty() }
                val rawEffort = msg.effortLabel?.trim()?.takeIf { it.isNotEmpty() } ?: rawEffortFromTag
                val resolvedEffort = rawEffort?.let { raw ->
                    ReasoningEffort.entries
                        .firstOrNull { it.name.equals(raw, ignoreCase = true) }
                        ?.labelForProvider(resolvedProvider)
                        ?: MiloL10n.localize(raw)
                }

                val headerSig = "$resolvedProvider|$resolvedModel|${resolvedEffort.orEmpty()}|${p.isDark}|${MiloL10n.isEnglish}"
                if (lastHeaderSig != headerSig) {
                    lastHeaderSig = headerSig
                    headerHost.removeAllViews()
                    val pillFill = ColorUtils.blendARGB(
                        p.bgChat,
                        p.bgElevated,
                        if (p.isDark) 0.50f else 0.72f,
                    )
                    val pillBorder = if (p.isDark) 0x18FFFFFF else 0x12000000
                    val headerPill = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(26f)
                        setPadding(dp(8.5f), dp(4.5f), dp(9.5f), dp(4.5f))
                        background = roundedBg(
                            fillColor = pillFill,
                            radiusPx = dpF(11f),
                            strokeWidthPx = dp(0.6f).coerceAtLeast(1),
                            strokeColor = pillBorder,
                        )
                    }
                    headerPill.addView(
                        ImageView(context).apply {
                            setImageDrawable(ProviderLogoDrawable(resolvedProvider, p.textPrimary))
                        },
                        LinearLayout.LayoutParams(dp(14.5f), dp(14.5f)).apply {
                            marginEnd = dp(6.5f)
                        },
                    )
                    headerPill.addView(
                        TextView(context).apply {
                            text = resolvedModel
                            textSize = 12.5f
                            typeface = fontSemibold
                            setTextColor(p.textPrimary)
                            includeFontPadding = false
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            maxWidth = (context.resources.displayMetrics.widthPixels * 0.54f).toInt()
                        },
                    )
                    if (!resolvedEffort.isNullOrBlank()) {
                        headerPill.addView(
                            View(context).apply {
                                background = roundedBg(
                                    fillColor = if (p.isDark) 0x26FFFFFF else 0x1C000000,
                                    radiusPx = dpF(0.5f),
                                )
                            },
                            LinearLayout.LayoutParams(
                                dp(1f).coerceAtLeast(1),
                                dp(10.5f),
                            ).apply {
                                marginStart = dp(7.5f)
                                marginEnd = dp(7.5f)
                            },
                        )
                        headerPill.addView(
                            TextView(context).apply {
                                text = L("思考 · $resolvedEffort", "Thinking · $resolvedEffort")
                                textSize = 11.5f
                                typeface = fontMedium
                                setTextColor(p.textSecondary)
                                includeFontPadding = false
                                maxLines = 1
                            },
                        )
                    }
                    headerHost.addView(
                        headerPill,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                }

                val thinkingRaw = msg.thinkingText?.trim().orEmpty()
                val steps = filterDisplayProcessSteps(msg.processSteps)
                val displayedText = if (renderItem.isStreaming && streamingPacerMsgId == msg.id) {
                    var end = streamingDisplayedLen.coerceIn(0, msg.text.length)
                    if (end in 1 until msg.text.length && Character.isHighSurrogate(msg.text[end - 1])) {
                        end -= 1
                    }
                    if (end >= msg.text.length) msg.text else msg.text.substring(0, end)
                } else {
                    msg.text
                }
                val timelinePlan = buildMessageTimelineSegments(
                    msgId = msg.id,
                    displayedText = displayedText,
                    steps = steps,
                    isStreaming = renderItem.isStreaming,
                    fullTextLengthCodePoints = msg.text.codePointCount(0, msg.text.length),
                )
                val topTraceSteps = timelinePlan.legacyTopSteps
                val hasProcessTrace = if (timelinePlan.hasInlineTools) {
                    thinkingRaw.isNotEmpty() || topTraceSteps.isNotEmpty()
                } else {
                    (renderItem.isStreaming && displayedText.isBlank()) || thinkingRaw.isNotEmpty() || topTraceSteps.isNotEmpty()
                }
                if (!hasProcessTrace) {
                    if (traceHost.visibility != View.GONE) {
                        traceHost.visibility = View.GONE
                    }
                } else {
                    if (traceHost.visibility != View.VISIBLE) {
                        traceHost.visibility = View.VISIBLE
                    }
                    val midTextStepsRunning = timelinePlan.hasInlineTools &&
                        timelinePlan.segments.filterIsInstance<TimelineSegment.ToolGroup>().any { grp ->
                            grp.steps.any { resolveEffectiveStepStatus(it, parentIsStreaming = true) == "running" }
                        }
                    val topHasRunningStep = topTraceSteps.any { resolveEffectiveStepStatus(it, parentIsStreaming = true) == "running" }
                    val topTraceStreaming = renderItem.isStreaming && !midTextStepsRunning && (displayedText.isBlank() || topHasRunningStep)
                    val traceInfo = computeTraceHeaderPresentation(
                        isStreaming = topTraceStreaming,
                        msgText = msg.text,
                        thinkingRaw = thinkingRaw,
                        steps = topTraceSteps,
                        isExpanded = renderItem.processExpanded,
                    )
                    traceCardView.bind(
                        msgId = msg.id,
                        isStreaming = topTraceStreaming,
                        isExpanded = renderItem.processExpanded,
                        traceTitle = traceInfo.title,
                        rightMeta = traceInfo.rightMeta,
                        isFatalError = traceInfo.isFatalError,
                        thinkingRaw = thinkingRaw,
                        steps = topTraceSteps,
                        streamStartUptimeMs = renderItem.streamStartUptimeMs,
                        palette = p,
                        allMessageSteps = steps,
                    )
                }

                if (msg.attachments.isEmpty()) {
                    if (attachmentsHost.visibility != View.GONE) {
                        attachmentsHost.visibility = View.GONE
                        attachmentsHost.removeAllViews()
                    }
                    lastAttachmentsSig = null
                } else {
                    val attSig = "${msg.id}|${msg.attachments.hashCode()}|${p.isDark}|$isSearchMatch"
                    attachmentsHost.visibility = View.VISIBLE
                    if (lastAttachmentsSig != attSig) {
                        lastAttachmentsSig = attSig
                        attachmentsHost.removeAllViews()
                        attachmentsHost.addView(
                            buildMessageAttachmentsView(
                                attachments = msg.attachments,
                                alignEnd = false,
                                isSearchMatch = isSearchMatch,
                            ),
                            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                        )
                    }
                }

                renderMarkdownAndWaiting(
                    renderItem = renderItem,
                    displayedText = displayedText,
                    codeSnippet = msg.codeSnippet,
                    codeLanguage = msg.codeLanguage,
                    highlightQuery = activeQuery,
                    isStreaming = renderItem.isStreaming,
                    hasProcessTrace = hasProcessTrace,
                    processExpanded = renderItem.processExpanded,
                    thinkingRaw = thinkingRaw,
                    steps = steps,
                    timelinePlan = timelinePlan,
                )

                val appCard = msg.approvalCard
                val diffCard = msg.runDiffCard
                if (appCard == null && diffCard == null) {
                    if (cardsHost.visibility != View.GONE) {
                        cardsHost.visibility = View.GONE
                        cardsHost.removeAllViews()
                    }
                    lastCardsSig = null
                } else {
                    val cardsSig = "${msg.id}|${appCard?.hashCode()}|${diffCard?.hashCode()}|${p.isDark}|${MiloL10n.isEnglish}"
                    cardsHost.visibility = View.VISIBLE
                    if (lastCardsSig != cardsSig) {
                        lastCardsSig = cardsSig
                        cardsHost.removeAllViews()
                        if (appCard != null) {
                            val cardBox = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                                background = roundedBg(p.bgElevated, dpF(12f), dp(0.75f).coerceAtLeast(1), p.borderStrong)
                            }
                            val topRow = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            topRow.addView(
                                TextView(context).apply {
                                    text = L("权限审批 · ${appCard.riskLabel}", "Approval · ${MiloL10n.localize(appCard.riskLabel)}")
                                    textSize = 11.5f
                                    typeface = fontSemibold
                                    setTextColor(p.warning)
                                },
                                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                            )
                            val decColor = when (appCard.decision) {
                                ApprovalDecision.APPROVED -> p.success
                                ApprovalDecision.REJECTED -> p.danger
                                ApprovalDecision.PENDING -> p.warning
                            }
                            val decText = when (appCard.decision) {
                                ApprovalDecision.APPROVED -> L("已批准", "Approved")
                                ApprovalDecision.REJECTED -> L("已拒绝", "Rejected")
                                ApprovalDecision.PENDING -> L("待确认", "Pending")
                            }
                            topRow.addView(
                                TextView(context).apply {
                                    text = decText
                                    textSize = 11.5f
                                    typeface = fontMedium
                                    setTextColor(decColor)
                                },
                            )
                            cardBox.addView(topRow)
                            cardBox.addView(
                                TextView(context).apply {
                                    text = MiloL10n.localize(appCard.title)
                                    textSize = 13.5f
                                    typeface = fontSemibold
                                    setTextColor(p.textPrimary)
                                },
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                    topMargin = dp(4f)
                                },
                            )
                            if (appCard.commandPreview.isNotBlank()) {
                                cardBox.addView(
                                    TextView(context).apply {
                                        text = appCard.commandPreview
                                        textSize = 12f
                                        typeface = android.graphics.Typeface.MONOSPACE
                                        setTextColor(p.textSecondary)
                                        maxLines = 4
                                        ellipsize = TextUtils.TruncateAt.END
                                    },
                                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                        topMargin = dp(4f)
                                    },
                                )
                            }
                            if (appCard.decision == ApprovalDecision.PENDING) {
                                val btnRow = LinearLayout(context).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = Gravity.CENTER_VERTICAL
                                }
                                val cardId = appCard.id
                                fun approvalButton(label: String, primary: Boolean, approve: Boolean) = TextView(context).apply {
                                    text = label
                                    textSize = 13f
                                    typeface = fontSemibold
                                    gravity = Gravity.CENTER
                                    setPadding(dp(16f), dp(7f), dp(16f), dp(7f))
                                    setTextColor(if (primary) p.onAccent else p.textPrimary)
                                    background = if (primary) {
                                        roundedBg(p.accent, dpF(9f), 0, p.accent)
                                    } else {
                                        roundedBg(p.bgElevated, dpF(9f), dp(0.75f).coerceAtLeast(1), p.borderStrong)
                                    }
                                    isClickable = true
                                    setOnClickListener {
                                        if (AppStore.resolveChatApproval(cardId, approve)) {
                                            for (i in 0 until btnRow.childCount) btnRow.getChildAt(i).isEnabled = false
                                            btnRow.alpha = 0.5f
                                        } else {
                                            com.nexusai.app.ui.components.MiloToast.show(
                                                context,
                                                L("当前未连接电脑，请恢复连接后再试", "Not connected to host; reconnect and try again"),
                                            )
                                        }
                                    }
                                }
                                btnRow.addView(approvalButton(L("允许", "Allow"), primary = true, approve = true))
                                btnRow.addView(
                                    approvalButton(L("拒绝", "Deny"), primary = false, approve = false),
                                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                        leftMargin = dp(8f)
                                    },
                                )
                                cardBox.addView(
                                    btnRow,
                                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                        topMargin = dp(8f)
                                    },
                                )
                            }
                            cardsHost.addView(
                                cardBox,
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                    bottomMargin = if (diffCard != null) dp(6f) else 0
                                },
                            )
                        }
                        if (diffCard != null) {
                            val diffBox = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                                background = roundedBg(p.bgElevated, dpF(12f), dp(0.75f).coerceAtLeast(1), p.borderStrong)
                            }
                            val headerRow = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            headerRow.addView(
                                TextView(context).apply {
                                    text = L("代码变更摘要", "Code Changes")
                                    textSize = 11.5f
                                    typeface = fontSemibold
                                    setTextColor(p.accent)
                                },
                                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                            )
                            headerRow.addView(
                                TextView(context).apply {
                                    text = L(
                                        "${diffCard.files.size} 个文件",
                                        if (diffCard.files.size == 1) "1 file" else "${diffCard.files.size} files",
                                    )
                                    textSize = 11.5f
                                    typeface = fontRegular
                                    setTextColor(p.textMuted)
                                },
                            )
                            diffBox.addView(headerRow)
                            if (diffCard.summary.isNotBlank()) {
                                diffBox.addView(
                                    TextView(context).apply {
                                        text = MiloL10n.localize(diffCard.summary)
                                        textSize = 13f
                                        typeface = fontRegular
                                        setTextColor(p.textPrimary)
                                    },
                                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                        topMargin = dp(4f)
                                    },
                                )
                            }
                            val addColor = p.success
                            diffCard.files.take(6).forEach { file ->
                                val fRow = LinearLayout(context).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = Gravity.CENTER_VERTICAL
                                }
                                fRow.addView(
                                    TextView(context).apply {
                                        text = file.path
                                        textSize = 11.5f
                                        typeface = android.graphics.Typeface.MONOSPACE
                                        setTextColor(p.textSecondary)
                                        maxLines = 1
                                        ellipsize = TextUtils.TruncateAt.MIDDLE
                                    },
                                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
                                )
                                fRow.addView(
                                    TextView(context).apply {
                                        text = "+${file.additions}"
                                        textSize = 11.5f
                                        typeface = android.graphics.Typeface.MONOSPACE
                                        setTextColor(addColor)
                                    },
                                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) },
                                )
                                fRow.addView(
                                    TextView(context).apply {
                                        text = "-${file.deletions}"
                                        textSize = 11.5f
                                        typeface = android.graphics.Typeface.MONOSPACE
                                        setTextColor(p.danger)
                                    },
                                )
                                diffBox.addView(
                                    fRow,
                                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                                        topMargin = dp(3f)
                                    },
                                )
                            }
                            cardsHost.addView(
                                diffBox,
                                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
                            )
                        }
                    }
                }

                if (renderItem.isStreaming) {
                    actionsHost.minimumHeight = dp(48f)
                    if (actionsHost.visibility != View.INVISIBLE) {
                        actionsHost.animate().cancel()
                        actionsHost.alpha = 0f
                        actionsHost.visibility = View.INVISIBLE
                    }
                    lastActionsSig = null
                } else {
                    val wasStreamingHidden = actionsHost.visibility == View.INVISIBLE && lastActionsSig == null
                    actionsHost.minimumHeight = 0
                    actionsHost.visibility = View.VISIBLE
                    val curSessionForActions = targetChatSession()
                    val canRegenerateHere = renderItem.canRegenerate
                    val actionsSig = "${msg.id}|${msg.text.length}|${msg.text.hashCode()}|${msg.codeSnippet.orEmpty().hashCode()}|${msg.codeLanguage.orEmpty()}|${p.isDark}|${p.accent}|$resolvedModel|${MiloL10n.isEnglish}|${curSessionForActions.isLocked}|${curSessionForActions.isArchived}|$canRegenerateHere"
                    if (lastActionsSig != actionsSig) {
                        lastActionsSig = actionsSig
                        actionsHost.removeAllViews()
                        val msgActionsRow = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, dp(4f), 0, 0)
                            clipChildren = false
                            clipToPadding = false
                        }
                        if (wasStreamingHidden && ValueAnimator.areAnimatorsEnabled()) {
                            actionsHost.animate().cancel()
                            actionsHost.alpha = 0f
                            actionsHost.animate()
                                .alpha(1f)
                                .setDuration(340L)
                                .setInterpolator(MiloMotion.EASE_OUT)
                                .start()
                        } else {
                            actionsHost.animate().cancel()
                            actionsHost.alpha = 1f
                        }
                        val fullCopy = if (!msg.codeSnippet.isNullOrBlank()) {
                            val lang = msg.codeLanguage.orEmpty()
                            if (msg.text.isBlank()) {
                                "```$lang\n${msg.codeSnippet}\n```"
                            } else {
                                "${msg.text}\n\n```$lang\n${msg.codeSnippet}\n```"
                            }
                        } else {
                            msg.text
                        }

                        fun makeActionIconBtn(
                            icon: AppIcon,
                            desc: String,
                            strokeDp: Float = 1.6f,
                            onTap: (FrameLayout, ImageView) -> Unit,
                        ): FrameLayout {
                            val iv = ImageView(context).apply {
                                setImageDrawable(AppIconDrawable(icon, p.textSecondary, dpF(strokeDp)))
                            }
                            return FrameLayout(context).apply {
                                contentDescription = desc
                                isClickable = true
                                isFocusable = true
                                layoutParams = LinearLayout.LayoutParams(
                                    dp(44f),
                                    dp(44f),
                                )
                                val iconLp = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
                                addView(iv, iconLp)
                                applyPressFeedback(p, isCircle = true)
                                setOnTouchListener { v, ev ->
                                    when (ev.actionMasked) {
                                        MotionEvent.ACTION_DOWN -> v.alpha = 0.52f
                                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.alpha = 1f
                                    }
                                    false
                                }
                                setOnClickListener { onTap(this, iv) }
                            }
                        }

                        var copyResetRunnable: Runnable? = null
                        val copyBtn = makeActionIconBtn(AppIcon.COPY, L("复制内容", "Copy"), strokeDp = 1.6f) { btn, iv ->
                            copyText(fullCopy)
                            iv.setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.accent, dpF(1.9f)))
                            copyResetRunnable?.let { btn.removeCallbacks(it) }
                            val restore = Runnable {
                                iv.setImageDrawable(AppIconDrawable(AppIcon.COPY, p.textSecondary, dpF(1.6f)))
                            }
                            copyResetRunnable = restore
                            btn.postDelayed(restore, 1200L)
                        }
                        val selectTextBtn = makeActionIconBtn(AppIcon.SELECT_TEXT, L("选择文本", "Select text")) { btn, _ ->
                            collapseComposer()
                            BotSheets.showSelectTextSheet(context, resolvedModel, fullCopy)
                        }
                        val forkBtn = makeActionIconBtn(AppIcon.FORK, L("创建分支", "Fork chat")) { btn, _ ->
                            collapseComposer()
                            ForkSessionSheet.show(context, targetChatSession(), msg)
                        }
                        msgActionsRow.addView(copyBtn)
                        msgActionsRow.addView(selectTextBtn)
                        if (canRegenerateHere) {
                            val regenerateBtn = makeActionIconBtn(AppIcon.REFRESH, L("重新生成", "Regenerate")) { btn, _ ->
                                val curSess = targetChatSession()
                                if (curSess.isLocked) {
                                    HapticsEngine.destructiveWarning(btn)
                                    MiloToast.show(
                                        context,
                                        L("会话已锁定，请先解锁后再重新生成", "Chat is locked; unlock it before regenerating"),
                                    )
                                } else if (curSess.isArchived) {
                                    HapticsEngine.destructiveWarning(btn)
                                    MiloToast.show(
                                        context,
                                        L("会话已归档，请先恢复后再重新生成", "Chat is archived; restore it before regenerating"),
                                    )
                                } else if (AppStore.regenerateAssistantMessage(curSess.id, msg.id)) {
                                    // Tracked automatically on next bind / turn.phase
                                } else {
                                    HapticsEngine.destructiveWarning(btn)
                                    MiloToast.show(
                                        context,
                                        AppStore.consumeLastToastMessage() ?: L("当前无法重新生成此回复", "Cannot regenerate this reply right now"),
                                    )
                                }
                            }
                            msgActionsRow.addView(regenerateBtn)
                        }
                        msgActionsRow.addView(forkBtn)
                        actionsHost.addView(
                            msgActionsRow,
                            FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.WRAP_CONTENT,
                            ).apply {
                                marginStart = -dp(11f)
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Zero-requestLayout morphing card whose background rect & outline shadow interpolate smoothly
 * between a 48dp ChatGPT-proportioned single-line capsule and a full 2-row composer card on the GPU.
 */
internal class ComposerMorphCard(context: Context) : FrameLayout(context) {

    var onMeasured: (() -> Unit)? = null

    private var morph = 0f
    private var currentTopInset = 0f
    val collapsedTopInsetPx: Float
        get() = currentTopInset
    private var currentRadius = context.dpF(BorderlessDockMath.COMPOSER_COLLAPSED_RADIUS_DP)
    private val bgDrawable = MorphDrawable(context.dpF(0.75f).coerceAtLeast(1f))

    init {
        background = bgDrawable
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(
                    0,
                    currentTopInset.roundToInt(),
                    view.width,
                    view.height,
                    currentRadius,
                )
            }
        }
        clipToOutline = true
        applySoftShadow(this, 6f)
    }

    fun setColors(fillColor: Int, strokeColor: Int) {
        bgDrawable.fillColor = fillColor
        bgDrawable.strokeColor = strokeColor
        bgDrawable.invalidateSelf()
    }

    fun setMorph(t: Float) {
        morph = t.coerceIn(0f, 1f)
        val maxInset = (height - dpF(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP)).coerceAtLeast(0f)
        currentTopInset = maxInset * (1f - morph)
        val collapsedR = dpF(BorderlessDockMath.COMPOSER_COLLAPSED_RADIUS_DP)
        currentRadius = collapsedR + (dpF(22f) - collapsedR) * morph
        bgDrawable.topInset = currentTopInset
        bgDrawable.radius = currentRadius
        bgDrawable.invalidateSelf()
        invalidateOutline()
        elevation = dpF(6f + 2f * morph)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        setMorph(morph)
        onMeasured?.invoke()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && ev.y < currentTopInset) {
            return false
        }
        return super.dispatchTouchEvent(ev)
    }

    private class MorphDrawable(strokePx: Float) : Drawable() {
        var fillColor: Int = 0xFFFFFFFF.toInt()
        var strokeColor: Int = 0x12000000
        var topInset: Float = 0f
        var radius: Float = 26f

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokePx
        }
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            val half = strokePaint.strokeWidth * 0.5f
            rect.set(
                b.left + half,
                b.top + topInset + half,
                b.right - half,
                b.bottom - half,
            )
            if (rect.height() <= 0f) return
            fillPaint.color = fillColor
            strokePaint.color = strokeColor
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}

/**
 * Pure GPU C-infinity atmospheric optical fade scrim for top chrome and status bar areas.
 * Uses an AGSL RuntimeShader with interleaved gradient noise dithering on Android 13+
 * and a dense 64-stop zero-plateau LUT LinearGradient fallback on earlier releases.
 */
internal class TopFadeScrimView(context: Context) : View(context) {
    var baseColor: Int = 0xFFFFFFFF.toInt()
        set(value) {
            if (field != value) {
                field = value
                updateShader()
                invalidate()
            }
        }

    var topSolidPx: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                updateShader()
                invalidate()
            }
        }

    var maxAlpha: Float = 1.0f
        set(value) {
            if (field != value) {
                field = value
                updateShader()
                invalidate()
            }
        }

    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val runtimeShader: Any? = if (Build.VERSION.SDK_INT >= 33) {
        runCatching {
            RuntimeShader(
                """
                uniform float2 resolution;
                uniform float maxAlpha;
                uniform float topSolidPx;
                layout(color) uniform half4 baseColor;

                half4 main(float2 fragCoord) {
                    float h = max(resolution.y, 1.0);
                    float y = clamp(fragCoord.y, 0.0, h);
                    float span = max(h - topSolidPx, 1.0);
                    float t = clamp((y - topSolidPx) / span, 0.0, 1.0);
                    float u = 1.0 - t;
                    float s = sin(u * 1.57079632679);
                    float a = clamp(maxAlpha * pow(max(s, 0.0), 2.35), 0.0, 1.0);
                    float ign = fract(52.9829189 * fract(0.06711056 * fragCoord.x + 0.00583715 * fragCoord.y)) - 0.5;
                    float ditherMask = smoothstep(0.0, 0.03, a) * smoothstep(1.0, 0.97, a);
                    float aDithered = clamp(a + (ign / 255.0) * ditherMask, 0.0, 1.0);
                    return half4(baseColor.rgb * half(aDithered), half(aDithered));
                }
                """.trimIndent(),
            )
        }.getOrNull()
    } else {
        null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateShader()
    }

    private fun updateShader() {
        if (height <= 0) return
        val h = height.toFloat()
        if (Build.VERSION.SDK_INT >= 33 && runtimeShader is RuntimeShader) {
            runtimeShader.setFloatUniform("resolution", width.toFloat().coerceAtLeast(1f), h)
            runtimeShader.setFloatUniform("maxAlpha", maxAlpha.coerceIn(0f, 1f))
            runtimeShader.setFloatUniform("topSolidPx", topSolidPx.coerceIn(0f, h * 0.45f))
            runtimeShader.setColorUniform("baseColor", (baseColor and 0x00FFFFFF) or (0xFF shl 24))
            fadePaint.shader = runtimeShader
            return
        }
        val solidFrac = (topSolidPx / h).coerceIn(0f, 0.45f)
        val (colors, stops) = buildTopAtmosphericGradientStops(
            baseColor = baseColor,
            maxAlpha = maxAlpha,
            topSolidFraction = solidFrac,
            steps = 64,
        )
        fadePaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            h,
            colors,
            stops,
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        if (!canvas.isHardwareAccelerated && Build.VERSION.SDK_INT >= 33 && fadePaint.shader is RuntimeShader) {
            return
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fadePaint)
    }
}

/**
 * Zero-layout-pass GPU optical fade scrim anchored just above the bottom composer / navigation bar.
 */
internal class BottomFadeScrimView(context: Context) : View(context) {
    var baseColor: Int = 0xFFFFFFFF.toInt()
        set(value) {
            if (field != value) {
                field = value
                updateShader()
                invalidate()
            }
        }

    var featherHeightDp: Float = 38f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var maxAlpha: Float = 0.92f
        set(value) {
            if (field != value) {
                field = value
                updateShader()
                invalidate()
            }
        }

    private var anchorTopPx: Float = -1f
    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var baseGradient: LinearGradient? = null
    private val shaderMatrix = Matrix()

    fun updateAnchorTop(anchorY: Float) {
        if (abs(anchorTopPx - anchorY) > 0.25f) {
            anchorTopPx = anchorY
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (baseGradient == null && h > 0) {
            updateShader()
        }
    }

    private fun updateShader() {
        val (colors, stops) = buildSmoothEdgeFadeStops(
            baseColor = baseColor,
            maxAlpha = maxAlpha,
            power = 1.25f,
            invertDirection = true,
            steps = 16,
        )
        baseGradient = LinearGradient(
            0f,
            0f,
            0f,
            1f,
            colors,
            stops,
            Shader.TileMode.CLAMP,
        ).also { fadePaint.shader = it }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0 || anchorTopPx < 0f) return
        val shader = baseGradient ?: return
        val featherPx = dpF(featherHeightDp).coerceAtLeast(dpF(16f))
        val fadeStartY = anchorTopPx - featherPx
        if (fadeStartY >= height.toFloat()) return
        shaderMatrix.setScale(1f, featherPx)
        shaderMatrix.postTranslate(0f, fadeStartY)
        shader.setLocalMatrix(shaderMatrix)
        canvas.drawRect(0f, maxOf(0f, fadeStartY), width.toFloat(), height.toFloat(), fadePaint)
    }
}

internal class LeftEdgeShadowView(context: Context) : View(context) {
    var isDark: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                updateShader()
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateShader()
    }

    private fun updateShader() {
        if (width <= 0) return
        val edgeColor = if (isDark) 0x3C000000 else 0x16000000
        paint.shader = LinearGradient(
            0f,
            0f,
            width.toFloat(),
            0f,
            0x00000000,
            edgeColor,
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width > 0 && height > 0) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }
}

internal object ChatQueuePresentationMath {
    fun visibleItems(items: List<BotQueuedPrompt>, expanded: Boolean): List<BotQueuedPrompt> =
        if (expanded || items.size <= 1) items else items.take(1)

    fun toggleLabel(totalCount: Int, expanded: Boolean, isEnglish: Boolean): String? {
        if (totalCount <= 1) return null
        return if (expanded) {
            if (isEnglish) "Collapse queue" else "收起队列"
        } else {
            if (isEnglish) "View all $totalCount" else "查看全部 $totalCount 条"
        }
    }
}

private class MaxHeightScrollView(
    context: Context,
    private val maxHeightPx: Int,
) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val capSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
        super.onMeasure(widthMeasureSpec, capSpec)
    }
}
