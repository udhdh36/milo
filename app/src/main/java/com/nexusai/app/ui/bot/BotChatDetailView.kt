package com.nexusai.app.ui.bot

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Editable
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
import android.view.animation.OvershootInterpolator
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
import com.nexusai.app.model.AttachmentUploadStatus
import com.nexusai.app.model.localizedProactiveKindBadge
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.AttachmentMediaPreview
import com.nexusai.app.core.BotAvatarAction
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.BotAvatarMood
import com.nexusai.app.core.BotAvatarMotionEngine
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.ComposerMiddleTriggerHost
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.installComposerPressFeedback
import com.nexusai.app.core.setMiloLongClickListener
import com.nexusai.app.core.L
import com.nexusai.app.core.LiquidGlassFrameLayout
import com.nexusai.app.core.LiquidGlassLinearLayout
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.ModelTriggerCapsuleLayout
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.TurnHapticOrchestrator
import com.nexusai.app.core.TurnHapticSnapshot
import com.nexusai.app.core.applyLiquidGlass
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applyReadableBodyStyle
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.circleBg
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.core.smootherStep01
import com.nexusai.app.ui.chat.BottomFadeScrimView
import com.nexusai.app.ui.chat.CappedThinkingScrollView
import com.nexusai.app.ui.chat.SelectableProseTextView
import com.nexusai.app.ui.chat.StreamingMarkdownStabilizer
import com.nexusai.app.ui.chat.filterDisplayProcessSteps
import com.nexusai.app.ui.chat.isAssistantErrorText
import com.nexusai.app.ui.chat.isAssistantInterruptedText
import com.nexusai.app.ui.chat.stableStepHapticKey
import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotBubbleReaction
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.ensureReadableAccentArgb
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotForwardRecord
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotReplyQuote
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.BotSideChat
import com.nexusai.app.model.BotTimeFormat
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.ComposerMediaAction
import com.nexusai.app.model.GroupDiscussionMode
import com.nexusai.app.model.MiniProgramItem
import com.nexusai.app.model.bubbleNeedsContrastOutline
import com.nexusai.app.model.computeBubbleRelativeLuminance
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.ChatMarkdownRenderer
import com.nexusai.app.ui.chat.ChatScrollMath
import com.nexusai.app.ui.chat.ComposerMorphCard
import com.nexusai.app.ui.chat.MdBlock
import com.nexusai.app.ui.miniprogram.localizedName
import com.nexusai.app.ui.chat.ModelSelectorSheet
import com.nexusai.app.ui.chat.TopFadeScrimView
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.BorderlessDockMath
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.MonochromeDialog
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

internal fun buildBotTurnHapticSnapshot(bubble: BotChatBubble): TurnHapticSnapshot {
    val thinkingRaw = bubble.thinkingText?.trim().orEmpty()
    val steps = filterDisplayProcessSteps(bubble.processSteps)
    val textTrimmed = bubble.text.trim()
    val isFailedStatus = bubble.deliveryStatus == BotDeliveryStatus.FAILED
    val isInterruptedStatus = bubble.deliveryStatus == BotDeliveryStatus.INTERRUPTED
    val isErr = isFailedStatus || isAssistantErrorText(textTrimmed)
    val isInterrupted = isInterruptedStatus || isAssistantInterruptedText(textTrimmed)
    val hasFatalStepError = isFailedStatus ||
        (textTrimmed.isEmpty() && thinkingRaw.isEmpty() && steps.isNotEmpty() && steps.all { it.isWarning })
    val nonWarningStepKeys = steps.filterNot { it.isWarning }.map { stableStepHapticKey(it) }
    val pendingInterventions = buildList {
        val ap = bubble.approvalCard
        if (ap != null && ap.decision == ApprovalDecision.PENDING) {
            add("ap:${ap.id}")
        }
        val qc = bubble.questionCard
        if (qc != null && qc.selectedOption.isNullOrBlank()) {
            add("q:${qc.id}")
        }
        val tk = bubble.takeoverCard
        if (tk != null && !tk.isResolved) {
            add("tk:${tk.id}")
        }
    }
    return TurnHapticSnapshot(
        turnId = bubble.id,
        isRunning = bubble.deliveryStatus == BotDeliveryStatus.REPLYING,
        thinkingText = thinkingRaw,
        nonWarningStepKeys = nonWarningStepKeys,
        hasFatalStepError = hasFatalStepError,
        answerText = textTrimmed,
        isErrorText = isErr,
        isInterruptedText = isInterrupted,
        pendingInterventionKeys = pendingInterventions,
    )
}

/**
 * Quiet Luxury Agentic Conversation View aligned with Tab 1:
 * - Symmetric Liquid Glass header over TopFadeScrimView
 * - Floating capsule composer with C++20 120Hz voice waveform + Steer/Queue controls
 * - High signal-to-noise Markdown bubbles & hairline action cards
 * - Zero-layout-pass WindowInsetsAnimationCompat IME tracking
 */
class BotChatDetailView(
    context: Context,
    private val onBack: () -> Unit,
    private val onOpenDrawer: () -> Unit = {},
    private val onOpenProfile: (String) -> Unit,
    private val onLaunchMiniProgram: (MiniProgramItem) -> Unit,
    private val onRequestComposerMedia: ((ComposerMediaAction, (List<ComposerAttachment>) -> Unit) -> Unit)? = null,
    private val isDockedTab: Boolean = false,
) : FrameLayout(context) {

    var onMultiSelectChanged: ((Boolean) -> Unit)? = null

    private var currentConvId: String = ""
    private var currentActiveSideChatId: String? = null
    private var currentActiveTopicId: String? = null
    private var isVoiceHoldMode: Boolean = false
    private var suppressDraftSync: Boolean = false
    private var replyingToBubble: BotChatBubble? = null
    private var scrollButtonVisible: Boolean = false
    private val stagedAttachments = mutableListOf<ComposerAttachment>()
    private val stagedAttachmentsByScope = HashMap<String, List<ComposerAttachment>>()
    private var unsubscribeUploadState: (() -> Unit)? = null
    private var unsubscribeTurnPhase: (() -> Unit)? = null

    // WeChat-style 多选 mode: row check marks, selection header and bottom action bar replace the composer.
    private var isMultiSelectMode: Boolean = false
    private val selectedBubbleIds = LinkedHashSet<String>()

    val isMultiSelectActive: Boolean
        get() = isMultiSelectMode

    // Chat-tab style 120Hz morph composer state
    private var morphFraction = 0f
    private var openingStartMorph = 0f
    private var isOpeningFlight = false
    private var manualExpanded = false
    private var isModelSheetOpen = false
    private var isCurrentConvGroup = false
    private var isPlusPopoverOpen = false
    private var fallbackAnimator: ValueAnimator? = null
    private val hardwareImeFallbackRunnable = Runnable {
        if (isAttachedToWindow && inputField.hasFocus() && !isVoiceHoldMode &&
            !lastImeAnimating && lastImeFraction == 0f && morphFraction < 0.99f
        ) {
            animateFallbackMorph(1f)
        }
    }

    // Side-chat capsule long-press drag-to-reorder & trash delete state
    private var lastTouchRawX = 0f
    private var lastTouchRawY = 0f
    private var dragSideConvId: String? = null
    private var dragSideChat: BotSideChat? = null
    private var dragInitialSideOrder: List<BotSideChat>? = null
    private var dragCurrentIdx: Int = -1
    private var dragOrderDirty: Boolean = false
    private var dragSourcePillView: View? = null
    private var dragSideRow: LinearLayout? = null
    private var dragSideScroll: HorizontalScrollView? = null
    private var dragFloatingPill: View? = null
    private var dragFingerOffsetX: Float = 0f
    private var dragFingerOffsetY: Float = 0f
    private var isHoveringTrash: Boolean = false
    private var dragReturnSpringX: ChoreographerSpringAnimator? = null
    private var dragReturnSpringY: ChoreographerSpringAnimator? = null

    // Zero-layout-pass IME tracking state (single-clock architecture matching SessionTabView)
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
    private var topSafeInsetPx = 0

    // Same-frame bottom pinning & 120Hz Choreographer streaming pacer
    private var userDetachedFromBottomDuringStream = false
    private var pendingPinBottomOnPreDraw = false
    private var pendingPinAnchoredToTurn = false
    private var isPinPreDrawListenerAttached = false
    private var forceBottomOnNextBind = false
    private var lastConsumedBotEntryScrollSeq = -1
    private var entryBottomLatchDeadlineMs = 0L
    private var pinPreDrawSkipCount = 0

    val isUserDetachedFromBottom: Boolean
        get() = userDetachedFromBottomDuringStream

    fun prepareForFreshEntry() {
        forceBottomOnNextBind = true
        userDetachedFromBottomDuringStream = false
        entryBottomLatchDeadlineMs = SystemClock.uptimeMillis() + 550L
    }

    private fun isEntryBottomLatchActive(): Boolean =
        entryBottomLatchDeadlineMs > 0L &&
            SystemClock.uptimeMillis() <= entryBottomLatchDeadlineMs &&
            !userDetachedFromBottomDuringStream &&
            adapter.flashBubbleId == null

    private fun cancelBottomPinLatch() {
        entryBottomLatchDeadlineMs = 0L
        pinPreDrawSkipCount = 0
        detachPinPreDrawListener()
    }

    private fun computeTurnAnchorDecoratedTopPx(): Int? {
        val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return null
        val msgs = conv.activeMessages()
        if (msgs.isEmpty()) return null
        val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return null
        val viewportH = (recyclerView.height - recyclerView.paddingTop - recyclerView.paddingBottom).coerceAtLeast(1)
        val userIdx = msgs.indexOfLast { it.isFromUser && !it.isContextResetMarker }
        if (userIdx >= 0 && userIdx < msgs.lastIndex) {
            val userView = lm.findViewByPosition(userIdx)
            if (userView != null && lm.getDecoratedMeasuredHeight(userView) <= (viewportH * 0.45f).roundToInt()) {
                return lm.getDecoratedTop(userView)
            }
            val firstBotView = lm.findViewByPosition(userIdx + 1)
            return if (firstBotView != null) lm.getDecoratedTop(firstBotView) else null
        }
        val lastView = lm.findViewByPosition(msgs.lastIndex)
        return if (lastView != null) lm.getDecoratedTop(lastView) else null
    }

    private val pinBottomPreDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (!pendingPinBottomOnPreDraw) {
            pinPreDrawSkipCount = 0
            detachPinPreDrawListener()
            return@OnPreDrawListener true
        }
        if (userDetachedFromBottomDuringStream || adapter.itemCount <= 0) {
            cancelBottomPinLatch()
            return@OnPreDrawListener true
        }
        if (recyclerView.visibility != View.VISIBLE || !recyclerView.isShown || recyclerView.width <= 0 || recyclerView.height <= 0) {
            // Stay armed until pushed or docked bot chat becomes visible and measured.
            return@OnPreDrawListener true
        }
        if (pendingPinAnchoredToTurn) {
            pendingPinBottomOnPreDraw = false
            pendingPinAnchoredToTurn = false
            pinPreDrawSkipCount = 0
            detachPinPreDrawListener()
            if (recyclerView.layoutManager?.isSmoothScrolling != true) {
                pinListToBottomImmediate(anchoredToTurn = true)
            }
            return@OnPreDrawListener true
        }
        when (ChatScrollMath.snapToBottomImmediate(recyclerView, adapter.itemCount, dp(72f))) {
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
                    updateScrollToBottomVisibility()
                    syncScrollToBottomButtonPosition()
                    true
                }
            }
            ChatScrollMath.BottomSnapResult.SETTLED_AT_BOTTOM -> {
                pendingPinBottomOnPreDraw = false
                pendingPinAnchoredToTurn = false
                pinPreDrawSkipCount = 0
                detachPinPreDrawListener()
                updateScrollToBottomVisibility()
                syncScrollToBottomButtonPosition()
                true
            }
        }
    }
    private var streamingPacerBubbleId: String? = null
    private var streamingDisplayedLen: Int = 0
    private var lastPacerFrameNs: Long = 0L
    private var isPacerFrameScheduled = false
    private var lastChromeSig: Long = Long.MIN_VALUE
    private val knownBotReactionKeys = HashSet<String>()
    private var hasSeededReactionKeys = false
    private val streamPacerCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            isPacerFrameScheduled = false
            val targetId = streamingPacerBubbleId ?: return
            val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return
            val targetBubble = conv.activeMessages().lastOrNull { it.id == targetId }
            if (targetBubble == null || targetBubble.deliveryStatus != BotDeliveryStatus.REPLYING || targetBubble.isFromUser) {
                stopStreamPacer()
                return
            }
            val fullText = targetBubble.text
            if (streamingDisplayedLen >= fullText.length) {
                lastPacerFrameNs = frameTimeNanos
                return
            }
            val elapsedMs = if (lastPacerFrameNs == 0L) 32f else ((frameTimeNanos - lastPacerFrameNs) / 1_000_000f)
            if (lastPacerFrameNs != 0L && elapsedMs < 28f && (fullText.length - streamingDisplayedLen) < 64) {
                scheduleStreamPacerFrame()
                return
            }
            val dtMs = elapsedMs.coerceIn(16f, 64f)
            lastPacerFrameNs = frameTimeNanos
            streamingDisplayedLen = ChatScrollMath.computeNextStreamCursor(streamingDisplayedLen, fullText, dtMs)
            val displayText = if (streamingDisplayedLen < fullText.length) fullText.substring(0, streamingDisplayedLen) else fullText
            if (adapter.patchStreamingBubble(targetId, displayText)) {
                if (!userDetachedFromBottomDuringStream) {
                    requestSameFramePinToBottom(anchoredToTurn = true)
                } else {
                    updateScrollToBottomVisibility()
                    syncScrollToBottomButtonPosition()
                }
            }
            if (streamingDisplayedLen < fullText.length) {
                scheduleStreamPacerFrame()
            }
        }
    }

    private fun isNearBottomPx(thresholdPx: Int = dp(48f)): Boolean {
        val itemCount = adapter.itemCount
        if (itemCount <= 0) return true
        val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return !recyclerView.canScrollVertically(1)
        val lastVis = lm.findLastVisibleItemPosition()
        if (lastVis == RecyclerView.NO_POSITION || lastVis < itemCount - 1) return false
        return ChatScrollMath.computeDistanceFromBottomPx(recyclerView, itemCount, thresholdPx) <= thresholdPx
    }

    private fun pinListToBottomImmediate(anchoredToTurn: Boolean = false) {
        val count = adapter.itemCount
        if (count <= 0) return
        if (anchoredToTurn) {
            if (!userDetachedFromBottomDuringStream) {
                val rem = ChatScrollMath.computeDistanceFromBottomPx(recyclerView, count, dp(72f))
                val scrollDy = ChatScrollMath.computeAnchoredStreamFollowDeltaPx(
                    distanceFromBottomPx = rem,
                    anchorDecoratedTopPx = computeTurnAnchorDecoratedTopPx(),
                    topAnchorLimitPx = recyclerView.paddingTop + dp(12f),
                )
                if (scrollDy > 0) {
                    recyclerView.scrollBy(0, scrollDy)
                }
            }
        } else {
            ChatScrollMath.snapToBottomImmediate(recyclerView, count, dp(72f))
        }
        updateScrollToBottomVisibility()
        syncScrollToBottomButtonPosition()
    }

    private fun ensurePinPreDrawListenerAttached() {
        if (!isPinPreDrawListenerAttached) {
            recyclerView.viewTreeObserver.addOnPreDrawListener(pinBottomPreDrawListener)
            isPinPreDrawListenerAttached = true
        }
    }

    private fun detachPinPreDrawListener() {
        pendingPinBottomOnPreDraw = false
        pendingPinAnchoredToTurn = false
        if (isPinPreDrawListenerAttached) {
            val vto = recyclerView.viewTreeObserver
            if (vto.isAlive) {
                vto.removeOnPreDrawListener(pinBottomPreDrawListener)
            }
            isPinPreDrawListenerAttached = false
        }
    }

    private fun requestSameFramePinToBottom(anchoredToTurn: Boolean = false) {
        if (userDetachedFromBottomDuringStream || adapter.itemCount <= 0) return
        if (anchoredToTurn) {
            // Disarm any residual 550ms cold-entry bottom latch once turn-anchored streaming starts.
            entryBottomLatchDeadlineMs = 0L
        }
        ensurePinPreDrawListenerAttached()
        pendingPinAnchoredToTurn = if (pendingPinBottomOnPreDraw) {
            pendingPinAnchoredToTurn && anchoredToTurn
        } else {
            anchoredToTurn
        }
        pendingPinBottomOnPreDraw = true
        pinPreDrawSkipCount = 0
        recyclerView.invalidate()
    }

    private fun scheduleStreamPacerFrame() {
        if (!isAttachedToWindow || isPacerFrameScheduled) return
        isPacerFrameScheduled = true
        Choreographer.getInstance().postFrameCallback(streamPacerCallback)
    }

    private fun stopStreamPacer() {
        if (isPacerFrameScheduled) {
            Choreographer.getInstance().removeFrameCallback(streamPacerCallback)
            isPacerFrameScheduled = false
        }
        streamingPacerBubbleId = null
        streamingDisplayedLen = 0
        lastPacerFrameNs = 0L
    }

    private fun displayedTextForBubble(item: BotChatBubble): String {
        if (item.id != streamingPacerBubbleId || item.deliveryStatus != BotDeliveryStatus.REPLYING || item.isFromUser) {
            return item.text
        }
        val len = streamingDisplayedLen.coerceIn(0, item.text.length)
        if (len >= item.text.length) return item.text
        val safeLen = if (len > 0 && Character.isHighSurrogate(item.text[len - 1])) len - 1 else len
        return item.text.substring(0, safeLen)
    }

    var isFrozenForExit: Boolean = false

    private val recyclerView = RecyclerView(context).apply {
        itemAnimator = null
        layoutManager = LinearLayoutManager(context)
        clipChildren = false
        clipToPadding = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        setPadding(dp(12f), dp(68f), dp(12f), dp(90f))
        com.nexusai.app.core.DisplayRefreshRateHelper.applyHighFrameRate(this)
    }

    // Floating Liquid Glass Top Chrome + Minimal Sub-bar (Tickets / Multi-Topics)
    private val topScrim = TopFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
    }
    private val bottomScrim = BottomFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
        maxAlpha = 1f
    }
    private val topChromeCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val topBar = FrameLayout(context).apply {
        setPadding(dp(14f), dp(8f), dp(14f), dp(6f))
        clipChildren = false
        clipToPadding = false
    }
    private val backBtn = LiquidGlassFrameLayout(context)
    private val backIcon = ImageView(context)
    private val headerIdentityCapsule = LiquidGlassLinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6f), dp(4f), dp(14f), dp(4f))
        minimumHeight = dp(40f)
        clipChildren = false
        clipToPadding = false
    }
    private val headerAvatarHolder = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }
    private var activeHeaderAvatarDrawable: BotAvatarDrawable? = null
    private var headerPresenceAnimRunning = false
    private var headerPresenceLastNanos = 0L
    private var lastHeaderRunState: BotRunState? = null
    private var dismissedMentionHintBubbleId: String? = null
    private var hasSeededTurnHaptics: Boolean = false
    private val knownSeededBotBubbleIds = HashSet<String>()
    private var currentConvMuted: Boolean = false
    private val turnHapticOrchestrator = TurnHapticOrchestrator(
        clockMs = { SystemClock.uptimeMillis() },
        scheduleDelayed = { delayMs, block ->
            val r = Runnable { block() }
            postDelayed(r, delayMs)
            val cancel: () -> Unit = { removeCallbacks(r) }
            cancel
        },
        canEmit = { isAttachedToWindow && isShown && hasWindowFocus() && !currentConvMuted },
        onEmit = { cue -> HapticsEngine.playTurnCue(recyclerView, cue) },
    )
    private val headerPresenceFrameCb = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!headerPresenceAnimRunning || !isAttachedToWindow || !isShown || isReduceMotionEnabled(context)) {
                headerPresenceAnimRunning = false
                headerPresenceLastNanos = 0L
                return
            }
            val dtSec = if (headerPresenceLastNanos == 0L) {
                1f / 120f
            } else {
                ((frameTimeNanos - headerPresenceLastNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.06f)
            }
            headerPresenceLastNanos = frameTimeNanos
            val dr = activeHeaderAvatarDrawable
            if (dr == null || !dr.stepFrame(dtSec)) {
                headerPresenceAnimRunning = false
                headerPresenceLastNanos = 0L
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun startHeaderPresenceAnim() {
        if (headerPresenceAnimRunning || !isAttachedToWindow || !isShown || isReduceMotionEnabled(context)) return
        val dr = activeHeaderAvatarDrawable
        if (dr == null || !dr.isAnimating) return
        headerPresenceAnimRunning = true
        headerPresenceLastNanos = 0L
        Choreographer.getInstance().postFrameCallback(headerPresenceFrameCb)
    }

    private fun triggerHeaderAvatarBurst(action: BotAvatarAction, durationSec: Float = action.naturalCycleSec.toFloat()) {
        val dr = activeHeaderAvatarDrawable ?: return
        if (isReduceMotionEnabled(context)) return
        dr.playOneShot(action, durationSec)
        startHeaderPresenceAnim()
    }

    private fun stopHeaderPresenceAnim() {
        if (!headerPresenceAnimRunning) return
        headerPresenceAnimRunning = false
        headerPresenceLastNanos = 0L
        Choreographer.getInstance().removeFrameCallback(headerPresenceFrameCb)
    }

    private val headerTitleCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val headerNameRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val nameView = TextView(context).apply {
        textSize = 15f
        typeface = fontSemibold
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        maxWidth = (resources.displayMetrics.widthPixels - dp(212f)).coerceAtLeast(dp(92f))
    }
    private val headerEmojiView = TextView(context).apply {
        textSize = 15f
        maxLines = 1
        includeFontPadding = false
        visibility = View.GONE
    }
    private var lastHeaderEmoji: String? = null
    private var lastStreamedBubbleId: String? = null
    private var lastStreamedTextLen: Int = 0
    private val headerStatusView = TextView(context).apply {
        textSize = 11f
        typeface = fontMedium
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        visibility = View.GONE
        maxWidth = (resources.displayMetrics.widthPixels - dp(188f)).coerceAtLeast(dp(96f))
    }
    private val moreBtn = LiquidGlassFrameLayout(context)
    private val moreIcon = ImageView(context)

    // 多选 header (replaces back / identity / more while selecting)
    private val multiSelectCancelBtn = LiquidGlassFrameLayout(context).apply { visibility = View.GONE }
    private val multiSelectCancelLabel = TextView(context).apply {
        text = L("取消", "Cancel")
        textSize = 14f
        typeface = fontMedium
        gravity = Gravity.CENTER
        setPadding(dp(16f), 0, dp(16f), 0)
    }
    private val multiSelectTitleCapsule = LiquidGlassLinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(16f), 0, dp(16f), 0)
        minimumHeight = dp(40f)
        visibility = View.GONE
    }
    private val multiSelectTitle = TextView(context).apply {
        textSize = 15f
        typeface = fontSemibold
        maxLines = 1
        fontFeatureSettings = "tnum"
    }

    // 多选 bottom action bar (floats where the composer sits)
    private val multiSelectBar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
        visibility = View.GONE
        isClickable = true
        applySoftShadow(this, 10f)
    }
    private val multiSelectActionCells = mutableListOf<View>()

    // Sub-bar: Dispatcher Tickets / Multi-Topic Groups
    private val subBarWrap = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        setPadding(dp(14f), dp(2f), dp(14f), dp(6f))
        visibility = View.GONE
    }

    // Floating Bottom Composer Wrapper (GPU translationY only, aligned 1:1 with SessionTabView & ChatGPT proportions)
    private val bottomComposerWrap = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        setPadding(
            dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP),
            dp(BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP),
            dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP),
            dp(BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP),
        )
    }

    private val promptBandScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        visibility = View.GONE
        setPadding(dp(2f), 0, dp(2f), dp(6f))
        clipToPadding = false
    }
    private val promptBandRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private val attachmentStripScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        visibility = View.GONE
        clipToPadding = false
    }
    private val attachmentStripRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private val replyBannerWrap = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        setPadding(dp(12f), dp(7f), dp(10f), dp(7f))
        applySoftShadow(this, 2f)
    }

    // Group @-mention picker: inline chip strip above the composer (keeps the keyboard up).
    private val mentionStripScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        visibility = View.GONE
        setPadding(dp(2f), 0, dp(2f), dp(8f))
        clipToPadding = false
    }
    private val mentionStripRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private var mentionStripKey: String = ""

    /** Marker span so mention highlights can be cleared and re-applied on every edit. */
    private class MentionHighlightSpan(color: Int) : android.text.style.ForegroundColorSpan(color)

    private val trashIcon = ImageView(context)
    private val trashCircle = FrameLayout(context).apply {
        addView(trashIcon, LayoutParams(dp(32f), dp(32f), Gravity.CENTER))
    }
    private val trashLabel = TextView(context).apply {
        text = L("拖入删除", "Drag here to delete")
        textSize = 13.5f
        typeface = fontMedium
        gravity = Gravity.CENTER
    }
    private val trashDropWrap = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        visibility = View.GONE
        isClickable = false
        isFocusable = false
        addView(trashCircle, LinearLayout.LayoutParams(dp(72f), dp(72f)))
        addView(
            trashLabel,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f)
            },
        )
    }

    private val composerCard = ComposerMorphCard(context)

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
    private val composerMiddleHost = ComposerMiddleTriggerHost(context)

    private val inputField = EditText(context).apply {
        imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            isAutoHandwritingEnabled = false
        }
        hint = L("发消息给联系人…", "Message assistant…")
        textSize = 15.5f
        typeface = fontRegular
        background = null
        minHeight = dp(BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP)
        maxLines = 5
        gravity = Gravity.TOP or Gravity.START
        setPadding(dp(16f), dp(13f), dp(16f), dp(46f))
    }
    private val voiceHoldCapsule = VoiceHoldCapsuleView(
        context = context,
        onVoiceSent = { transcript ->
            if (currentConvId.isNotEmpty()) {
                AppStore.sendBotConversationMessage(currentConvId, transcript)
            }
        },
        onVoiceToTextEdit = { transcript ->
            isVoiceHoldMode = false
            syncVoiceModeUi()
            inputField.setText(transcript)
            inputField.setSelection(transcript.length)
            inputField.requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(inputField, InputMethodManager.SHOW_IMPLICIT)
        },
    ).apply { visibility = View.GONE }

    private val voiceBtn = FrameLayout(context)
    private val voiceIcon = ImageView(context)

    private val stopRunBtn = FrameLayout(context).apply {
        visibility = View.GONE
    }
    private val stopRunIcon = ImageView(context)

    private val steerBtn = TextView(context).apply {
        minimumWidth = dp(44f)
        isSingleLine = true
        text = L("引导", "Steer")
        textSize = 12f
        typeface = fontMedium
        gravity = Gravity.CENTER
        setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
        visibility = View.GONE
    }
    private val actionCircleBtn = FrameLayout(context)
    private val actionCircleIcon = ImageView(context)

    private val scrollToBottomBtn = LiquidGlassFrameLayout(context).apply {
        visibility = View.GONE
        alpha = 0f
        scaleX = 0.85f
        scaleY = 0.85f
    }
    private val scrollToBottomIcon = ImageView(context)

    private val adapter = BubbleAdapter()

    init {
        isClickable = true
        isFocusable = true

        backBtn.addView(backIcon, LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
        backBtn.setOnClickListener {
            collapseIme()
            if (isDockedTab) {
                onOpenDrawer()
            } else {
                onBack()
            }
        }

        headerIdentityCapsule.addView(
            headerAvatarHolder,
            LinearLayout.LayoutParams(dp(28f), dp(28f)).apply { marginEnd = dp(8f) },
        )
        headerNameRow.addView(
            nameView,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        headerNameRow.addView(
            headerEmojiView,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4f)
            },
        )
        headerTitleCol.addView(
            headerNameRow,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        headerTitleCol.addView(
            headerStatusView,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(1f)
            },
        )
        headerIdentityCapsule.addView(
            headerTitleCol,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        headerIdentityCapsule.setOnClickListener {
            val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return@setOnClickListener
            collapseIme()
            if (conv.kind == BotConvKind.GROUP) {
                AppStore.openBotGroupProfile(conv.id, fromChat = true)
            } else {
                onOpenProfile(conv.botId)
            }
        }

        moreBtn.addView(moreIcon, LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
        moreBtn.setOnClickListener { btn ->
            showTopMorePopover(btn)
        }

        backBtn.visibility = View.VISIBLE
        val topBtnSize = dp(MiloRadius.TOP_BAR_BTN_SIZE)
        topBar.addView(backBtn, LayoutParams(topBtnSize, topBtnSize, Gravity.START or Gravity.CENTER_VERTICAL))
        topBar.addView(
            headerIdentityCapsule,
            LayoutParams(LayoutParams.WRAP_CONTENT, topBtnSize, Gravity.CENTER),
        )
        topBar.addView(moreBtn, LayoutParams(topBtnSize, topBtnSize, Gravity.END or Gravity.CENTER_VERTICAL))

        multiSelectCancelBtn.addView(
            multiSelectCancelLabel,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER),
        )
        multiSelectCancelBtn.setOnClickListener {
            exitMultiSelectMode()
        }
        multiSelectTitleCapsule.addView(multiSelectTitle)
        topBar.addView(
            multiSelectCancelBtn,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(40f), Gravity.START or Gravity.CENTER_VERTICAL),
        )
        topBar.addView(
            multiSelectTitleCapsule,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(40f), Gravity.CENTER),
        )

        topChromeCol.addView(topBar)
        topChromeCol.addView(subBarWrap)

        recyclerView.adapter = adapter
        promptBandScroll.addView(promptBandRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        attachmentStripScroll.addView(attachmentStripRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        plusBtn.addView(plusIcon, LayoutParams(dp(18.5f), dp(18.5f), Gravity.CENTER))
        plusBtn.setOnClickListener { btn ->
            val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return@setOnClickListener
            if (!lastImeAnimating && morphFraction < 0.5f) {
                manualExpanded = true
                animateFallbackMorph(1f)
            }
            showComposerPlusPopover(btn, conv)
        }

        inlineModelTrigger.setOnClickListener { trigger ->
            val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return@setOnClickListener
            if (conv.kind == BotConvKind.GROUP) return@setOnClickListener
            isModelSheetOpen = true
            updateScrollToBottomVisibility()
            ModelSelectorSheet.showForConfig(
                context = context,
                anchorView = trigger,
                initialConfig = AppStore.currentBotConversationModelConfig(conv.id),
                onDismiss = {
                    isModelSheetOpen = false
                    updateScrollToBottomVisibility()
                    if (!isVoiceHoldMode && !lastImeAnimating && lastImeFraction == 0f &&
                        inputField.text.isNullOrBlank() && !hasComposerExtras()
                    ) {
                        manualExpanded = false
                        animateFallbackMorph(0f)
                    }
                },
            ) { prov, mdl, eff, perm, fast ->
                AppStore.setBotConversationModelConfig(
                    conversationId = conv.id,
                    providerName = prov,
                    modelName = mdl,
                    effort = eff,
                    permission = perm,
                    fastMode = fast,
                )
            }
        }

        composerCard.onMeasured = {
            applyMorphProgress(morphFraction)
            syncScrollToBottomButtonPosition()
            if (isListPaddedForOpenIme && !lastImeAnimating) {
                val atBottom = !recyclerView.canScrollVertically(1) || isEntryBottomLatchActive()
                updateListPadding()
                if (atBottom && !userDetachedFromBottomDuringStream && adapter.itemCount > 0) {
                    requestSameFramePinToBottom(anchoredToTurn = false)
                }
            } else if (!lastImeAnimating && lastImeFraction == 0f && isListPaddedForExpandedRest) {
                val atBottom = !recyclerView.canScrollVertically(1) || isEntryBottomLatchActive()
                updateListPadding()
                if (atBottom && !userDetachedFromBottomDuringStream && adapter.itemCount > 0) {
                    requestSameFramePinToBottom(anchoredToTurn = false)
                }
            }
        }
        inputField.setOnFocusChangeListener { _, hasFocus ->
            removeCallbacks(hardwareImeFallbackRunnable)
            if (hasFocus && !isVoiceHoldMode && !lastImeAnimating && lastImeFraction == 0f && morphFraction < 0.5f) {
                postDelayed(hardwareImeFallbackRunnable, 150L)
            }
        }
        inputField.setOnClickListener {
            removeCallbacks(hardwareImeFallbackRunnable)
            if (!isVoiceHoldMode && !lastImeAnimating && lastImeFraction == 0f && morphFraction < 0.5f) {
                postDelayed(hardwareImeFallbackRunnable, 150L)
            }
        }

        voiceBtn.addView(voiceIcon, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        voiceBtn.setOnClickListener {
            isVoiceHoldMode = !isVoiceHoldMode
            if (isVoiceHoldMode) {
                collapseIme()
            } else {
                inputField.requestFocus()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(inputField, InputMethodManager.SHOW_IMPLICIT)
            }
            syncVoiceModeUi()
        }

        inputField.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (!suppressDraftSync && currentConvId.isNotEmpty()) {
                        AppStore.updateBotConversationDraft(currentConvId, s?.toString().orEmpty())
                    }
                    applyMentionHighlights(s)
                    refreshMentionStrip()
                    refreshComposerActionVisuals()
                    if (!s.isNullOrEmpty() && !isVoiceHoldMode && morphFraction < 0.99f && !lastImeAnimating) {
                        animateFallbackMorph(1f)
                    }
                }
            },
        )

        stopRunBtn.addView(stopRunIcon, LayoutParams(dp(21f), dp(21f), Gravity.CENTER))
        stopRunBtn.setOnClickListener { stopCurrentRun(it) }

        steerBtn.setOnClickListener {
            val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId }
            val text = inputField.text?.toString().orEmpty()
            val attachmentsToSend = AppStore.resolveStagedAttachments(stagedAttachments)
            if ((text.isNotBlank() || attachmentsToSend.isNotEmpty()) && currentConvId.isNotEmpty()) {
                if (AppStore.hasFailedAttachments(attachmentsToSend)) {
                    MiloToast.show(
                        context,
                        L("有附件上传失败，请点击重试或移除后再发送", "Attachment upload failed. Tap to retry or remove before sending."),
                    )
                    return@setOnClickListener
                }
                if (AppStore.hasUploadingAttachments(attachmentsToSend)) {
                    MiloToast.show(
                        context,
                        L("附件正在上传中，请等待上传完成后再发送", "Attachments are uploading. Please wait until finished."),
                    )
                    return@setOnClickListener
                }
                val quote = buildActiveReplyQuote(conv)
                val sent = AppStore.sendBotConversationMessage(
                    conversationId = currentConvId,
                    text = text,
                    asSteer = true,
                    attachments = attachmentsToSend,
                    replyQuote = quote,
                )
                if (!sent) {
                    val msg = AppStore.consumeLastToastMessage()?.takeIf { it.isNotBlank() }
                        ?: L("未连接电脑，未发送，已保留内容和附件", "Not connected; draft and attachments preserved")
                    HapticsEngine.destructiveWarning(it)
                    MiloToast.show(context, msg)
                    return@setOnClickListener
                }
                inputField.setText("")
                stagedAttachments.clear()
                replyingToBubble = null
                rebuildReplyBanner()
                rebuildAttachmentStrip()
                HapticsEngine.messageSendPulse(it)
                updateListPadding()
            }
        }

        plusBtn.installComposerPressFeedback()
        inlineModelTrigger.installComposerPressFeedback()
        voiceBtn.installComposerPressFeedback()
        actionCircleBtn.installComposerPressFeedback()
        stopRunBtn.installComposerPressFeedback()
        steerBtn.installComposerPressFeedback()
        actionCircleBtn.addView(actionCircleIcon, LayoutParams(dp(17f), dp(17f), Gravity.CENTER))
        actionCircleBtn.setOnClickListener {
            val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId }
            val text = inputField.text?.toString().orEmpty()
            val attachmentsToSend = AppStore.resolveStagedAttachments(stagedAttachments)
            if ((text.isNotBlank() || attachmentsToSend.isNotEmpty()) && currentConvId.isNotEmpty()) {
                if (AppStore.hasFailedAttachments(attachmentsToSend)) {
                    MiloToast.show(
                        context,
                        L("有附件上传失败，请点击重试或移除后再发送", "Attachment upload failed. Tap to retry or remove before sending."),
                    )
                    return@setOnClickListener
                }
                if (AppStore.hasUploadingAttachments(attachmentsToSend)) {
                    MiloToast.show(
                        context,
                        L("附件正在上传中，请等待上传完成后再发送", "Attachments are uploading. Please wait until finished."),
                    )
                    return@setOnClickListener
                }
                val quote = buildActiveReplyQuote(conv)
                val sent = AppStore.sendBotConversationMessage(
                    conversationId = currentConvId,
                    text = text,
                    asSteer = false,
                    attachments = attachmentsToSend,
                    replyQuote = quote,
                )
                if (!sent) {
                    val msg = AppStore.consumeLastToastMessage()?.takeIf { it.isNotBlank() }
                        ?: L("未连接电脑，未发送，已保留内容和附件", "Not connected; draft and attachments preserved")
                    HapticsEngine.destructiveWarning(it)
                    MiloToast.show(context, msg)
                    return@setOnClickListener
                }
                inputField.setText("")
                stagedAttachments.clear()
                replyingToBubble = null
                rebuildReplyBanner()
                rebuildAttachmentStrip()
                HapticsEngine.messageSendPulse(it)
                updateListPadding()
            } else if (conv?.runState?.canStop == true) {
                stopCurrentRun(it)
            } else {
                isVoiceHoldMode = true
                collapseIme()
                syncVoiceModeUi()
            }
        }

        backBtn.contentDescription = if (isDockedTab) L("打开会话列表", "Open sidebar") else L("返回", "Back")
        moreBtn.contentDescription = L("会话详情", "Chat details")
        plusBtn.contentDescription = L("添加附件", "Add attachment")
        voiceBtn.contentDescription = L("语音输入", "Voice input")
        stopRunBtn.contentDescription = L("停止生成", "Stop generating")
        actionCircleBtn.contentDescription = L("发送消息", "Send message")
        scrollToBottomBtn.contentDescription = L("回到底部", "Scroll to bottom")

        composerMiddleHost.addView(inlineModelTrigger, LayoutParams(LayoutParams.WRAP_CONTENT, dp(44f)))
        bottomActionRow.addView(plusBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginEnd = dp(2f) })
        bottomActionRow.addView(
            composerMiddleHost,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) },
        )
        bottomActionRow.addView(
            voiceHoldCapsule,
            LinearLayout.LayoutParams(0, dp(44f), 1f).apply {
                marginStart = dp(4f)
                marginEnd = dp(5f)
            },
        )
        bottomActionRow.addView(voiceBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginEnd = 0 })
        bottomActionRow.addView(
            stopRunBtn,
            LinearLayout.LayoutParams(dp(44f), dp(44f)).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = dp(5f)
            },
        )
        bottomActionRow.addView(steerBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(44f)).apply { marginEnd = dp(5f) })
        bottomActionRow.addView(
            actionCircleBtn,
            LinearLayout.LayoutParams(dp(44f), dp(44f)).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
        )

        composerCard.addView(inputField, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        composerCard.addView(
            attachmentStripScroll,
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

        bottomComposerWrap.addView(promptBandScroll)
        bottomComposerWrap.addView(
            replyBannerWrap,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(2f)
                rightMargin = dp(2f)
                bottomMargin = dp(6f)
            },
        )
        mentionStripScroll.addView(mentionStripRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        bottomComposerWrap.addView(mentionStripScroll)
        bottomComposerWrap.addView(composerCard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bottomComposerWrap.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncScrollToBottomButtonPosition()
        }

        scrollToBottomBtn.addView(scrollToBottomIcon, LayoutParams(dp(16f), dp(16f), Gravity.CENTER))
        scrollToBottomBtn.onTouchDownPriority = {
            scrollToBottomBtn.parent?.requestDisallowInterceptTouchEvent(true)
            if (recyclerView.scrollState == RecyclerView.SCROLL_STATE_SETTLING) {
                recyclerView.stopScroll()
            }
        }
        scrollToBottomBtn.setOnClickListener {
            cancelBottomPinLatch()
            userDetachedFromBottomDuringStream = false
            scrollToLatestSmoothly()
        }
        recyclerView.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val dist = ChatScrollMath.computeDistanceFromBottomPx(rv, adapter.itemCount, dp(72f))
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
                    updateScrollToBottomVisibility()
                }

                override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        cancelBottomPinLatch()
                    }
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING && !isMultiSelectMode) {
                        if (lastImeFraction > 0.05f ||
                            (!isVoiceHoldMode && manualExpanded && inputField.text.isNullOrEmpty() && !hasComposerExtras())
                        ) {
                            collapseIme()
                        }
                    }
                }
            },
        )
        recyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!pendingPinBottomOnPreDraw &&
                isEntryBottomLatchActive() &&
                adapter.itemCount > 0 &&
                recyclerView.canScrollVertically(1)
            ) {
                requestSameFramePinToBottom(anchoredToTurn = false)
            }
            syncTopScrimScrollAlpha()
            schedulePostLayoutScrollBtnSync()
            syncBottomScrim()
        }
        topChromeCol.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val newH = bottom - top
            val oldH = oldBottom - oldTop
            if (newH != oldH && newH > 0) {
                val wasAtVeryTop = !recyclerView.canScrollVertically(-1)
                val hasActiveBottomPin = pendingPinBottomOnPreDraw || isEntryBottomLatchActive()
                syncTopScrimHeight()
                updateListPadding()
                if (ChatScrollMath.shouldResetTopChromeScroll(
                        hasActiveBottomPin = hasActiveBottomPin,
                        laidOutChildCount = recyclerView.childCount,
                        itemCount = adapter.itemCount,
                        canScrollUp = !wasAtVeryTop,
                        canScrollDown = recyclerView.canScrollVertically(1),
                    )
                ) {
                    (recyclerView.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
                } else if (hasActiveBottomPin && adapter.itemCount > 0 && !userDetachedFromBottomDuringStream) {
                    requestSameFramePinToBottom(anchoredToTurn = false)
                }
            }
        }

        topChromeCol.translationZ = dpF(8f)
        bottomComposerWrap.translationZ = dpF(6f)
        trashDropWrap.translationZ = dpF(12f)

        addView(recyclerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(topScrim, LayoutParams(LayoutParams.MATCH_PARENT, dp(140f), Gravity.TOP))
        addView(bottomScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(topChromeCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
        addView(
            trashDropWrap,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        addView(
            scrollToBottomBtn,
            LayoutParams(dp(40f), dp(40f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
        )
        addView(bottomComposerWrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        addView(
            multiSelectBar,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(64f), Gravity.BOTTOM).apply {
                marginStart = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
                marginEnd = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
                bottomMargin = dp(8f)
            },
        )
        applyMorphProgress(0f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            val maxTitleW = (w - dp(212f)).coerceAtLeast(dp(92f))
            nameView.maxWidth = maxTitleW
            headerStatusView.maxWidth = (w - dp(188f)).coerceAtLeast(dp(96f))
            syncBottomScrim()
            if (oldw > 0 && w != oldw) {
                recyclerView.post { adapter.notifyDataSetChanged() }
            }
        }
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            topChromeCol.setPadding(0, topPx, 0, 0)
            syncTopScrimHeight()
            updateListPadding()
        }
    }

    fun collapseIme(): Boolean {
        removeCallbacks(hardwareImeFallbackRunnable)
        manualExpanded = false
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val hadFocus = inputField.hasFocus()
        inputField.clearFocus()
        val hid = imm?.hideSoftInputFromWindow(inputField.windowToken, 0) == true
        if (!hid && !isVoiceHoldMode && inputField.text.isNullOrEmpty() && !hasComposerExtras() && lastImeFraction == 0f) {
            animateFallbackMorph(0f)
        }
        return hadFocus || hid
    }

    private fun hasComposerExtras(): Boolean =
        stagedAttachments.isNotEmpty() || replyingToBubble != null || mentionStripScroll.visibility == View.VISIBLE

    private fun syncComposerOverlayTranslations() {
        val inset = composerCard.collapsedTopInsetPx
        promptBandScroll.translationY = inset
        replyBannerWrap.translationY = inset
        mentionStripScroll.translationY = inset
    }

    private fun applyMorphProgress(t: Float) {
        val clamped = if (isVoiceHoldMode) 0f else t.coerceIn(0f, 1f)
        morphFraction = clamped
        composerCard.setMorph(clamped)

        val cardHeight = composerCard.height.toFloat().let {
            if (it > 0f) it else dpF(BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP)
        }
        val maxTopInset = (cardHeight - dpF(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP)).coerceAtLeast(dpF(42f))
        inputField.translationY = (maxTopInset + dpF(0.5f)) * (1f - clamped)
        inputField.translationX = dpF(28f) * (1f - clamped)

        val labelAlpha = if (isVoiceHoldMode) 0f else ((clamped - 0.18f) / 0.82f).coerceIn(0f, 1f)
        val revealOffset = dpF(5f) * (1f - clamped)
        val interactive = !isVoiceHoldMode && clamped > 0.6f

        attachmentStripScroll.alpha = labelAlpha
        attachmentStripScroll.translationY = -dpF(4f) * (1f - clamped)

        val showModelTrigger = !isVoiceHoldMode && !isCurrentConvGroup
        inlineModelTrigger.alpha = if (showModelTrigger) labelAlpha else 0f
        inlineModelTrigger.translationY = revealOffset
        inlineModelTrigger.visibility = when {
            !showModelTrigger -> View.GONE
            labelAlpha <= 0.02f -> View.INVISIBLE
            else -> View.VISIBLE
        }
        inlineModelTrigger.isClickable = showModelTrigger && interactive

        syncComposerOverlayTranslations()
        syncScrollToBottomButtonPosition()
    }

    private fun extraComposerExpandPx(): Int =
        (expandedCardHeightPx() - dp(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP)).coerceAtLeast(dp(42f))

    private fun settleRestListPaddingForMorph() {
        val wantExpandedPad = morphFraction > 0.95f && !isVoiceHoldMode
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
            lm.scrollToPositionWithOffset(anchorPos, targetScreenTop - topListPad())
        }
        updateScrollToBottomVisibility()
    }

    private fun animateFallbackMorph(target: Float) {
        val resolvedTarget = if (isVoiceHoldMode) 0f else target.coerceIn(0f, 1f)
        fallbackAnimator?.cancel()
        if (!isListPaddedForOpenIme && isListPaddedForExpandedRest && resolvedTarget < morphFraction - 0.05f) {
            isListPaddedForExpandedRest = false
            val extra = extraComposerExpandPx()
            val offset = recyclerView.computeVerticalScrollOffset().coerceAtLeast(0)
            val distFromBottom = ChatScrollMath.computeDistanceFromBottomPx(recyclerView, adapter.itemCount, dp(72f))
            val unscroll = minOf(offset, (extra - distFromBottom).coerceAtLeast(0)).coerceAtLeast(0)
            val scale = (unscroll.toFloat() / extra.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
            if (unscroll > 0) {
                recyclerView.scrollBy(0, -unscroll)
            }
            updateListPadding()
            recyclerView.translationY = -(morphFraction * extra) * scale
        }
        val extraExpandPx = extraComposerExpandPx().toFloat()
        if (abs(morphFraction - resolvedTarget) < 0.01f) {
            applyMorphProgress(resolvedTarget)
            if (!lastImeAnimating && lastImeFraction == 0f && !isListPaddedForOpenIme) {
                settleRestListPaddingForMorph()
            } else if (!isListPaddedForOpenIme) {
                val paddedExtra = if (isListPaddedForExpandedRest && !isVoiceHoldMode) extraExpandPx else 0f
                recyclerView.translationY = -(resolvedTarget * extraExpandPx - paddedExtra).coerceAtLeast(0f) * computeLiftScale(extraExpandPx.roundToInt())
            }
            topScrim.invalidate()
            return
        }
        val paddedExtra = if (isListPaddedForExpandedRest && !isVoiceHoldMode) extraExpandPx else 0f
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
                syncScrollToBottomButtonPosition()
                topScrim.invalidate()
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

        val effectiveImeFraction = if (!isAnimating && imeBottom > navBottom + dp(60f) && imeFraction <= 0f) {
            1f
        } else {
            imeFraction.coerceIn(0f, 1f)
        }
        lastImeFraction = effectiveImeFraction
        val restOffset = restDockBasePx(navBottom).toFloat()
        val openTarget = max(max(upperImeBottom.toFloat(), imeBottom.toFloat()), restOffset)
        val bottomOffset = when {
            effectiveImeFraction <= 0f && imeBottom <= navBottom + dp(60f) -> restOffset
            imeBottom >= upperImeBottom && imeBottom > navBottom + dp(60f) -> max(imeBottom.toFloat(), restOffset)
            else -> restOffset + effectiveImeFraction * (openTarget - restOffset)
        }
        bottomComposerWrap.translationY = -bottomOffset
        val keyboardOpen = imeBottom > navBottom + dp(60f)
        val hideHeader = bottomComposerWrap.visibility == View.VISIBLE && BorderlessDockMath.composerOverlapsHeader(
            keyboardOpen, height, bottomOffset, bottomComposerWrap.height, topChromeCol.bottom,
        )
        topChromeCol.visibility = if (hideHeader) View.INVISIBLE else View.VISIBLE
        if (!isAnimating && height > 0) {
            val limit = if (keyboardOpen) BorderlessDockMath.composerLineLimit(
                height - topSafeInsetPx - imeBottom,
                bottomComposerWrap.paddingTop + bottomComposerWrap.paddingBottom + inputField.paddingTop + inputField.paddingBottom,
                inputField.lineHeight,
            ) else 5
            if (inputField.maxLines != limit) inputField.maxLines = limit
        }
        multiSelectBar.translationY = -restOffset

        if (isListPaddedForOpenIme && isAnimating && imeBottom < upperImeBottom) {
            isOpeningFlight = false
            openingStartMorph = 0f
            wasPinnedAtImeOpen = false
            isListPaddedForExpandedRest = false
            val restPad = restBottomPad()
            val openPad = openBottomPad(upperImeBottom)
            val openDelta = (openPad - restPad).coerceAtLeast(1)
            val offset = recyclerView.computeVerticalScrollOffset().coerceAtLeast(0)
            val distFromBottom = ChatScrollMath.computeDistanceFromBottomPx(recyclerView, adapter.itemCount, dp(72f))
            val unscroll = minOf(offset, (openDelta - distFromBottom).coerceAtLeast(0)).coerceAtLeast(0)
            activeLiftScale = (unscroll.toFloat() / openDelta.toFloat()).coerceIn(0f, 1f)
            hasFlightLiftScale = true
            isListPaddedForOpenIme = false
            if (unscroll > 0) {
                recyclerView.scrollBy(0, -unscroll)
            }
            recyclerView.setPadding(dp(12f), topListPad(), dp(12f), restPad)
        } else if (isAnimating && !isListPaddedForOpenIme) {
            if (!wasAnimating) {
                isOpeningFlight = true
                openingStartMorph = morphFraction
                wasPinnedAtImeOpen = isNearBottomForImeAvoidance()
            }
            if (!hasFlightLiftScale && (upperImeBottom > navBottom + dp(60f) || (!wasAnimating && imeFraction > 0f))) {
                val estUpper = maxOf(upperImeBottom, imeBottom, navBottom + dp(280f))
                val openDelta = (openBottomPad(estUpper) - restBottomPad()).coerceAtLeast(1)
                activeLiftScale = computeLiftScale(openDelta)
                hasFlightLiftScale = true
            }
        }

        val lockedMorph = when {
            isVoiceHoldMode -> 0f
            !inputField.text.isNullOrEmpty() || hasComposerExtras() || isModelSheetOpen || isPlusPopoverOpen || manualExpanded -> 1f
            isAnimating && isOpeningFlight && inputField.hasFocus() ->
                (openingStartMorph + (1f - openingStartMorph) * effectiveImeFraction).coerceIn(0f, 1f)
            else -> effectiveImeFraction
        }
        val effectiveMorph = if (isVoiceHoldMode) {
            fallbackAnimator?.cancel()
            applyMorphProgress(0f)
            0f
        } else if (isAnimating || effectiveImeFraction > 0f) {
            fallbackAnimator?.cancel()
            applyMorphProgress(lockedMorph)
            lockedMorph
        } else if (lockedMorph >= 1f) {
            if (morphFraction < 0.99f && fallbackAnimator?.isRunning != true) {
                animateFallbackMorph(1f)
            }
            max(morphFraction, 0f)
        } else if (morphFraction > 0f && !inputField.hasFocus()) {
            applyMorphProgress(0f)
            0f
        } else {
            morphFraction
        }
        syncScrollToBottomButtonPosition()

        if (!isListPaddedForOpenIme) {
            val extraExpandPx = extraComposerExpandPx().toFloat()
            val paddedExtraPx = if (isListPaddedForExpandedRest && !isVoiceHoldMode) extraExpandPx else 0f
            val unpaddedExtraDelta = (effectiveMorph * extraExpandPx - paddedExtraPx).coerceAtLeast(0f)
            val delta = (bottomOffset - restOffset).coerceAtLeast(0f)
            val liftScale = when {
                hasFlightLiftScale || isAnimating -> activeLiftScale
                effectiveImeFraction > 0.01f -> computeLiftScale((openBottomPad(max(imeBottom, upperImeBottom)) - restBottomPad()).coerceAtLeast(1))
                unpaddedExtraDelta > 0.5f -> computeLiftScale(unpaddedExtraDelta.roundToInt())
                else -> 0f
            }
            recyclerView.translationY = -(delta + unpaddedExtraDelta) * liftScale
        } else {
            recyclerView.translationY = 0f
        }
        topScrim.invalidate()
        syncTopScrimScrollAlpha()
    }

    fun onImeAnimationSettled(imeVisible: Boolean) {
        val pinnedBeforeOpen = wasPinnedAtImeOpen
        lastImeAnimating = false
        hasFlightLiftScale = false
        isOpeningFlight = false
        openingStartMorph = 0f
        wasPinnedAtImeOpen = false
        removeCallbacks(hardwareImeFallbackRunnable)
        val imeReallyOpen = imeVisible && lastImeBottom > lastNavBottom + dp(60f)
        if (imeReallyOpen) {
            isListPaddedForExpandedRest = false
            if (!isListPaddedForOpenIme) {
                val shouldSnapBottom = pinnedBeforeOpen || isNearBottomForImeAvoidance()
                val lm = recyclerView.layoutManager as? LinearLayoutManager
                val firstChild = recyclerView.getChildAt(0)
                val anchorPos = if (lm != null && firstChild != null) lm.getPosition(firstChild) else RecyclerView.NO_POSITION
                val targetScreenTop = if (lm != null && firstChild != null) {
                    (lm.getDecoratedTop(firstChild) + recyclerView.translationY).roundToInt()
                } else {
                    0
                }
                val topPad = topListPad()
                isListPaddedForOpenIme = true
                recyclerView.translationY = 0f
                updateListPadding(preserveBottomOnGrow = false)
                if (lm != null && anchorPos != RecyclerView.NO_POSITION) {
                    lm.scrollToPositionWithOffset(anchorPos, targetScreenTop - topPad)
                }
                if (shouldSnapBottom && recyclerView.canScrollVertically(1)) {
                    val rem = ChatScrollMath.computeDistanceFromBottomPx(recyclerView, adapter.itemCount, dp(72f))
                    if (rem in 1..dp(96f)) {
                        recyclerView.scrollBy(0, rem)
                    } else if (rem > dp(96f)) {
                        ChatScrollMath.snapToBottomImmediate(recyclerView, adapter.itemCount, dp(72f))
                    }
                }
            } else {
                updateListPadding(preserveBottomOnGrow = true)
            }
            recyclerView.post { updateScrollToBottomVisibility() }
            return
        }
        isListPaddedForOpenIme = false
        activeLiftScale = 0f
        if (!isVoiceHoldMode && inputField.text.isNullOrEmpty() && !hasComposerExtras() && !isModelSheetOpen && !isPlusPopoverOpen) {
            manualExpanded = false
            inputField.clearFocus()
            applyMorphProgress(0f)
        }
        settleRestListPaddingForMorph()
    }

    private fun isNearBottomForImeAvoidance(): Boolean =
        adapter.itemCount > 0 &&
            (!recyclerView.canScrollVertically(1) ||
                ChatScrollMath.computeDistanceFromBottomPx(recyclerView, adapter.itemCount, dp(72f)) <= dp(36f))

    private fun computeLiftScale(targetDeltaPx: Int): Float {
        if (targetDeltaPx <= 0 || adapter.itemCount == 0) return 0f
        if (recyclerView.canScrollVertically(1)) {
            val dist = ChatScrollMath.computeDistanceFromBottomPx(recyclerView, adapter.itemCount, dp(72f))
            return ChatScrollMath.computeImeOpenLiftScale(
                targetDeltaPx = targetDeltaPx,
                itemCount = adapter.itemCount,
                canScrollDown = true,
                distanceFromBottomPx = dist,
                nearBottomThresholdPx = dp(36f),
            )
        }
        val childCount = recyclerView.childCount
        if (childCount == 0) return 0f
        val lastChild = recyclerView.getChildAt(childCount - 1) ?: return 0f
        val lm = recyclerView.layoutManager
        val lastBottom = lm?.getDecoratedBottom(lastChild) ?: lastChild.bottom
        val floorY = (recyclerView.height - restBottomPad()).coerceAtLeast(0)
        val freeSpace = (floorY - lastBottom).coerceAtLeast(0)
        return ChatScrollMath.computeImeOpenLiftScale(
            targetDeltaPx = targetDeltaPx,
            itemCount = adapter.itemCount,
            canScrollDown = false,
            distanceFromBottomPx = 0,
            nearBottomThresholdPx = dp(36f),
            freeSpaceAboveRestComposerPx = freeSpace,
        )
    }

    private fun estimatedTopChromeHeight(): Int {
        val subVisible = subBarWrap.visibility == View.VISIBLE
        val measuredSubValid = !subBarWrap.isLayoutRequested &&
            ((subVisible && subBarWrap.height > 0) || (!subVisible && subBarWrap.height == 0))
        if (topChromeCol.height > dp(48f) && !topChromeCol.isLayoutRequested && measuredSubValid) {
            return topChromeCol.height
        }
        val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId }
        val hasTopics = conv?.kind == BotConvKind.GROUP && conv.topics.size > 1
        val hasSide = conv != null && conv.kind != BotConvKind.GROUP && conv.sideChats.isNotEmpty()
        val subExtra = when {
            !subVisible -> 0
            hasTopics || hasSide -> dp(42f)
            else -> 0
        }
        return topSafeInsetPx + dp(56f) + subExtra
    }

    private fun syncTopScrimHeight() {
        val targetH = estimatedTopChromeHeight() + dp(80f)
        val lp = topScrim.layoutParams as? LayoutParams ?: return
        if (lp.height != targetH) {
            lp.height = targetH
            topScrim.layoutParams = lp
        }
        topScrim.invalidate()
    }

    private fun syncTopScrimScrollAlpha() {
        if (subBarWrap.visibility == View.VISIBLE) {
            if (topScrim.alpha != 1f) topScrim.alpha = 1f
            return
        }
        if (recyclerView.childCount == 0) {
            if (topScrim.alpha != 0f) topScrim.alpha = 0f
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
        if (abs(topScrim.alpha - targetAlpha) > 0.005f) {
            topScrim.alpha = targetAlpha
        }
    }

    private fun topListPad(): Int = estimatedTopChromeHeight() + dp(8f)

    private fun expandedCardHeightPx(): Int =
        composerCard.height.takeIf { it >= dp(76f) } ?: dp(BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP)

    private fun composerExtrasHeightPx(): Int {
        val bandBonus = if (promptBandScroll.visibility == View.VISIBLE) {
            promptBandScroll.height.takeIf { it > 0 } ?: dp(38f)
        } else {
            0
        }
        val replyBonus = if (replyBannerWrap.visibility == View.VISIBLE) {
            replyBannerWrap.height.takeIf { it > 0 }?.let { it + dp(6f) } ?: dp(42f)
        } else {
            0
        }
        val mentionBonus = if (mentionStripScroll.visibility == View.VISIBLE) {
            mentionStripScroll.height.takeIf { it > 0 } ?: dp(42f)
        } else {
            0
        }
        return bandBonus + replyBonus + mentionBonus
    }

    private fun liveVisibleComposerHeightPx(): Int {
        val collapsedH = dp(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP)
        val cardMeasured = composerCard.height
        val visibleCardH = if (cardMeasured > dp(40f)) {
            (cardMeasured - composerCard.collapsedTopInsetPx).roundToInt().coerceAtLeast(collapsedH)
        } else {
            collapsedH
        }
        return visibleCardH + composerExtrasHeightPx() + dp(
            BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP +
                BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP,
        )
    }

    private fun restDockBasePx(navBottom: Int = lastNavBottom): Int {
        val density = resources.displayMetrics.density
        return if (isDockedTab) {
            BorderlessDockMath.computeDockedComposerRestOffsetPx(navBottom, density).roundToInt()
        } else {
            BorderlessDockMath.computePushedComposerRestOffsetPx(navBottom, density).roundToInt()
        }
    }

    private fun restBottomPad(): Int = if (isMultiSelectMode) {
        restDockBasePx() + dp(64f) + dp(16f)
    } else {
        restDockBasePx() +
            dp(
                BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP +
                    BorderlessDockMath.COMPOSER_WRAPPER_TOP_PAD_DP +
                    BorderlessDockMath.COMPOSER_WRAPPER_BOTTOM_PAD_DP +
                    12f,
            ) +
            composerExtrasHeightPx() +
            (if (isListPaddedForExpandedRest && !isVoiceHoldMode) extraComposerExpandPx() else 0)
    }

    private fun openBottomPad(imePx: Int): Int =
        max(imePx, lastNavBottom + dp(4f)) + expandedCardHeightPx() + composerExtrasHeightPx() + dp(10f) + dp(12f)

    private fun updateListPadding(preserveBottomOnGrow: Boolean = true) {
        val bottomPad = if (isListPaddedForOpenIme) openBottomPad(lastImeBottom) else restBottomPad()
        val prevBottom = recyclerView.paddingBottom
        val padGrowth = bottomPad - prevBottom
        val wasNearBottomBeforeGrow = preserveBottomOnGrow &&
            padGrowth > 0 &&
            abs(recyclerView.translationY) < 0.5f &&
            recyclerView.scrollState == RecyclerView.SCROLL_STATE_IDLE &&
            isNearBottomForImeAvoidance()
        if (recyclerView.paddingLeft != dp(12f) ||
            recyclerView.paddingTop != topListPad() ||
            recyclerView.paddingRight != dp(12f) ||
            prevBottom != bottomPad
        ) {
            recyclerView.setPadding(dp(12f), topListPad(), dp(12f), bottomPad)
            if (wasNearBottomBeforeGrow && recyclerView.canScrollVertically(1)) {
                val rem = minOf(padGrowth, ChatScrollMath.computeDistanceFromBottomPx(recyclerView, adapter.itemCount, dp(72f)))
                if (rem > 0) {
                    recyclerView.scrollBy(0, rem)
                }
            }
        }
        syncScrollToBottomButtonPosition()
        updateScrollToBottomVisibility()
    }

    private fun syncScrollToBottomButtonPosition() {
        scrollToBottomBtn.translationY = bottomComposerWrap.translationY - liveVisibleComposerHeightPx() - dpF(10f)
        syncBottomScrim()
    }

    private fun syncBottomScrim() {
        val containerH = height
        if (containerH <= 0) return
        bottomScrim.featherHeightDp = if (isMultiSelectMode) 30f else 38f
        if (isMultiSelectMode) {
            val multiTop = containerH - restDockBasePx() - dpF(68f)
            bottomScrim.updateAnchorTop(multiTop)
        } else {
            val composerVisualTop = containerH + bottomComposerWrap.translationY - liveVisibleComposerHeightPx()
            bottomScrim.updateAnchorTop(composerVisualTop + dpF(16f))
        }
    }

    private fun updateScrollToBottomVisibility() {
        val dist = ChatScrollMath.computeDistanceFromBottomPx(recyclerView, adapter.itemCount, dp(72f))
        val hasBlockingOverlay = isModelSheetOpen ||
            isPlusPopoverOpen ||
            dragSideChat != null ||
            mentionStripScroll.visibility == View.VISIBLE
        val show = ChatScrollMath.shouldShowScrollToBottomButton(
            isChatVisible = !isMultiSelectMode,
            hasBlockingOverlay = hasBlockingOverlay,
            itemCount = adapter.itemCount,
            canScrollDown = recyclerView.canScrollVertically(1),
            distanceFromBottomPx = dist,
            thresholdPx = dp(196f),
        )
        if (show == scrollButtonVisible) return
        scrollButtonVisible = show
        scrollToBottomBtn.isClickable = show
        scrollToBottomBtn.animate().cancel()
        if (show) {
            syncScrollToBottomButtonPosition()
            scrollToBottomBtn.visibility = View.VISIBLE
            scrollToBottomBtn.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(MiloMotion.QUICK_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .withEndAction(null)
                .start()
        } else {
            scrollToBottomBtn.animate()
                .alpha(0f)
                .scaleX(0.88f)
                .scaleY(0.88f)
                .setDuration(MiloMotion.PRESS_UP_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .withEndAction {
                    if (!scrollButtonVisible) {
                        scrollToBottomBtn.visibility = View.GONE
                    }
                }
                .start()
        }
    }

    private fun scrollToLatestSmoothly() {
        ChatScrollMath.scrollToBottomSmoothly(recyclerView, adapter.itemCount)
    }

    private fun stopCurrentRun(view: View) {
        if (currentConvId.isBlank() || AppStore.botConversations.none { it.id == currentConvId && it.runState.canStop }) return
        turnHapticOrchestrator.cancelActiveTurns()
        if (AppStore.stopBotConversationRun(currentConvId)) {
            MiloToast.show(context, L("已停止生成", "Stopped generating"))
        }
    }

    private fun resolveSenderDisplayName(item: BotChatBubble, conv: BotConversation?): String {
        if (item.isFromUser) return L("我", "Me")
        val bot = item.speakerBotId?.let { AppStore.botById(it) } ?: conv?.let { AppStore.botById(it.botId) }
        return bot?.name ?: L("助手", "Assistant")
    }

    private fun bubbleReadableExcerpt(item: BotChatBubble): String {
        val fw = item.forwardRecord
        if (fw != null && fw.title.isNotBlank()) {
            return L("[聊天记录] ${fw.title.trim()}", "[Chat History] ${fw.title.trim()}")
        }
        val plain = com.nexusai.app.model.compactSingleLinePreview(item.text, maxChars = 320)
        if (plain.isNotEmpty()) return plain
        item.questionCard?.takeIf { it.question.isNotBlank() }?.let {
            return L("[待确认] ${it.question.trim()}", "[Question] ${it.question.trim()}")
        }
        item.approvalCard?.takeIf { it.title.isNotBlank() }?.let {
            return L("[审批] ${it.title.trim()}", "[Approval] ${it.title.trim()}")
        }
        item.takeoverCard?.takeIf { it.title.isNotBlank() }?.let {
            return L("[需接管] ${it.title.trim()}", "[Takeover] ${it.title.trim()}")
        }
        item.runDiffCard?.takeIf { it.summary.isNotBlank() }?.let {
            return L("[代码变更] ${it.summary.trim()}", "[Changes] ${it.summary.trim()}")
        }
        val att = item.attachments.firstOrNull()
        return if (att != null) "[${att.kind.label}] ${att.name}" else L("消息", "Message")
    }

    private fun buildActiveReplyQuote(conv: BotConversation?): BotReplyQuote? {
        val target = replyingToBubble ?: return null
        return BotReplyQuote(
            bubbleId = target.id,
            senderName = resolveSenderDisplayName(target, conv),
            excerpt = bubbleReadableExcerpt(target).take(48),
        )
    }

    private fun currentGroupMembers(): List<BotContact> {
        val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return emptyList()
        if (conv.kind != BotConvKind.GROUP) return emptyList()
        return conv.memberBotIds.mapNotNull { AppStore.botById(it) }
    }

    /** Re-tint every "@成员名" / "@全体成员" in the draft so picked mentions read as tokens. */
    private fun applyMentionHighlights(s: Editable?) {
        if (s == null) return
        s.getSpans(0, s.length, MentionHighlightSpan::class.java).forEach { s.removeSpan(it) }
        val members = currentGroupMembers()
        if (members.isEmpty() || s.indexOf('@') < 0) return
        val color = AppStore.palette.accent
        val raw = s.toString()
        // Longest names first so "@Grok" never shadows "@Grokbot" and "@全体" never shadows "@全体成员".
        (members.map { it.name } + listOf("全体成员", "全体"))
            .filter { it.isNotBlank() }
            .distinct()
            .sortedByDescending { it.length }
            .forEach { name ->
                val token = "@$name"
                var from = 0
                while (true) {
                    val at = raw.indexOf(token, from)
                    if (at < 0) break
                    val end = at + token.length
                    if (s.getSpans(at, end, MentionHighlightSpan::class.java).isEmpty()) {
                        s.setSpan(MentionHighlightSpan(color), at, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    from = end
                }
            }
    }

    /** Active "@query" right before the cursor, or null when the caret is not inside a mention token. */
    private fun activeMentionQuery(): Pair<Int, String>? {
        val text = inputField.text?.toString() ?: return null
        val cursor = inputField.selectionEnd
        if (cursor <= 0 || cursor > text.length) return null
        val atIdx = text.lastIndexOf('@', cursor - 1)
        if (atIdx < 0) return null
        val query = text.substring(atIdx + 1, cursor)
        if (query.any { it.isWhitespace() || it == '@' } || query.length > 24) return null
        return atIdx to query
    }

    private fun refreshMentionStrip() {
        val members = currentGroupMembers()
        val active = if (isVoiceHoldMode || members.isEmpty()) null else activeMentionQuery()
        val q = active?.second.orEmpty()
        val showAllChip = active != null && members.size >= 2 &&
            (q.isEmpty() || "全体成员".contains(q) || "all".contains(q, ignoreCase = true) || "everyone".contains(q, ignoreCase = true))
        val candidates = if (active == null) {
            emptyList()
        } else {
            members.filter { m ->
                q.isEmpty() || m.name.contains(q, ignoreCase = true) || m.handle.contains(q, ignoreCase = true)
            }
        }
        val key = if (!showAllChip && candidates.isEmpty()) {
            ""
        } else {
            "${MiloL10n.isEnglish}|${active?.first}|$showAllChip|${candidates.joinToString(",") { it.id }}"
        }
        if (key == mentionStripKey) return
        mentionStripKey = key
        if ((!showAllChip && candidates.isEmpty()) || active == null) {
            if (mentionStripScroll.visibility != View.GONE) {
                mentionStripScroll.visibility = View.GONE
                post { updateListPadding() }
            }
            return
        }
        val p = AppStore.palette
        mentionStripRow.removeAllViews()
        var chipIndex = 0
        if (showAllChip) {
            val allChip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(5f), dp(5f), dp(12f), dp(5f))
                background = roundedBg(p.bgSurface, dpF(17f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 3f)
                contentDescription = L("提及全体成员", "Mention everyone")
                setOnClickListener {
                    insertRawMention("全体成员")
                }
            }
            allChip.addView(
                FrameLayout(context).apply {
                    background = roundedBg(p.accentSoft, dpF(12f))
                    addView(
                        ImageView(context).apply {
                            layoutParams = FrameLayout.LayoutParams(dp(14f), dp(14f), Gravity.CENTER)
                            setImageDrawable(AppIconDrawable(AppIcon.USERS, p.accent, dpF(1.9f)))
                        },
                    )
                },
                LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginEnd = dp(7f) },
            )
            allChip.addView(
                TextView(context).apply {
                    text = L("全体成员", "Everyone")
                    textSize = 13.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    maxLines = 1
                },
            )
            mentionStripRow.addView(allChip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            chipIndex += 1
        }
        candidates.forEach { m ->
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(5f), dp(5f), dp(12f), dp(5f))
                background = roundedBg(p.bgSurface, dpF(17f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 3f)
                contentDescription = L("提及 ${m.name}", "Mention ${m.name}")
                setOnClickListener {
                    insertRawMention(m.name)
                }
            }
            chip.addView(
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setImageDrawable(BotAvatarDrawable(m.avatarStyle, m.avatarColor, dpF(12f)))
                },
                LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginEnd = dp(7f) },
            )
            chip.addView(
                TextView(context).apply {
                    text = m.name
                    textSize = 13.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    maxLines = 1
                },
            )
            mentionStripRow.addView(
                chip,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    if (chipIndex > 0) marginStart = dp(8f)
                },
            )
            chipIndex += 1
        }
        mentionStripScroll.scrollTo(0, 0)
        if (mentionStripScroll.visibility != View.VISIBLE) {
            mentionStripScroll.visibility = View.VISIBLE
            post { updateListPadding() }
        }
    }

    private fun insertRawMention(name: String) {
        val editable = inputField.text ?: return
        val active = activeMentionQuery() ?: return
        val start = active.first
        val end = (start + 1 + active.second.length).coerceAtMost(editable.length)
        val token = "@$name "
        editable.replace(start, end, token)
        inputField.setSelection((start + token.length).coerceAtMost(editable.length))
        refreshMentionStrip()
    }

    private fun rebuildReplyBanner() {
        val target = replyingToBubble
        val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId }
        replyBannerWrap.removeAllViews()
        if (target == null) {
            replyBannerWrap.visibility = View.GONE
            return
        }
        val p = AppStore.palette
        val senderName = resolveSenderDisplayName(target, conv)
        val excerpt = bubbleReadableExcerpt(target)
        replyBannerWrap.visibility = View.VISIBLE
        replyBannerWrap.background = roundedBg(
            fillColor = p.bgSurface,
            radiusPx = dpF(14f),
            strokeWidthPx = dp(0.5f).coerceAtLeast(1),
            strokeColor = p.borderStrong,
        )
        replyBannerWrap.addView(
            View(context).apply { background = roundedBg(p.accent, dpF(2f)) },
            LinearLayout.LayoutParams(dp(2.5f), dp(18f)).apply { marginEnd = dp(8f) },
        )
        replyBannerWrap.addView(
            TextView(context).apply {
                text = L("回复 $senderName：$excerpt", "Replying to $senderName: $excerpt")
                textSize = 12.5f
                typeface = fontRegular
                setTextColor(p.textSecondary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
        )
        replyBannerWrap.addView(
            ImageView(context).apply {
                setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
                setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textMuted, dpF(1.85f)))
                setOnClickListener {
                    replyingToBubble = null
                    rebuildReplyBanner()
                    updateListPadding()
                    if (!isVoiceHoldMode && !lastImeAnimating && lastImeFraction == 0f &&
                        inputField.text.isNullOrBlank() && !hasComposerExtras() && !inputField.hasFocus()
                    ) {
                        manualExpanded = false
                        animateFallbackMorph(0f)
                    }
                }
            },
            LinearLayout.LayoutParams(dp(24f), dp(24f)),
        )
    }

    fun bindConversation(conversationId: String) {
        if (isFrozenForExit) return
        val conv = AppStore.botConversations.firstOrNull { it.id == conversationId } ?: return
        val bot = AppStore.botById(conv.botId) ?: return
        val activeSide = conv.activeSideChatId
        val activeTopic = if (conv.kind == BotConvKind.GROUP) conv.activeTopicId else null
        val convChanged = currentConvId != conversationId
        val contextChanged = convChanged || currentActiveSideChatId != activeSide || currentActiveTopicId != activeTopic
        currentConvId = conversationId
        currentActiveSideChatId = activeSide
        currentActiveTopicId = activeTopic
        isCurrentConvGroup = conv.kind == BotConvKind.GROUP
        if (isCurrentConvGroup) {
            isModelSheetOpen = false
        }
        val p = AppStore.palette
        val modelCfg = if (isCurrentConvGroup) null else AppStore.currentBotConversationModelConfig(conv.id)
        val curSide = conv.activeSideChat()
        val displayTitle = AppStore.conversationDisplayName(conv)
        var chromeHash = p.bgChat
        chromeHash = chromeHash * 31 + (if (p.isDark) 1 else 0)
        chromeHash = chromeHash * 31 + (if (MiloL10n.isEnglish) 1 else 0)
        chromeHash = chromeHash * 31 + conv.id.hashCode()
        chromeHash = chromeHash * 31 + conv.kind.ordinal
        chromeHash = chromeHash * 31 + conv.runState.ordinal
        chromeHash = chromeHash * 31 + (conv.liveStatusText?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + (conv.liveEmoji?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + (conv.liveAction?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + (conv.liveEye?.hashCode() ?: 0)
        val activeLastBubble = conv.activeMessages().lastOrNull { !it.isContextResetMarker }
        val isBotLast = activeLastBubble != null && !activeLastBubble.isFromUser
        val liveEmoji = resolveBotPresenceEmoji(
            runState = conv.runState,
            liveStatusText = conv.liveStatusText,
            activityLabel = if (isBotLast) activeLastBubble?.activityLabel else null,
            hasThinking = isBotLast && !activeLastBubble?.thinkingText.isNullOrBlank(),
            hasStreamingText = isBotLast && activeLastBubble?.deliveryStatus == BotDeliveryStatus.REPLYING && !activeLastBubble.text.isBlank(),
            hasProcessSteps = isBotLast && (activeLastBubble?.processSteps?.isNotEmpty() == true),
            liveEmoji = conv.liveEmoji,
        )
        chromeHash = chromeHash * 31 + (activeLastBubble?.activityLabel?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + (if (!activeLastBubble?.thinkingText.isNullOrBlank()) 1 else 0)
        chromeHash = chromeHash * 31 + (if (!activeLastBubble?.text.isNullOrBlank()) 1 else 0)
        chromeHash = chromeHash * 31 + (liveEmoji?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + (if (activeLastBubble?.isFromUser == true) activeLastBubble.id.hashCode() else 0)

        // Streaming punctuation micro-cadence (runs even on skipChrome streaming ticks with zero layout work)
        if (isBotLast && activeLastBubble?.deliveryStatus == BotDeliveryStatus.REPLYING && !isReduceMotionEnabled(context)) {
            val txt = activeLastBubble.text
            if (lastStreamedBubbleId != activeLastBubble.id) {
                lastStreamedBubbleId = activeLastBubble.id
                lastStreamedTextLen = txt.length
            } else if (txt.length > lastStreamedTextLen) {
                val added = txt.substring(lastStreamedTextLen)
                lastStreamedTextLen = txt.length
                val cueChar = added.lastOrNull { it == '?' || it == '？' || it == '!' || it == '！' || it == '…' }
                if (cueChar != null) {
                    activeHeaderAvatarDrawable?.pulseSpeechPunctuation(cueChar)
                }
            }
        } else if (conv.runState == BotRunState.IDLE) {
            lastStreamedBubbleId = null
            lastStreamedTextLen = 0
        }
        chromeHash = chromeHash * 31 + (dismissedMentionHintBubbleId?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + bot.id.hashCode()
        chromeHash = chromeHash * 31 + displayTitle.hashCode()
        chromeHash = chromeHash * 31 + (curSide?.id?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + (curSide?.title?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + (activeTopic?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + conv.memberBotIds.hashCode()
        chromeHash = chromeHash * 31 + (modelCfg?.providerName?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + (modelCfg?.modelName?.hashCode() ?: 0)
        chromeHash = chromeHash * 31 + (modelCfg?.reasoningEffort?.ordinal ?: -1)
        chromeHash = chromeHash * 31 + stagedAttachments.size
        chromeHash = chromeHash * 31 + (replyingToBubble?.id?.hashCode() ?: 0)
        val chromeSig = chromeHash.toLong()
        val skipChrome = AppStore.isDispatchingStreamingTick &&
            !contextChanged &&
            dragSideChat == null &&
            !isMultiSelectMode &&
            chromeSig == lastChromeSig
        lastChromeSig = chromeSig

        if (convChanged || contextChanged) {
            if (currentConvId.isNotEmpty() && !convChanged) {
                val prevScopeKey = "$currentConvId|${currentActiveSideChatId.orEmpty()}|${currentActiveTopicId.orEmpty()}"
                if (stagedAttachments.isEmpty()) {
                    stagedAttachmentsByScope.remove(prevScopeKey)
                } else {
                    stagedAttachmentsByScope[prevScopeKey] = stagedAttachments.toList()
                }
            }
            if (convChanged) {
                cancelSideChatDragImmediate()
                hasFlightLiftScale = false
            }
            val nextScopeKey = "${conv.id}|${curSide?.id.orEmpty()}|${activeTopic.orEmpty()}"
            stagedAttachments.clear()
            stagedAttachmentsByScope[nextScopeKey]?.let { stagedAttachments.addAll(it) }
            replyingToBubble = null
            rebuildAttachmentStrip()
        }
        if (isMultiSelectMode) {
            if (contextChanged) {
                exitMultiSelectMode()
            } else {
                val liveIds = conv.activeMessages().mapTo(HashSet()) { it.id }
                if (selectedBubbleIds.retainAll(liveIds)) refreshMultiSelectChrome()
            }
        }

        if (!skipChrome) {
            setBackgroundColor(p.bgChat)
            recyclerView.setBackgroundColor(p.bgChat)
            topScrim.baseColor = p.bgChat
            bottomScrim.baseColor = p.bgChat
            syncBottomScrim()

            multiSelectCancelLabel.text = L("取消", "Cancel")
            if (dragSideChat == null) {
                trashLabel.text = L("拖入删除", "Drag here to delete")
            }
            steerBtn.text = L("引导", "Steer")
            backBtn.contentDescription = if (isDockedTab) L("打开会话列表", "Open sidebar") else L("返回", "Back")
            moreBtn.contentDescription = L("会话详情", "Chat details")
            plusBtn.contentDescription = L("添加附件", "Add attachment")
            voiceBtn.contentDescription = L("语音输入", "Voice input")
            stopRunBtn.contentDescription = L("停止生成", "Stop generating")
            actionCircleBtn.contentDescription = L("发送消息", "Send message")
            scrollToBottomBtn.contentDescription = L("回到底部", "Scroll to bottom")
            if (isMultiSelectMode) {
                buildMultiSelectBar()
                refreshMultiSelectChrome()
            }

            if (isDockedTab) {
                backBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)
                backIcon.setImageDrawable(AppIconDrawable(AppIcon.SIDEBAR, p.textPrimary, dpF(1.9f)))
            } else {
                backBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)
                backIcon.setImageDrawable(AppIconDrawable(AppIcon.BACK, p.textPrimary, dpF(2.0f)))
            }
            moreBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)
            moreIcon.setImageDrawable(AppIconDrawable(AppIcon.MORE_DOTS, p.textPrimary, dpF(1.85f)))

            headerIdentityCapsule.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)
            val liveStatus = resolveHeaderLiveStatus(conv)
            val targetMood = resolveHeaderAvatarMood(conv)
            if (conv.kind == BotConvKind.GROUP) {
                activeHeaderAvatarDrawable = null
                stopHeaderPresenceAnim()
                headerAvatarHolder.removeAllViews()
                headerAvatarHolder.addView(
                    buildHeaderGroupAvatar(conv.memberBotIds),
                    LayoutParams(dp(28f), dp(28f), Gravity.CENTER),
                )
            } else {
                val existingDr = activeHeaderAvatarDrawable
                val avatarDr = if (existingDr != null && existingDr.style == bot.avatarStyle && existingDr.accentColor == bot.avatarColor && headerAvatarHolder.childCount > 0) {
                    (headerAvatarHolder.getChildAt(0) as? ImageView)?.contentDescription = L("点按戳一戳 ${bot.name}", "Tap to poke ${bot.name}")
                    existingDr
                } else {
                    val fresh = BotAvatarDrawable(bot.avatarStyle, bot.avatarColor, dpF(14f)).apply {
                        compactReadabilityBoost = true
                    }
                    activeHeaderAvatarDrawable = fresh
                    headerAvatarHolder.removeAllViews()
                    headerAvatarHolder.addView(
                        ImageView(context).apply {
                            scaleType = ImageView.ScaleType.FIT_XY
                            setImageDrawable(fresh)
                            contentDescription = L("点按戳一戳 ${bot.name}", "Tap to poke ${bot.name}")
                            setOnClickListener { _ ->
                                if (!isReduceMotionEnabled(context)) {
                                    fresh.playRandomFunAction()
                                    startHeaderPresenceAnim()
                                }
                            }
                        },
                        LayoutParams(dp(28f), dp(28f), Gravity.CENTER),
                    )
                    fresh
                }
                val prevRun = lastHeaderRunState
                lastHeaderRunState = conv.runState
                val isConvActive = conv.runState == BotRunState.RUNNING ||
                    conv.runState == BotRunState.APPROVAL_PAUSED ||
                    conv.runState == BotRunState.QUESTION_PENDING ||
                    conv.runState == BotRunState.TAKEOVER_REQUIRED
                if (isConvActive) {
                    avatarDr.setLiveExpression(conv.liveAction, conv.liveEye)
                } else {
                    avatarDr.setLiveExpression(null, null)
                }
                avatarDr.mood = targetMood
                if (convChanged && targetMood == BotAvatarMood.IDLE && !isReduceMotionEnabled(context)) {
                    val greet = if ((System.nanoTime() and 1L) == 0L) BotAvatarAction.WINK_GREET else BotAvatarAction.PERK_UP
                    avatarDr.playOneShot(greet, 1.35f)
                    startHeaderPresenceAnim()
                } else if (!convChanged && prevRun == BotRunState.RUNNING && conv.runState == BotRunState.IDLE && !isReduceMotionEnabled(context)) {
                    val failedOrInterrupted = isBotLast && (
                        activeLastBubble?.deliveryStatus == BotDeliveryStatus.FAILED ||
                            activeLastBubble?.deliveryStatus == BotDeliveryStatus.INTERRUPTED
                        )
                    val (afterAction, afterEye) = BotAvatarMotionEngine.resolveCompletionAfterglow(
                        lastAction = avatarDr.lastActiveAction,
                        lastEye = avatarDr.lastActiveEye,
                        failedOrInterrupted = failedOrInterrupted,
                    )
                    avatarDr.playOneShot(afterAction, 2.0f, afterEye)
                    startHeaderPresenceAnim()
                } else if (avatarDr.isAnimating) {
                    startHeaderPresenceAnim()
                } else {
                    stopHeaderPresenceAnim()
                }
            }
            nameView.text = displayTitle
            nameView.setTextColor(p.textPrimary)
            if (liveEmoji != null) {
                val changed = lastHeaderEmoji != liveEmoji
                lastHeaderEmoji = liveEmoji
                headerEmojiView.text = liveEmoji
                headerEmojiView.contentDescription = liveStatus ?: L("正在处理", "Working")
                headerEmojiView.visibility = View.VISIBLE
                if (changed && !isReduceMotionEnabled(context)) {
                    headerEmojiView.animate().cancel()
                    headerEmojiView.scaleX = 0.76f
                    headerEmojiView.scaleY = 0.76f
                    headerEmojiView.alpha = 0.55f
                    headerEmojiView.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(MiloMotion.STANDARD_MS)
                        .setInterpolator(MiloMotion.EASE_OUT)
                        .start()
                }
            } else {
                lastHeaderEmoji = null
                headerEmojiView.animate().cancel()
                headerEmojiView.visibility = View.GONE
            }
            if (liveStatus != null) {
                headerStatusView.visibility = View.VISIBLE
                headerStatusView.text = liveStatus
                headerStatusView.setTextColor(if (conv.runState == BotRunState.APPROVAL_PAUSED) p.warning else p.accent)
            } else {
                headerStatusView.visibility = View.GONE
            }

            scrollToBottomBtn.background = roundedBg(
                fillColor = if (p.isDark) 0xF22A2A2A.toInt() else 0xFAFFFFFF.toInt(),
                radiusPx = dpF(20f),
                strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            applySoftShadow(scrollToBottomBtn, 8f, p.isDark)
            scrollToBottomIcon.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_DOWN, p.textPrimary, dpF(2.0f)))
            if (dragSideChat == null) {
                rebuildSubBar(conv)
                syncTopScrimHeight()
            }
            rebuildPromptBand(conv)
            rebuildAttachmentStrip()
            rebuildReplyBanner()

            composerCard.setColors(p.composerBg, p.border)
            plusIcon.setImageDrawable(AppIconDrawable(AppIcon.PLUS, p.textPrimary, dpF(1.9f)))

            if (modelCfg != null) {
                inlineModelTrigger.setCapsuleColor(p.bgElevated)
                inlineModelTrigger.logoView.setImageDrawable(ProviderLogoDrawable(modelCfg.providerName, p.textPrimary))
                inlineModelTrigger.setModelLabel(AppStore.composerModelTriggerText(modelCfg), modelCfg.providerName, modelCfg.modelName)
                inlineModelTrigger.labelView.setTextColor(p.textPrimary)
                inlineModelTrigger.chevronView.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_DOWN, p.textMuted, dpF(1.8f)))
            }

            inputField.setTextColor(p.textPrimary)
            inputField.setHintTextColor(p.textSecondary)
            inputField.hint = when {
                curSide != null -> L("在「${curSide.title}」旁聊（不计入主聊记忆）…", "Side chat in \"${curSide.title}\" (excluded from memory)…")
                conv.kind == BotConvKind.GROUP -> L("发消息或 @联系人 协作…", "Message or @mention to collaborate…")
                else -> L("给 ${bot.name} 发消息…", "Message ${bot.name}…")
            }

            if (contextChanged) {
                val savedDraft = conv.currentDraft()
                if (inputField.text?.toString().orEmpty() != savedDraft) {
                    suppressDraftSync = true
                    inputField.setText(savedDraft)
                    inputField.setSelection(inputField.text?.length ?: 0)
                    suppressDraftSync = false
                }
            }

            syncVoiceModeUi()
        }

        val jumpBubbleId = AppStore.consumePendingBotJumpBubbleId(conversationId)
        val msgs = conv.activeMessages().toList()
        currentConvMuted = conv.isMuted
        // Muse-style tactile pop when a Bot reaction (e.g. 👀, 📌) newly appears on any bubble.
        val currentBotReactionKeys = HashSet<String>()
        for (m in msgs) {
            for (r in m.reactions) {
                if (!r.isFromUser && r.emoji.isNotEmpty()) {
                    currentBotReactionKeys.add("${m.id}|${r.actorId}|${r.emoji}")
                }
            }
        }
        if (contextChanged || !hasSeededReactionKeys) {
            knownBotReactionKeys.clear()
            knownBotReactionKeys.addAll(currentBotReactionKeys)
            hasSeededReactionKeys = true
        } else {
            val hasNewBotReaction = currentBotReactionKeys.any { it !in knownBotReactionKeys }
            knownBotReactionKeys.clear()
            knownBotReactionKeys.addAll(currentBotReactionKeys)
            if (hasNewBotReaction && !conv.isMuted && isAttachedToWindow && isShown && hasWindowFocus()) {
                HapticsEngine.reactionPopPulse(recyclerView)
            }
        }
        if (contextChanged || !hasSeededTurnHaptics) {
            turnHapticOrchestrator.reset()
            knownSeededBotBubbleIds.clear()
            for (m in msgs) {
                if (!m.isFromUser) {
                    knownSeededBotBubbleIds.add(m.id)
                    val needsActiveSeed = m.deliveryStatus == BotDeliveryStatus.REPLYING ||
                        m.approvalCard?.decision == ApprovalDecision.PENDING ||
                        (m.questionCard != null && m.questionCard.selectedOption == null) ||
                        (m.takeoverCard != null && !m.takeoverCard.isResolved)
                    if (needsActiveSeed) {
                        turnHapticOrchestrator.seedExistingTurn(buildBotTurnHapticSnapshot(m))
                    }
                }
            }
            hasSeededTurnHaptics = true
        } else {
            for (m in msgs) {
                if (m.isFromUser) continue
                if (!turnHapticOrchestrator.isTracking(m.id)) {
                    if (m.deliveryStatus == BotDeliveryStatus.REPLYING || m.id !in knownSeededBotBubbleIds) {
                        knownSeededBotBubbleIds.add(m.id)
                        turnHapticOrchestrator.trackTurn(
                            turnId = m.id,
                            preConnected = AppStore.hasRecentModelConnected(m.id),
                        )
                    }
                }
                if (turnHapticOrchestrator.needsSnapshot(m.id)) {
                    turnHapticOrchestrator.onTurnSnapshot(buildBotTurnHapticSnapshot(m))
                }
            }
        }
        val jumpIdx = if (jumpBubbleId != null) msgs.indexOfFirst { it.id == jumpBubbleId } else -1
        val streamingTail = msgs.lastOrNull()?.takeIf {
            it.deliveryStatus == BotDeliveryStatus.REPLYING && !it.isFromUser
        }
        if (streamingTail == null || jumpIdx >= 0) {
            stopStreamPacer()
        } else if (streamingPacerBubbleId != streamingTail.id || contextChanged) {
            stopStreamPacer()
            streamingPacerBubbleId = streamingTail.id
            streamingDisplayedLen = when {
                contextChanged -> streamingTail.text.length
                streamingTail.text.isNotEmpty() -> {
                    ChatScrollMath.computeNextStreamCursor(0, streamingTail.text, 8.33f)
                }
                else -> 0
            }
            lastPacerFrameNs = 0L
        } else {
            if (streamingDisplayedLen > streamingTail.text.length) {
                streamingDisplayedLen = streamingTail.text.length
            } else if (streamingDisplayedLen == 0 && streamingTail.text.isNotEmpty()) {
                streamingDisplayedLen = ChatScrollMath.computeNextStreamCursor(0, streamingTail.text, 8.33f)
            }
        }

        val desiredMorph = when {
            isVoiceHoldMode -> 0f
            !inputField.text.isNullOrEmpty() || hasComposerExtras() || isModelSheetOpen || isPlusPopoverOpen || manualExpanded || lastImeFraction > 0.05f -> 1f
            else -> 0f
        }
        applyMorphProgress(desiredMorph)
        if (!lastImeAnimating && lastImeFraction <= 0.05f && !isListPaddedForOpenIme) {
            isListPaddedForExpandedRest = desiredMorph > 0.95f && !isVoiceHoldMode
            if (fallbackAnimator?.isRunning != true) {
                recyclerView.translationY = 0f
            }
        }
        updateListPadding()

        val prevCount = adapter.itemCount
        val seqTriggeredEntry = lastConsumedBotEntryScrollSeq != AppStore.botEntryScrollSeq
        lastConsumedBotEntryScrollSeq = AppStore.botEntryScrollSeq
        val entryPin = forceBottomOnNextBind || seqTriggeredEntry
        forceBottomOnNextBind = false
        val wasNearBottomBefore = !recyclerView.canScrollVertically(1)
        adapter.flashBubbleId = if (jumpIdx >= 0) jumpBubbleId else null
        adapter.submit(conv, msgs, forceImmediate = contextChanged || jumpIdx >= 0)
        if (jumpIdx >= 0) {
            cancelBottomPinLatch()
            recyclerView.post {
                (recyclerView.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(jumpIdx, dp(20f))
                recyclerView.post {
                    if (adapter.flashBubbleId == jumpBubbleId) {
                        (recyclerView.findViewHolderForAdapterPosition(jumpIdx) as? BubbleAdapter.Holder)?.let { holder ->
                            adapter.flashBubbleId = null
                            holder.triggerFlash()
                        }
                    }
                    updateScrollToBottomVisibility()
                    syncScrollToBottomButtonPosition()
                }
            }
        } else {
            val countGrew = msgs.size > prevCount
            val lastBubble = msgs.lastOrNull()
            val isUserSend = countGrew && lastBubble?.isFromUser == true
            val isStreamingTail = lastBubble?.deliveryStatus == BotDeliveryStatus.REPLYING
            val prevBubbleIsUser = msgs.size >= 2 && msgs[msgs.lastIndex - 1].isFromUser
            val isFreshEmptyBotPlaceholder = countGrew &&
                prevBubbleIsUser &&
                lastBubble != null &&
                !lastBubble.isFromUser &&
                isStreamingTail &&
                lastBubble.text.isEmpty() &&
                lastBubble.thinkingText.isNullOrEmpty() &&
                lastBubble.processSteps.isEmpty()
            val isColdOrEntryLoad = contextChanged || entryPin || prevCount <= 0
            val needsFullBottomPin = ChatScrollMath.shouldFullPinToBottomOnBind(
                itemCount = msgs.size,
                hasTargetJump = false,
                contextChanged = contextChanged,
                forceEntryPin = entryPin,
                previousItemCount = prevCount,
                countGrew = countGrew,
                lastItemIsFromUser = lastBubble?.isFromUser == true,
                isFreshEmptyPlaceholder = isFreshEmptyBotPlaceholder,
                userDetachedFromBottom = userDetachedFromBottomDuringStream,
            )
            if (needsFullBottomPin) {
                userDetachedFromBottomDuringStream = false
            }
            val wasPinnedOrStreamingClose = wasNearBottomBefore || (isStreamingTail && isNearBottomPx(dp(72f)))
            val needsAnchoredFollow = msgs.isNotEmpty() &&
                !needsFullBottomPin &&
                !userDetachedFromBottomDuringStream &&
                (wasPinnedOrStreamingClose || countGrew)
            if (needsFullBottomPin) {
                val lm = recyclerView.layoutManager as? LinearLayoutManager
                val lastVis = lm?.findLastVisibleItemPosition() ?: RecyclerView.NO_POSITION
                if (isColdOrEntryLoad) {
                    entryBottomLatchDeadlineMs = SystemClock.uptimeMillis() + 550L
                }
                if (isColdOrEntryLoad || isUserSend || lastVis < msgs.lastIndex) {
                    lm?.scrollToPositionWithOffset(msgs.lastIndex, ChatScrollMath.BOTTOM_PIN_OFFSET_PX)
                }
                requestSameFramePinToBottom(anchoredToTurn = false)
            } else if (needsAnchoredFollow) {
                requestSameFramePinToBottom(anchoredToTurn = true)
            } else {
                updateScrollToBottomVisibility()
                syncScrollToBottomButtonPosition()
            }
            if (streamingPacerBubbleId != null &&
                lastBubble != null &&
                lastBubble.id == streamingPacerBubbleId &&
                lastBubble.deliveryStatus == BotDeliveryStatus.REPLYING &&
                streamingDisplayedLen < lastBubble.text.length
            ) {
                scheduleStreamPacerFrame()
            }
        }
        syncTopScrimScrollAlpha()
    }

    private fun syncVoiceModeUi() {
        refreshMentionStrip()
        inputField.visibility = if (isVoiceHoldMode) View.INVISIBLE else View.VISIBLE
        attachmentStripScroll.visibility = if (isVoiceHoldMode || stagedAttachments.isEmpty()) View.GONE else View.VISIBLE
        composerMiddleHost.visibility = if (isVoiceHoldMode) View.GONE else View.VISIBLE
        voiceHoldCapsule.visibility = if (isVoiceHoldMode) View.VISIBLE else View.GONE
        voiceHoldCapsule.invalidate()
        refreshComposerActionVisuals()
        applyMorphProgress(if (isVoiceHoldMode) 0f else morphFraction)
        if (isVoiceHoldMode && isListPaddedForExpandedRest && !lastImeAnimating && lastImeFraction == 0f && !isListPaddedForOpenIme) {
            settleRestListPaddingForMorph()
        }
    }

    private fun refreshComposerActionVisuals() {
        val p = AppStore.palette
        val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId }
        val hasTextOrAttachments = !inputField.text.isNullOrBlank() || stagedAttachments.isNotEmpty()
        val isRunning = conv?.runState?.canStop == true
        voiceBtn.contentDescription = if (isVoiceHoldMode) L("切换到键盘", "Switch to keyboard") else L("语音输入", "Voice input")
        actionCircleBtn.contentDescription = when {
            hasTextOrAttachments -> L("发送消息", "Send message")
            isRunning -> L("停止生成", "Stop generating")
            else -> L("语音输入", "Voice input")
        }
        val isRunningDirect = isRunning && conv?.kind != BotConvKind.GROUP

        if (isVoiceHoldMode) {
            voiceBtn.visibility = View.VISIBLE
            voiceIcon.setImageDrawable(AppIconDrawable(AppIcon.CHAT, p.textSecondary, dpF(1.85f)))
            stopRunBtn.visibility = View.GONE
            steerBtn.visibility = View.GONE
            actionCircleBtn.visibility = View.GONE
            return
        }

        if (hasTextOrAttachments) {
            voiceBtn.visibility = View.VISIBLE
            voiceIcon.setImageDrawable(AppIconDrawable(AppIcon.MIC, p.textSecondary, dpF(1.85f)))
            stopRunBtn.visibility = if (isRunning) View.VISIBLE else View.GONE
            if (isRunning) {
                stopRunBtn.background = android.graphics.drawable.InsetDrawable(circleBg(p.bgElevated, dp(0.5f).coerceAtLeast(1), p.borderStrong), dp(5f))
                stopRunIcon.setImageDrawable(AppIconDrawable(AppIcon.STOP, p.danger, dpF(1.85f)))
            }
            steerBtn.visibility = if (isRunningDirect) View.VISIBLE else View.GONE
            steerBtn.setTextColor(p.textPrimary)
            steerBtn.background = android.graphics.drawable.InsetDrawable(roundedBg(p.bgElevated, dpF(16f)), 0, dp(6f), 0, dp(6f))
            steerBtn.setPadding(dp(9f), 0, dp(9f), 0)
            actionCircleBtn.visibility = View.VISIBLE
            actionCircleBtn.background = android.graphics.drawable.InsetDrawable(circleBg(p.textPrimary), dp(5f))
            actionCircleIcon.setImageDrawable(AppIconDrawable(AppIcon.SEND_UP, p.bgSurface, dpF(2.1f)))
        } else {
            stopRunBtn.visibility = View.GONE
            steerBtn.visibility = View.GONE
            if (isRunning) {
                voiceBtn.visibility = View.VISIBLE
                voiceIcon.setImageDrawable(AppIconDrawable(AppIcon.MIC, p.textSecondary, dpF(1.85f)))
                actionCircleBtn.visibility = View.VISIBLE
                actionCircleBtn.background = android.graphics.drawable.InsetDrawable(circleBg(p.textPrimary), dp(5f))
                actionCircleIcon.setImageDrawable(AppIconDrawable(AppIcon.STOP, p.bgSurface, dpF(1.9f)))
            } else {
                voiceBtn.visibility = View.GONE
                actionCircleBtn.visibility = View.VISIBLE
                actionCircleBtn.background = android.graphics.drawable.InsetDrawable(if (p.isDark) {
                    circleBg(p.voiceCircleBg, dp(0.75f).coerceAtLeast(1), p.borderStrong)
                } else {
                    circleBg(p.voiceCircleBg)
                }, dp(5f))
                actionCircleIcon.setImageDrawable(AppIconDrawable(AppIcon.VOICE, 0xFFFFFFFF.toInt(), dpF(1.85f)))
            }
        }
    }

    private fun attachmentIcon(kind: AttachmentKind): AppIcon = when (kind) {
        AttachmentKind.IMAGE -> AppIcon.IMAGE
        AttachmentKind.FILE -> AppIcon.FILE
        AttachmentKind.VIDEO -> AppIcon.VIDEO
        AttachmentKind.CAMERA_PHOTO -> AppIcon.CAMERA
    }

    private fun rebuildAttachmentStrip() {
        val p = AppStore.palette
        attachmentStripRow.removeAllViews()
        if (stagedAttachments.isEmpty()) {
            attachmentStripScroll.visibility = View.GONE
            val desiredTopPad = dp(13f)
            val desiredMinH = dp(BorderlessDockMath.COMPOSER_EXPANDED_MIN_HEIGHT_DP)
            if (inputField.paddingTop != desiredTopPad || inputField.minimumHeight != desiredMinH) {
                inputField.setPadding(dp(16f), desiredTopPad, dp(16f), dp(46f))
                inputField.minHeight = desiredMinH
                composerCard.requestLayout()
            }
            return
        }
        attachmentStripScroll.visibility = if (isVoiceHoldMode) View.GONE else View.VISIBLE
        val resolvedList = AppStore.resolveStagedAttachments(stagedAttachments)
        val visualList = resolvedList.filter { AttachmentMediaPreview.isVisualMedia(it) }
        val hasVisual = visualList.isNotEmpty()
        val desiredTopPad = if (hasVisual) dp(71f) else dp(55f)
        val desiredMinH = if (hasVisual) dp(148f) else dp(132f)
        if (inputField.paddingTop != desiredTopPad || inputField.minimumHeight != desiredMinH) {
            inputField.setPadding(dp(16f), desiredTopPad, dp(16f), dp(46f))
            inputField.minHeight = desiredMinH
            composerCard.requestLayout()
        }
        resolvedList.forEachIndexed { idx, att ->
            val st = att.uploadStatus
            val isUploading = st == AttachmentUploadStatus.PREPARING || st == AttachmentUploadStatus.UPLOADING
            val isFailed = st == AttachmentUploadStatus.FAILED
            val isUploaded = st == AttachmentUploadStatus.UPLOADED
            if (AttachmentMediaPreview.isVisualMedia(att)) {
                val visualIdx = visualList.indexOfFirst { it.id == att.id }.coerceAtLeast(0)
                val thumbSize = dp(52f)
                val card = FrameLayout(context).apply {
                    background = roundedBg(
                        fillColor = p.bgSurface,
                        radiusPx = dpF(11f),
                        strokeWidthPx = dp(if (isFailed) 1.25f else 0.65f).coerceAtLeast(1),
                        strokeColor = if (isFailed) p.danger else p.borderStrong,
                    )
                }
                val thumbView = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dpF(11f))
                        }
                    }
                    setOnClickListener {
                        if (isFailed) {
                            AppStore.retryAttachmentPreUpload(att)
                        } else {
                            AttachmentMediaPreview.showFullScreenViewer(context, visualList, visualIdx)
                        }
                    }
                }
                AttachmentMediaPreview.bindThumbnail(thumbView, att, thumbSize * 2, thumbSize * 2)
                card.addView(thumbView, FrameLayout.LayoutParams(thumbSize, thumbSize))
                if (att.kind == AttachmentKind.VIDEO && !isUploading && !isFailed) {
                    val playBadge = FrameLayout(context).apply {
                        background = roundedBg(0x88000000.toInt(), dpF(10f))
                        addView(
                            ImageView(context).apply {
                                layoutParams = FrameLayout.LayoutParams(dp(11f), dp(11f), Gravity.CENTER).apply {
                                    marginStart = dp(1f)
                                }
                                setImageDrawable(AppIconDrawable(AppIcon.PLAY, 0xFFFFFFFF.toInt(), dpF(1.7f)))
                            },
                        )
                    }
                    card.addView(playBadge, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
                }
                if (isUploading) {
                    val overlay = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        background = roundedBg(0x99000000.toInt(), dpF(12f))
                        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
                    }
                    val pct = (att.uploadProgress.coerceIn(0f, 1f) * 100f).toInt()
                    overlay.addView(
                        TextView(context).apply {
                            text = if (st == AttachmentUploadStatus.PREPARING || (att.sizeBytes ?: 0L) <= 0L) "…" else "$pct%"
                            textSize = 11f
                            typeface = fontSemibold
                            setTextColor(0xFFFFFFFF.toInt())
                            gravity = Gravity.CENTER
                        },
                    )
                    overlay.addView(
                        ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                            max = 100
                            isIndeterminate = st == AttachmentUploadStatus.PREPARING || (att.sizeBytes ?: 0L) <= 0L
                            progress = pct.coerceIn(2, 100)
                            progressTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
                            indeterminateTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
                        },
                        LinearLayout.LayoutParams(dp(40f), dp(3f)).apply { topMargin = dp(3f) },
                    )
                    card.addView(overlay, FrameLayout.LayoutParams(thumbSize, thumbSize))
                } else if (isFailed) {
                    val retryOverlay = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        background = roundedBg(0xB3000000.toInt(), dpF(12f))
                        contentDescription = L("上传失败，点按重试", "Upload failed, tap to retry")
                        setOnClickListener {
                            AppStore.retryAttachmentPreUpload(att)
                        }
                    }
                    retryOverlay.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f))
                            setImageDrawable(AppIconDrawable(AppIcon.REFRESH, p.danger, dpF(2.1f)))
                        },
                    )
                    retryOverlay.addView(
                        TextView(context).apply {
                            text = L("重试", "Retry")
                            textSize = MiloTypography.BADGE
                            typeface = fontMedium
                            setTextColor(0xFFFFFFFF.toInt())
                        },
                    )
                    card.addView(retryOverlay, FrameLayout.LayoutParams(thumbSize, thumbSize))
                } else if (isUploaded) {
                    val okBadge = FrameLayout(context).apply {
                        background = roundedBg(p.success, dpF(8f))
                        contentDescription = L("已上传", "Uploaded")
                        addView(
                            ImageView(context).apply {
                                layoutParams = FrameLayout.LayoutParams(dp(9f), dp(9f), Gravity.CENTER)
                                setImageDrawable(AppIconDrawable(AppIcon.CHECK, 0xFFFFFFFF.toInt(), dpF(2.2f)))
                            },
                        )
                    }
                    card.addView(
                        okBadge,
                        FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.BOTTOM or Gravity.END).apply {
                            bottomMargin = dp(3f)
                            marginEnd = dp(3f)
                        },
                    )
                }
                val removeBadge = FrameLayout(context).apply {
                    background = roundedBg(0xB3000000.toInt(), dpF(9f))
                    contentDescription = if (isUploading) {
                        L("取消上传 ${att.name}", "Cancel upload ${att.name}")
                    } else {
                        L("移除 ${att.name}", "Remove ${att.name}")
                    }
                    addView(
                        ImageView(context).apply {
                            layoutParams = FrameLayout.LayoutParams(dp(10f), dp(10f), Gravity.CENTER)
                            setImageDrawable(AppIconDrawable(AppIcon.CLOSE, 0xFFFFFFFF.toInt(), dpF(2.0f)))
                        },
                    )
                    setOnClickListener {
                        AppStore.cancelAttachmentPreUpload(att.id)
                        stagedAttachments.removeAll { s -> s.id == att.id }
                        rebuildAttachmentStrip()
                        refreshComposerActionVisuals()
                        updateListPadding()
                    }
                }
                card.addView(
                    removeBadge,
                    FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.TOP or Gravity.END).apply {
                        topMargin = dp(3f)
                        marginEnd = dp(3f)
                    },
                )
                attachmentStripRow.addView(
                    card,
                    LinearLayout.LayoutParams(thumbSize, thumbSize).apply {
                        if (idx > 0) marginStart = dp(6f)
                    },
                )
            } else {
                val chipOuter = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10f), dp(6f), dp(9f), dp(6f))
                    background = roundedBg(
                        fillColor = if (isFailed) ColorUtils.setAlphaComponent(p.danger, if (p.isDark) 36 else 20) else p.bgSurface,
                        radiusPx = dpF(11f),
                        strokeWidthPx = dp(if (isFailed) 0.9f else 0.65f).coerceAtLeast(1),
                        strokeColor = if (isFailed) p.danger else p.borderStrong,
                    )
                    setOnClickListener {
                        if (isFailed) {
                            AppStore.retryAttachmentPreUpload(att)
                        } else {
                            AttachmentMediaPreview.openOrPreviewAttachment(context, att, visualList)
                        }
                    }
                }
                val chip = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                chip.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f)).apply { marginEnd = dp(6f) }
                        setImageDrawable(AppIconDrawable(attachmentIcon(att.kind), if (isFailed) p.danger else p.textPrimary, dpF(1.85f)))
                    },
                )
                val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(
                    TextView(context).apply {
                        val sz = att.formattedSizeLabel()
                        text = if (sz != null) "${att.name} · $sz" else att.name
                        textSize = 12.5f
                        typeface = fontMedium
                        setTextColor(if (isFailed) p.danger else p.textPrimary)
                        maxLines = 1
                        maxWidth = dp(160f)
                        ellipsize = TextUtils.TruncateAt.MIDDLE
                    },
                )
                if (isUploading || isFailed) {
                    val uploadProgress = att.formattedUploadProgressLabel()?.let { MiloL10n.localize(it) }
                    val sub = if (isFailed) {
                        L(
                            "${uploadProgress ?: "上传失败"} · 点按重试",
                            "${uploadProgress ?: "Upload failed"} · Tap to retry",
                        )
                    } else {
                        uploadProgress ?: L("上传中…", "Uploading…")
                    }
                    textCol.addView(
                        TextView(context).apply {
                            text = sub
                            textSize = MiloTypography.BADGE
                            typeface = fontRegular
                            setTextColor(if (isFailed) p.danger else p.textMuted)
                            maxLines = 1
                            maxWidth = dp(160f)
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                }
                chip.addView(textCol)
                if (isUploaded) {
                    chip.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginStart = dp(4f) }
                            contentDescription = L("已上传", "Uploaded")
                            setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.success, dpF(2.1f)))
                        },
                    )
                } else if (isFailed) {
                    chip.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginStart = dp(4f) }
                            contentDescription = L("点按重试上传", "Tap to retry upload")
                            setImageDrawable(AppIconDrawable(AppIcon.REFRESH, p.danger, dpF(2.0f)))
                        },
                    )
                }
                chip.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(4f) }
                        setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
                        contentDescription = if (isUploading) {
                            L("取消上传 ${att.name}", "Cancel upload ${att.name}")
                        } else {
                            L("移除 ${att.name}", "Remove ${att.name}")
                        }
                        setImageDrawable(AppIconDrawable(AppIcon.CLOSE, if (isFailed) p.danger else p.textMuted, dpF(1.85f)))
                        setOnClickListener {
                            AppStore.cancelAttachmentPreUpload(att.id)
                            stagedAttachments.removeAll { s -> s.id == att.id }
                            rebuildAttachmentStrip()
                            refreshComposerActionVisuals()
                            updateListPadding()
                        }
                    },
                )
                chipOuter.addView(chip)
                if (isUploading) {
                    chipOuter.addView(
                        ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                            max = 100
                            isIndeterminate = st == AttachmentUploadStatus.PREPARING || (att.sizeBytes ?: 0L) <= 0L
                            progress = (att.uploadProgress.coerceIn(0f, 1f) * 100f).toInt().coerceIn(2, 100)
                            progressTintList = ColorStateList.valueOf(p.accent)
                            indeterminateTintList = ColorStateList.valueOf(p.accent)
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2.5f)).apply {
                            topMargin = dp(4f)
                        },
                    )
                }
                attachmentStripRow.addView(
                    chipOuter,
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) marginStart = dp(6f)
                    },
                )
            }
        }
    }

    private fun buildSubBarCapsulePill(
        label: String,
        active: Boolean,
        hasUnread: Boolean = false,
        onTap: () -> Unit,
    ): LiquidGlassLinearLayout {
        val p = AppStore.palette
        val pill = LiquidGlassLinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11f), dp(6f), dp(12f), dp(6f))
            applyLiquidGlass(p.isDark, dpF(15f), elevationDp = if (active) 5.5f else 2.5f)
            setOnClickListener {
                onTap()
            }
        }
        if (active) {
            pill.addView(
                View(context).apply { background = roundedBg(p.accent, dpF(3f)) },
                LinearLayout.LayoutParams(dp(6f), dp(6f)).apply { marginEnd = dp(6f) },
            )
        }
        pill.addView(
            TextView(context).apply {
                text = label
                textSize = 12.5f
                typeface = if (active) fontSemibold else fontRegular
                setTextColor(if (active) p.textPrimary else p.textSecondary)
                maxLines = 1
            },
        )
        if (!active && hasUnread) {
            pill.addView(
                View(context).apply { background = roundedBg(p.accent, dpF(3f)) },
                LinearLayout.LayoutParams(dp(5.5f), dp(5.5f)).apply { marginStart = dp(5f) },
            )
        }
        return pill
    }

    private fun rebuildSubBar(conv: BotConversation) {
        val p = AppStore.palette
        subBarWrap.removeAllViews()
        var hasContent = false

        if (conv.kind == BotConvKind.GROUP && conv.topics.size > 1) {
            hasContent = true
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
                setPadding(dp(2f), dp(2f), dp(2f), dp(4f))
            }
            conv.topics.forEach { topic ->
                val pill = buildSubBarCapsulePill(
                    label = "# ${topic.title}",
                    active = topic.id == conv.activeTopicId,
                    hasUnread = topic.hasUnread,
                ) {
                    AppStore.selectGroupTopic(conv.id, topic.id)
                }
                row.addView(
                    pill,
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8f)
                    },
                )
            }
            subBarWrap.addView(
                HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    overScrollMode = View.OVER_SCROLL_NEVER
                    clipChildren = false
                    clipToPadding = false
                    addView(row)
                },
            )
        } else if (conv.kind != BotConvKind.GROUP && conv.sideChats.isNotEmpty()) {
            val sideScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                clipChildren = false
                clipToPadding = false
            }
            val sideRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
                setPadding(dp(2f), dp(2f), dp(2f), dp(4f))
            }
            val mainPill = buildSubBarCapsulePill(
                label = L("# 主聊", "# Main"),
                active = conv.activeSideChatId == null,
            ) {
                AppStore.selectBotSideChat(conv.id, null)
            }.apply {
                contentDescription = L("切换到主聊", "Switch to main chat")
            }
            sideRow.addView(
                mainPill,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8f)
                },
            )
            conv.sideChats.forEach { side ->
                val active = conv.activeSideChatId == side.id
                val pill = buildSubBarCapsulePill(
                    label = "# ${side.title}",
                    active = active,
                    hasUnread = side.hasUnread,
                ) {
                    AppStore.selectBotSideChat(conv.id, side.id)
                }.apply {
                    contentDescription = L(
                        "旁聊 ${side.title}，长按可拖动调整位置或拖入垃圾箱删除",
                        "Side chat ${side.title}, long press to reorder or drag to trash to delete",
                    )
                    isLongClickable = true
                    setMiloLongClickListener { v ->
                        startSideChatDrag(conv, side, v, sideScroll, sideRow)
                        true
                    }
                }
                sideRow.addView(
                    pill,
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8f)
                    },
                )
            }
            sideScroll.addView(sideRow)
            subBarWrap.addView(
                sideScroll,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (hasContent) topMargin = dp(6f)
                },
            )
            hasContent = true
        }

        subBarWrap.visibility = if (hasContent) View.VISIBLE else View.GONE
    }

    private fun startSideChatDrag(
        conv: BotConversation,
        side: BotSideChat,
        pillView: View,
        sideScroll: HorizontalScrollView,
        sideRow: LinearLayout,
    ) {
        val sideIdx = conv.sideChats.indexOfFirst { it.id == side.id }
        if (sideIdx < 0) return
        cancelSideChatDragImmediate()
        pillView.parent?.requestDisallowInterceptTouchEvent(true)
        HapticsEngine.longPressActivate(pillView)

        val selfLoc = IntArray(2)
        getLocationOnScreen(selfLoc)
        val pillLoc = IntArray(2)
        pillView.getLocationOnScreen(pillLoc)

        val originX = (pillLoc[0] - selfLoc[0]).toFloat()
        val originY = (pillLoc[1] - selfLoc[1]).toFloat()
        val touchLocalX = (lastTouchRawX - selfLoc[0]).let { if (lastTouchRawX > 0f) it else originX + pillView.width * 0.5f }
        val touchLocalY = (lastTouchRawY - selfLoc[1]).let { if (lastTouchRawY > 0f) it else originY + pillView.height * 0.5f }

        val p = AppStore.palette
        val clone = buildSubBarCapsulePill(
            label = "# ${side.title}",
            active = conv.activeSideChatId == side.id,
            onTap = {},
        ).apply {
            isClickable = false
            isFocusable = false
            elevation = dpF(16f)
        }
        addView(clone, LayoutParams(pillView.width, pillView.height))
        clone.translationX = originX
        clone.translationY = originY
        clone.scaleX = 1.08f
        clone.scaleY = 1.08f
        clone.translationY = originY - dpF(6f)

        pillView.alpha = 0.24f

        dragSideConvId = conv.id
        dragSideChat = side
        updateScrollToBottomVisibility()
        dragInitialSideOrder = conv.sideChats.toList()
        dragCurrentIdx = sideIdx
        dragOrderDirty = false
        dragSourcePillView = pillView
        dragSideRow = sideRow
        dragSideScroll = sideScroll
        dragFloatingPill = clone
        dragFingerOffsetX = (touchLocalX - originX).coerceIn(dpF(12f), (pillView.width - dpF(12f)).coerceAtLeast(dpF(12f)))
        dragFingerOffsetY = (touchLocalY - originY).coerceIn(dpF(8f), (pillView.height - dpF(8f)).coerceAtLeast(dpF(8f)))
        isHoveringTrash = false

        val trashLp = trashDropWrap.layoutParams as LayoutParams
        trashLp.gravity = Gravity.CENTER
        trashLp.topMargin = 0
        trashDropWrap.layoutParams = trashLp
        trashCircle.background = roundedBg(p.bgSurface, dpF(36f), dp(1.5f).coerceAtLeast(1), p.danger)
        applySoftShadow(trashCircle, 14f)
        trashIcon.setImageDrawable(AppIconDrawable(AppIcon.TRASH, p.danger, dpF(2.15f)))
        trashLabel.text = L("拖入删除", "Drag here to delete")
        trashLabel.setTextColor(p.textSecondary)
        trashDropWrap.bringToFront()
        clone.bringToFront()
        trashDropWrap.visibility = View.VISIBLE
        trashDropWrap.alpha = 0f
        trashDropWrap.scaleX = 0.65f
        trashDropWrap.scaleY = 0.65f
        trashCircle.scaleX = 1f
        trashCircle.scaleY = 1f
        trashDropWrap.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(MiloMotion.QUICK_MS)
            .setInterpolator(MiloMotion.EASE_OUT)
            .start()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN || ev.actionMasked == MotionEvent.ACTION_MOVE) {
            lastTouchRawX = ev.rawX
            lastTouchRawY = ev.rawY
        }
        if (dragSideChat != null) {
            return handleSideChatDragTouch(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun handleSideChatDragTouch(ev: MotionEvent): Boolean {
        val convId = dragSideConvId ?: return false
        val side = dragSideChat ?: return false
        val floating = dragFloatingPill ?: return false
        val p = AppStore.palette

        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val selfLoc = IntArray(2)
                getLocationOnScreen(selfLoc)
                val localX = ev.rawX - selfLoc[0]
                val localY = ev.rawY - selfLoc[1]
                floating.translationX = localX - dragFingerOffsetX
                floating.translationY = localY - dragFingerOffsetY - dpF(6f)

                val trashLoc = IntArray(2)
                trashCircle.getLocationOnScreen(trashLoc)
                val trashCx = trashLoc[0] + trashCircle.width * 0.5f
                val trashCy = trashLoc[1] + trashCircle.height * 0.5f
                val floatLoc = IntArray(2)
                floating.getLocationOnScreen(floatLoc)
                val pillCx = floatLoc[0] + floating.width * 0.5f
                val pillCy = floatLoc[1] + floating.height * 0.5f
                val overTrash = trashCircle.width > 0 && (
                    hypot(ev.rawX - trashCx, ev.rawY - trashCy) <= dpF(74f) ||
                        hypot(pillCx - trashCx, pillCy - trashCy) <= dpF(70f)
                    )

                if (overTrash != isHoveringTrash) {
                    isHoveringTrash = overTrash
                    if (overTrash) {
                        HapticsEngine.destructiveWarning(this)
                        trashCircle.background = roundedBg(p.danger, dpF(36f))
                        trashIcon.setImageDrawable(AppIconDrawable(AppIcon.TRASH, Color.WHITE, dpF(2.2f)))
                        trashLabel.text = L("松手删除", "Release to delete")
                        trashLabel.setTextColor(p.danger)
                        trashCircle.animate().scaleX(1.18f).scaleY(1.18f).setDuration(MiloMotion.PRESS_UP_MS).setInterpolator(MiloMotion.EASE_OUT).start()
                        floating.animate().scaleX(0.88f).scaleY(0.88f).alpha(0.82f).setDuration(MiloMotion.PRESS_UP_MS).setInterpolator(MiloMotion.EASE_OUT).start()
                    } else {
                        HapticsEngine.gestureDetent(this)
                        trashCircle.background = roundedBg(p.bgSurface, dpF(36f), dp(1.5f).coerceAtLeast(1), p.danger)
                        trashIcon.setImageDrawable(AppIconDrawable(AppIcon.TRASH, p.danger, dpF(2.15f)))
                        trashLabel.text = L("拖入删除", "Drag here to delete")
                        trashLabel.setTextColor(p.textSecondary)
                        trashCircle.animate().scaleX(1f).scaleY(1f).setDuration(MiloMotion.PRESS_UP_MS).setInterpolator(MiloMotion.EASE_OUT).start()
                        floating.animate().scaleX(1.08f).scaleY(1.08f).alpha(1f).setDuration(MiloMotion.PRESS_UP_MS).setInterpolator(MiloMotion.EASE_OUT).start()
                    }
                }

                if (!overTrash) {
                    val scroll = dragSideScroll
                    if (scroll != null) {
                        if (ev.rawX < selfLoc[0] + dpF(42f)) {
                            scroll.scrollBy(-dp(6f), 0)
                        } else if (ev.rawX > selfLoc[0] + width - dpF(42f)) {
                            scroll.scrollBy(dp(6f), 0)
                        }
                    }
                    val row = dragSideRow
                    val conv = AppStore.botConversations.firstOrNull { it.id == convId }
                    val curIdx = conv?.sideChats?.indexOfFirst { it.id == side.id } ?: -1
                    if (row != null && conv != null && curIdx in conv.sideChats.indices && curIdx + 1 < row.childCount) {
                        dragCurrentIdx = curIdx
                        val siblingLoc = IntArray(2)
                        var targetIdx = -1
                        for (i in conv.sideChats.indices) {
                            if (i == curIdx) continue
                            val child = row.getChildAt(i + 1) ?: continue
                            child.getLocationOnScreen(siblingLoc)
                            val childCx = siblingLoc[0] + child.width * 0.5f
                            if ((i < curIdx && pillCx < childCx) || (i > curIdx && pillCx > childCx)) {
                                targetIdx = i
                                break
                            }
                        }
                        if (targetIdx in conv.sideChats.indices && targetIdx != curIdx && targetIdx + 1 <= row.childCount) {
                            val oldLefts = IntArray(row.childCount)
                            for (c in 1 until row.childCount) {
                                oldLefts[c] = row.getChildAt(c).left
                            }
                            val oldChildViews = (1 until row.childCount).map { row.getChildAt(it) }
                            val movedData = conv.sideChats.removeAt(curIdx)
                            conv.sideChats.add(targetIdx, movedData)
                            val movedView = row.getChildAt(curIdx + 1)
                            if (movedView != null) {
                                row.removeViewAt(curIdx + 1)
                                row.addView(movedView, (targetIdx + 1).coerceIn(1, row.childCount))
                            }
                            dragCurrentIdx = targetIdx
                            dragOrderDirty = true
                            HapticsEngine.gestureDetent(this)
                            row.post {
                                for (idx in oldChildViews.indices) {
                                    val v = oldChildViews[idx]
                                    if (v === dragSourcePillView) continue
                                    val dx = (oldLefts.getOrElse(idx + 1) { v.left } - v.left).toFloat()
                                    if (kotlin.math.abs(dx) > 1f) {
                                        v.translationX += dx
                                        v.animate().translationX(0f).setDuration(MiloMotion.QUICK_MS).setInterpolator(MiloMotion.EASE_OUT).start()
                                    }
                                }
                            }
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val isCancelled = ev.actionMasked == MotionEvent.ACTION_CANCEL
                val shouldDelete = !isCancelled && isHoveringTrash
                finishSideChatDrag(convId, side, shouldDelete, cancelled = isCancelled)
                return true
            }
        }
        return true
    }

    private fun finishSideChatDrag(convId: String, side: BotSideChat, delete: Boolean, cancelled: Boolean = false) {
        val floating = dragFloatingPill
        val source = dragSourcePillView
        val orderDirty = dragOrderDirty
        val finalIdx = dragCurrentIdx
        val initialOrder = dragInitialSideOrder
        dragSideConvId = null
        dragSideChat = null
        updateScrollToBottomVisibility()
        dragInitialSideOrder = null
        dragCurrentIdx = -1
        dragOrderDirty = false
        dragSideRow = null
        dragSideScroll = null
        isHoveringTrash = false

        if (cancelled && orderDirty && initialOrder != null) {
            val conv = AppStore.botConversations.firstOrNull { it.id == convId }
            if (conv != null) {
                conv.sideChats.clear()
                conv.sideChats.addAll(initialOrder)
                rebuildSubBar(conv)
            }
        }

        trashDropWrap.animate()
            .alpha(0f)
            .scaleX(0.65f)
            .scaleY(0.65f)
            .setDuration(MiloMotion.PRESS_UP_MS)
            .setInterpolator(MiloMotion.EASE_OUT)
            .withEndAction {
                if (dragSideChat == null) {
                    trashDropWrap.visibility = View.GONE
                }
            }
            .start()

        val hasUserHistory = delete && side.messages.any { it.isFromUser }
        if (delete && !hasUserHistory && floating != null) {
            dragFloatingPill = null
            dragSourcePillView = null
            HapticsEngine.gestureDetent(this)
            val selfLoc = IntArray(2)
            getLocationOnScreen(selfLoc)
            val trashLoc = IntArray(2)
            trashCircle.getLocationOnScreen(trashLoc)
            val tx = (trashLoc[0] - selfLoc[0] + trashCircle.width * 0.5f) - floating.width * 0.5f
            val ty = (trashLoc[1] - selfLoc[1] + trashCircle.height * 0.5f) - floating.height * 0.5f
            floating.animate()
                .translationX(tx)
                .translationY(ty)
                .scaleX(0.25f)
                .scaleY(0.25f)
                .alpha(0f)
                .setDuration(MiloMotion.QUICK_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .withEndAction { removeView(floating) }
                .start()
            AppStore.deleteBotSideChat(convId, side.id)
            MiloToast.show(context, L("已删除「${side.title}」", "Deleted \"${side.title}\""))
            return
        }
        if (hasUserHistory) {
            HapticsEngine.destructiveWarning(this)
            MonochromeDialog.showConfirmDestructive(
                context = context,
                title = L("删除旁聊", "Delete Side Chat"),
                message = L(
                    "旁聊「# ${side.title}」包含已有对话记录，确定删除该旁聊及其中消息吗？",
                    "Side chat \"# ${side.title}\" has existing messages. Delete this side chat and its history?",
                ),
                confirmLabel = L("删除", "Delete"),
            ) {
                AppStore.deleteBotSideChat(convId, side.id)
                MiloToast.show(context, L("已删除「${side.title}」", "Deleted \"${side.title}\""))
            }
        }

        if (floating != null && source != null && source.isAttachedToWindow) {
            val selfLoc = IntArray(2)
            getLocationOnScreen(selfLoc)
            val srcLoc = IntArray(2)
            source.getLocationOnScreen(srcLoc)
            val targetX = (srcLoc[0] - selfLoc[0]).toFloat()
            val targetY = (srcLoc[1] - selfLoc[1]).toFloat()
            val startX = floating.translationX
            val startY = floating.translationY
            floating.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(MiloMotion.QUICK_MS).setInterpolator(MiloMotion.EASE_OUT).start()
            dragReturnSpringX?.stop()
            dragReturnSpringY?.stop()
            dragReturnSpringX = ChoreographerSpringAnimator(
                stiffness = 500f,
                dampingRatio = 0.88f,
                onUpdate = { x -> floating.translationX = x },
            ).also { it.animateTo(startX, targetX) }
            dragReturnSpringY = ChoreographerSpringAnimator(
                stiffness = 500f,
                dampingRatio = 0.88f,
                onUpdate = { y -> floating.translationY = y },
                onSettle = {
                    source.alpha = 1f
                    removeView(floating)
                    if (dragFloatingPill === floating) dragFloatingPill = null
                    if (dragSourcePillView === source) dragSourcePillView = null
                    if (!cancelled && orderDirty) {
                        val convNow = AppStore.botConversations.firstOrNull { it.id == convId }
                        val resolvedIdx = convNow?.sideChats?.indexOfFirst { it.id == side.id } ?: finalIdx
                        if (resolvedIdx >= 0) {
                            AppStore.moveBotSideChat(convId, resolvedIdx, resolvedIdx)
                        }
                    }
                },
            ).also { it.animateTo(startY, targetY) }
        } else {
            source?.alpha = 1f
            floating?.let { removeView(it) }
            dragFloatingPill = null
            dragSourcePillView = null
            if (!cancelled && orderDirty) {
                val convNow = AppStore.botConversations.firstOrNull { it.id == convId }
                val resolvedIdx = convNow?.sideChats?.indexOfFirst { it.id == side.id } ?: finalIdx
                if (resolvedIdx >= 0) {
                    AppStore.moveBotSideChat(convId, resolvedIdx, resolvedIdx)
                }
            }
        }
    }

    private fun cancelSideChatDragImmediate() {
        dragReturnSpringX?.stop()
        dragReturnSpringY?.stop()
        dragReturnSpringX = null
        dragReturnSpringY = null
        dragSourcePillView?.alpha = 1f
        dragFloatingPill?.let { removeView(it) }
        dragFloatingPill = null
        dragSourcePillView = null
        dragSideRow = null
        dragSideScroll = null
        dragSideConvId = null
        dragSideChat = null
        updateScrollToBottomVisibility()
        dragInitialSideOrder = null
        dragCurrentIdx = -1
        dragOrderDirty = false
        isHoveringTrash = false
        trashDropWrap.animate().cancel()
        trashDropWrap.visibility = View.GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        unsubscribeUploadState?.invoke()
        unsubscribeUploadState = AppStore.subscribeUploadState {
            if (stagedAttachments.isNotEmpty()) {
                rebuildAttachmentStrip()
                refreshComposerActionVisuals()
            }
        }
        unsubscribeTurnPhase?.invoke()
        unsubscribeTurnPhase = AppStore.subscribeTurnPhase { ev ->
            if (ev.targetType != "bot" || ev.phase != "connected" || ev.bubbleId.isBlank()) return@subscribeTurnPhase
            if (!isAttachedToWindow || !isShown || currentConvId.isEmpty()) return@subscribeTurnPhase
            val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return@subscribeTurnPhase
            if (conv.isMuted || ev.botConvId != conv.id) return@subscribeTurnPhase
            val curTopic = conv.activeTopicId.orEmpty()
            val curSide = conv.activeSideChatId.orEmpty()
            if (ev.topicId != curTopic || ev.sideChatId != curSide) return@subscribeTurnPhase
            knownSeededBotBubbleIds.add(ev.bubbleId)
            turnHapticOrchestrator.receiveConnected(ev.bubbleId)
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) {
            removeCallbacks(hardwareImeFallbackRunnable)
            cancelSideChatDragImmediate()
            stopStreamPacer()
            stopHeaderPresenceAnim()
        } else {
            if (activeHeaderAvatarDrawable?.isAnimating == true) {
                startHeaderPresenceAnim()
            }
            if (pendingPinBottomOnPreDraw) {
                recyclerView.invalidate()
            }
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE || !isShown) {
            stopHeaderPresenceAnim()
        } else if (activeHeaderAvatarDrawable?.isAnimating == true) {
            startHeaderPresenceAnim()
        }
    }

    private var postLayoutScrollBtnScheduled = false
    private val postLayoutScrollBtnRunnable = Runnable {
        postLayoutScrollBtnScheduled = false
        if (!isAttachedToWindow) return@Runnable
        updateScrollToBottomVisibility()
    }

    private fun schedulePostLayoutScrollBtnSync() {
        if (postLayoutScrollBtnScheduled) return
        postLayoutScrollBtnScheduled = true
        recyclerView.post(postLayoutScrollBtnRunnable)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        unsubscribeUploadState?.invoke()
        unsubscribeUploadState = null
        unsubscribeTurnPhase?.invoke()
        unsubscribeTurnPhase = null
        turnHapticOrchestrator.reset()
        hasSeededTurnHaptics = false
        knownSeededBotBubbleIds.clear()
        removeCallbacks(hardwareImeFallbackRunnable)
        recyclerView.removeCallbacks(postLayoutScrollBtnRunnable)
        postLayoutScrollBtnScheduled = false
        cancelSideChatDragImmediate()
        fallbackAnimator?.cancel()
        cancelBottomPinLatch()
        stopStreamPacer()
        stopHeaderPresenceAnim()
        headerEmojiView.animate().cancel()
    }

    private fun resolveHeaderLiveStatus(conv: BotConversation): String? {
        val custom = conv.liveStatusText?.trim().orEmpty()
        return when (conv.runState) {
            BotRunState.RUNNING -> {
                if (custom.isNotEmpty()) {
                    MiloL10n.localize(custom)
                } else {
                    val last = conv.activeMessages().lastOrNull { !it.isContextResetMarker }
                    when {
                        !last?.activityLabel.isNullOrBlank() -> MiloL10n.localize(last?.activityLabel.orEmpty())
                        !last?.thinkingText.isNullOrBlank() && last?.text.isNullOrBlank() -> L("正在思考…", "Thinking…")
                        else -> L("正在输入…", "Typing…")
                    }
                }
            }
            BotRunState.APPROVAL_PAUSED -> if (custom.isNotEmpty()) MiloL10n.localize(custom) else L("等待你确认", "Awaiting approval")
            BotRunState.QUESTION_PENDING -> if (custom.isNotEmpty()) MiloL10n.localize(custom) else L("等待你选择", "Awaiting your choice")
            BotRunState.TAKEOVER_REQUIRED -> if (custom.isNotEmpty()) MiloL10n.localize(custom) else L("等待你接管", "Awaiting takeover")
            BotRunState.IDLE, BotRunState.SCHEDULED_WATCH -> null
        }
    }

    private fun resolveHeaderAvatarMood(conv: BotConversation): BotAvatarMood {
        val isWaiting = conv.runState == BotRunState.APPROVAL_PAUSED ||
            conv.runState == BotRunState.QUESTION_PENDING ||
            conv.runState == BotRunState.TAKEOVER_REQUIRED
        val last = conv.activeMessages().lastOrNull { !it.isContextResetMarker }
        val isBotLast = last != null && !last.isFromUser
        return BotAvatarMotionEngine.resolveMoodForActivity(
            isRunning = conv.runState == BotRunState.RUNNING,
            isWaiting = isWaiting,
            liveStatusText = conv.liveStatusText,
            activityLabel = if (isBotLast) last?.activityLabel else null,
            hasThinking = isBotLast && !last?.thinkingText.isNullOrBlank(),
            hasStreamingText = isBotLast && last?.deliveryStatus == BotDeliveryStatus.REPLYING && !last.text.isBlank(),
            hasProcessSteps = isBotLast && (last?.processSteps?.isNotEmpty() == true),
        )
    }

    private fun rebuildPromptBand(conv: BotConversation) {
        val p = AppStore.palette
        promptBandRow.removeAllViews()
        var addedAny = false

        // 1. Group live presence bar when waiting for members to start replying
        val activeMsgs = conv.activeMessages().filter { !it.isContextResetMarker }
        val hasActiveReplyingBubble = activeMsgs.any { !it.isFromUser && it.deliveryStatus == BotDeliveryStatus.REPLYING }
        if (conv.kind == BotConvKind.GROUP && conv.runState == BotRunState.RUNNING && !hasActiveReplyingBubble) {
            val pill = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(11f), dp(6f), dp(12f), dp(6f))
                background = roundedBg(p.bgSurface, dpF(14f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 3f)
            }
            pill.addView(
                BotTypingDotsView(context, dotDiameterDp = 4.6f).apply { tintColor = p.accent },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(7f) },
            )
            pill.addView(
                TextView(context).apply {
                    text = conv.liveStatusText?.takeIf { it.isNotBlank() }?.let { MiloL10n.localize(it) }
                        ?: L("队友正在思考…", "Teammates are thinking…")
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                },
            )
            promptBandRow.addView(pill)
            addedAny = true
        }

        // 2. Group MENTION_ONLY quick-mention trigger strip when user didn't @ anyone
        if (conv.kind == BotConvKind.GROUP &&
            conv.discussionMode == GroupDiscussionMode.MENTION_ONLY &&
            conv.runState == BotRunState.IDLE
        ) {
            val members = conv.memberBotIds.mapNotNull { AppStore.botById(it) }
            val last = activeMsgs.lastOrNull()
            if (last != null && last.isFromUser && last.id != dismissedMentionHintBubbleId && members.isNotEmpty()) {
                val txt = last.text
                val lower = txt.lowercase()
                val matched = txt.contains("@全体") || members.any { m ->
                    txt.contains("@${m.name}") || lower.contains(m.handle.lowercase())
                }
                if (!matched) {
                    val hintLabel = TextView(context).apply {
                        text = L("点选队友接话：", "Tap to ask a teammate:")
                        textSize = 11.5f
                        typeface = fontMedium
                        setTextColor(p.textMuted)
                        setPadding(dp(2f), dp(6f), dp(6f), dp(6f))
                    }
                    promptBandRow.addView(
                        hintLabel,
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            if (addedAny) marginStart = dp(8f)
                        },
                    )
                    members.forEach { m ->
                        val chip = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            minimumHeight = dp(32f)
                            setPadding(dp(6f), dp(4f), dp(10f), dp(4f))
                            background = roundedBg(p.bgSurface, dpF(16f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                            applySoftShadow(this, 2f)
                            contentDescription = L("让 ${m.name} 回复上一条消息", "Ask ${m.name} to reply to the last message")
                            setOnClickListener {
                                dismissedMentionHintBubbleId = last.id
                                AppStore.sendBotConversationMessage(conv.id, "@${m.name} ${last.text}")
                            }
                        }
                        chip.addView(
                            ImageView(context).apply {
                                scaleType = ImageView.ScaleType.FIT_XY
                                setImageDrawable(BotAvatarDrawable(m.avatarStyle, m.avatarColor, dpF(9f)))
                            },
                            LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(5f) },
                        )
                        chip.addView(
                            TextView(context).apply {
                                text = m.name
                                textSize = 11.5f
                                typeface = fontMedium
                                setTextColor(p.textPrimary)
                            },
                        )
                        promptBandRow.addView(
                            chip,
                            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                marginEnd = dp(6f)
                            },
                        )
                    }
                    promptBandRow.addView(
                        TextView(context).apply {
                            text = L("@全体", "@All")
                            textSize = 11.5f
                            typeface = fontSemibold
                            setTextColor(p.accent)
                            gravity = Gravity.CENTER
                            minimumHeight = dp(32f)
                            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                            background = roundedBg(p.accentSoft, dpF(16f))
                            contentDescription = L("让全体成员回复上一条消息", "Ask all members to reply to the last message")
                            setOnClickListener {
                                dismissedMentionHintBubbleId = last.id
                                AppStore.sendBotConversationMessage(conv.id, "@全体 ${last.text}")
                            }
                        },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = dp(6f)
                        },
                    )
                    promptBandRow.addView(
                        FrameLayout(context).apply {
                            contentDescription = L("关闭点名提示", "Dismiss mention hint")
                            setOnClickListener {
                                dismissedMentionHintBubbleId = last.id
                                rebuildPromptBand(conv)
                                updateListPadding()
                            }
                            addView(
                                ImageView(context).apply {
                                    setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textMuted, dpF(1.8f)))
                                },
                                LayoutParams(dp(14f), dp(14f), Gravity.CENTER),
                            )
                        },
                        LinearLayout.LayoutParams(dp(32f), dp(32f)),
                    )
                    addedAny = true
                }
            }
        }

        // 3. Queued prompts badge
        if (conv.queuedPrompts.isNotEmpty()) {
            val curSideId = conv.activeSideChat()?.id
            val curCount = conv.queuedPrompts.count { it.sideChatId == curSideId }
            val totalCount = conv.queuedPrompts.size
            val bandText = if (conv.sideChats.isNotEmpty() && curCount != totalCount) {
                L(
                    "已记下队列 · 当前 $curCount / 共 $totalCount 条 ▸",
                    "Queued · $curCount here / $totalCount total ▸",
                )
            } else {
                L("已记下队列 · $totalCount 条 ▸", "Queued · $totalCount ▸")
            }
            promptBandRow.addView(
                TextView(context).apply {
                    text = bandText
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    setPadding(dp(11f), dp(5.5f), dp(11f), dp(5.5f))
                    background = roundedBg(p.bgSurface, dpF(13f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                    applySoftShadow(this, 3f)
                    setOnClickListener {
                        BotSheets.showPromptQueueSheet(context, conv.id)
                    }
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    if (addedAny) marginStart = dp(8f)
                },
            )
            addedAny = true
        }

        promptBandScroll.visibility = if (addedAny) View.VISIBLE else View.GONE
    }

    private fun showComposerPlusPopover(anchor: View, conv: BotConversation) {
        val p = AppStore.palette
        isPlusPopoverOpen = true
        updateScrollToBottomVisibility()
        var awaitingMedia = false
        AnchoredPopover.show(
            context = context,
            anchorView = anchor,
            preferredWidthDp = 188f,
            onDismiss = {
                if (!awaitingMedia) {
                    isPlusPopoverOpen = false
                    updateScrollToBottomVisibility()
                    if (!isVoiceHoldMode && !lastImeAnimating && lastImeFraction == 0f &&
                        inputField.text.isNullOrBlank() && !hasComposerExtras()
                    ) {
                        manualExpanded = false
                        animateFallbackMorph(0f)
                    }
                }
            },
        ) { dismiss ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
                background = roundedBg(p.bgSurface, dpF(MiloRadius.LG), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 16f, p.isDark)
            }
            fun addMediaRow(icon: AppIcon, label: String, action: ComposerMediaAction) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
                    setOnClickListener {
                        val requester = onRequestComposerMedia
                        awaitingMedia = requester != null
                        dismiss()
                        isVoiceHoldMode = false
                        syncVoiceModeUi()
                        requester?.invoke(action) { picked ->
                            awaitingMedia = false
                            isPlusPopoverOpen = false
                            updateScrollToBottomVisibility()
                            if (picked.isNotEmpty() && currentConvId == conv.id) {
                                stagedAttachments.addAll(picked)
                                picked.forEach { AppStore.startAttachmentPreUpload(it) }
                                rebuildAttachmentStrip()
                                refreshComposerActionVisuals()
                                updateListPadding()
                                if (!lastImeAnimating && morphFraction < 0.5f) {
                                    manualExpanded = true
                                    animateFallbackMorph(1f)
                                }
                            } else if (!lastImeAnimating && lastImeFraction == 0f &&
                                inputField.text.isNullOrBlank() && !hasComposerExtras()
                            ) {
                                manualExpanded = false
                                animateFallbackMorph(0f)
                            }
                        }
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(12f) }
                        setImageDrawable(AppIconDrawable(icon, p.textPrimary, dpF(1.85f)))
                    },
                )
                row.addView(
                    TextView(context).apply {
                        text = label
                        textSize = 14.5f
                        typeface = fontRegular
                        setTextColor(p.textPrimary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
                card.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }

            addMediaRow(AppIcon.IMAGE, L("图片", "Photos"), ComposerMediaAction.PICK_IMAGE)
            addMediaRow(AppIcon.FILE, L("文件", "Files"), ComposerMediaAction.PICK_FILE)
            addMediaRow(AppIcon.VIDEO, L("视频", "Videos"), ComposerMediaAction.PICK_VIDEO)
            addMediaRow(AppIcon.CAMERA, L("拍照", "Camera"), ComposerMediaAction.TAKE_PHOTO)
            card
        }
    }

    private fun buildHeaderGroupAvatar(memberIds: List<String>): View {
        val p = AppStore.palette
        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
            background = roundedBg(p.bgElevated, dpF(9f), dp(0.5f).coerceAtLeast(1), p.border)
        }
        val members = memberIds.take(4).mapNotNull { AppStore.botById(it) }
        for (r in 0 until 2) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            }
            for (c in 0 until 2) {
                val m = members.getOrNull(r * 2 + c)
                val tile: View = if (m != null) {
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_XY
                        setImageDrawable(BotAvatarDrawable(m.avatarStyle, m.avatarColor, dpF(3.5f)))
                    }
                } else {
                    View(context)
                }
                row.addView(
                    tile,
                    LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        setMargins(dp(0.8f), dp(0.8f), dp(0.8f), dp(0.8f))
                    },
                )
            }
            grid.addView(row)
        }
        return grid
    }

    private fun showGroupModePopover(anchor: View, conv: BotConversation) {
        val p = AppStore.palette
        AnchoredPopover.show(context, anchor, preferredWidthDp = 250f) { dismiss ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                background = roundedBg(p.bgSurface, dpF(18f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 14f)
            }
            GroupDiscussionMode.entries.forEach { mode ->
                val active = mode == conv.discussionMode
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                    background = roundedBg(if (active) p.accentSoft else Color.TRANSPARENT, dpF(12f))
                    setOnClickListener {
                        AppStore.setGroupDiscussionMode(conv.id, mode)
                        dismiss()
                    }
                }
                row.addView(
                    TextView(context).apply {
                        text = if (active) "✓ ${mode.label}" else mode.label
                        textSize = 13.5f
                        typeface = if (active) fontSemibold else fontMedium
                        setTextColor(if (active) p.accent else p.textPrimary)
                    },
                )
                row.addView(
                    TextView(context).apply {
                        text = mode.description
                        textSize = 11f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2f) },
                )
                card.addView(row)
            }
            card
        }
    }

    private fun showTopMorePopover(anchor: View) {
        val p = AppStore.palette
        val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return
        val bot = AppStore.botById(conv.botId) ?: return
        AnchoredPopover.show(context, anchor, preferredWidthDp = 212f) { dismiss ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                background = roundedBg(p.bgSurface, dpF(18f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 14f)
            }
            fun addOpt(icon: AppIcon, label: String, isDanger: Boolean = false, onTap: () -> Unit) {
                val tint = if (isDanger) p.danger else p.textPrimary
                val r = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10f), dp(9.5f), dp(10f), dp(9.5f))
                    applyPressFeedback(p, cornerRadiusDp = 10f)
                    setOnClickListener {
                        dismiss()
                        onTap()
                    }
                }
                r.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(9f) }
                        setImageDrawable(AppIconDrawable(icon, tint, dpF(1.85f)))
                    },
                )
                r.addView(
                    TextView(context).apply {
                        text = label
                        textSize = 14f
                        typeface = fontMedium
                        setTextColor(tint)
                    },
                )
                card.addView(r)
            }
            if (conv.kind == BotConvKind.GROUP) {
                addOpt(AppIcon.USERS, L("群聊资料", "Group Info")) {
                    collapseIme()
                    AppStore.openBotGroupProfile(conv.id, fromChat = true)
                }
                addOpt(AppIcon.SPARKLE, L("讨论模式 · ${conv.discussionMode.label}", "Mode · ${conv.discussionMode.label}")) {
                    showGroupModePopover(anchor, conv)
                }
                addOpt(AppIcon.PLUS, L("新建群话题", "New Topic")) {
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = L("新建群话题", "New Group Topic"),
                        fieldLabel = L("话题名称", "Topic Name"),
                        initialText = L("话题 #${conv.topics.size + 1}", "Topic #${conv.topics.size + 1}"),
                        hintText = L("输入群内话题名称", "Enter topic name"),
                        confirmLabel = L("创建", "Create"),
                    ) { title ->
                        AppStore.createGroupTopic(conv.id, title)
                    }
                }
                addOpt(AppIcon.EDIT, L("重命名对话", "Rename Chat")) {
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = L("重命名对话", "Rename Chat"),
                        fieldLabel = L("对话名称", "Chat Name"),
                        initialText = AppStore.conversationDisplayName(conv),
                        hintText = L("输入对话名称", "Enter chat name"),
                    ) { nextName ->
                        AppStore.renameBotConversation(conv.id, nextName)
                    }
                }
            } else {
                addOpt(AppIcon.PLUS, L("新建旁聊", "New Side Chat")) {
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = L("新建旁聊", "New Side Chat"),
                        fieldLabel = L("旁聊名称", "Side Chat Name"),
                        initialText = L("旁聊 #${conv.sideChats.size + 1}", "Side Chat #${conv.sideChats.size + 1}"),
                        hintText = L("输入旁聊名称（不计入主聊记忆）", "Enter side chat name (excluded from main memory)"),
                        confirmLabel = L("创建", "Create"),
                    ) { title ->
                        AppStore.createBotSideChat(conv.id, title)
                    }
                }
                val activeSide = conv.activeSideChat()
                if (activeSide != null) {
                    addOpt(AppIcon.EDIT, L("重命名当前旁聊", "Rename Side Chat")) {
                        MonochromeDialog.showTextInput(
                            context = context,
                            title = L("重命名当前旁聊", "Rename Side Chat"),
                            fieldLabel = L("旁聊名称", "Side Chat Name"),
                            initialText = activeSide.title,
                            hintText = L("输入旁聊名称", "Enter side chat name"),
                        ) { nextName ->
                            AppStore.renameBotSideChat(conv.id, activeSide.id, nextName)
                        }
                    }
                }
            }
            addOpt(AppIcon.GLOBE, L("打开浏览器", "Open Browser")) {
                val sid = conv.botId.ifBlank { conv.id }
                val botDisplay = AppStore.conversationDisplayName(conv).ifBlank { "Milo" }
                val activeUrl = com.nexusai.app.runtime.LiveBrowserManager.latestFrame(sid)?.pageUrl.orEmpty()
                LiveBrowserTakeoverSheet.show(
                    context = context,
                    sessionId = sid,
                    convId = conv.id,
                    botName = botDisplay,
                    title = L("应用内浏览器", "In-App Browser"),
                    hostName = AppStore.connectedDevices.firstOrNull { it.isCurrent }?.name.orEmpty(),
                    initialUrl = activeUrl,
                    initialControlMode = "USER",
                )
            }
            addOpt(
                if (conv.isPinned) AppIcon.UNPIN else AppIcon.PIN,
                if (conv.isPinned) L("取消置顶", "Unpin") else L("置顶对话", "Pin Chat"),
            ) {
                AppStore.toggleBotConversationPinned(conv.id)
            }
            addOpt(
                AppIcon.LOCK,
                if (conv.isMuted) L("恢复消息提醒", "Unmute") else L("消息免打扰", "Mute Notifications"),
            ) {
                AppStore.toggleBotConversationMuted(conv.id)
            }
            if (isDockedTab) {
                addOpt(AppIcon.UNPIN, L("移出底栏", "Unpin from Dock")) {
                    collapseIme()
                    AppStore.unpinDockItem(AppStore.DOCK_CHIEF_ID)
                }
            }
            addOpt(AppIcon.TRASH, L("删除对话", "Delete Chat"), isDanger = true) {
                MonochromeDialog.showConfirmDestructive(
                    context = context,
                    title = if (conv.kind == BotConvKind.GROUP) L("解散并删除群聊", "Disband & Delete Group") else L("删除对话", "Delete Chat"),
                    message = L(
                        "确定删除「${AppStore.conversationDisplayName(conv)}」吗？消息记录将被移除。",
                        "Delete \"${AppStore.conversationDisplayName(conv)}\"? Message history will be removed.",
                    ),
                    confirmLabel = L("删除", "Delete"),
                ) {
                    collapseIme()
                    AppStore.deleteBotConversation(conv.id)
                }
            }
            card
        }
    }

    private fun showBubbleActionPopover(
        anchor: View,
        screenX: Float,
        screenY: Float,
        item: BotChatBubble,
        conv: BotConversation,
    ) {
        val p = AppStore.palette
        val senderName = resolveSenderDisplayName(item, conv)
        val cleanItemText = com.nexusai.app.model.stripMiloRefContext(item.text)
        val rawPayload = when {
            item.forwardRecord != null -> "${item.forwardRecord.title}\n${item.forwardRecord.lines.joinToString("\n")}"
            cleanItemText.isNotBlank() -> cleanItemText.trim()
            item.attachments.isNotEmpty() -> item.attachments.joinToString("\n") { "[${it.kind.label}] ${it.name}" }
            else -> AppStore.botBubblePlainText(item)
        }
        AnchoredPopover.showAtPoint(
            context = context,
            anchorView = anchor,
            screenX = screenX,
            screenY = screenY,
            preferredWidthDp = 228f,
        ) { dismiss ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                background = roundedBg(p.bgSurface, dpF(18f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 14f)
            }
            if (item.deliveryStatus != BotDeliveryStatus.REPLYING) {
                val reactionStrip = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(dp(2f), dp(4f), dp(2f), dp(4f))
                }
                listOf("👍", "❤️", "🔥", "🤔", "👀").forEach { emoji ->
                    val active = item.reactions.any { it.isFromUser && it.emoji == emoji }
                    reactionStrip.addView(
                        TextView(context).apply {
                            text = emoji
                            textSize = 17f
                            gravity = Gravity.CENTER
                            background = if (active) roundedBg(p.accentSoft, dpF(18f)) else null
                            contentDescription = L("表情表态 $emoji", "React with $emoji")
                            setOnClickListener {
                                if (!active) {
                                    if (!item.isFromUser && emoji in setOf("👍", "❤️", "🔥")) {
                                        val reactAct = if (emoji == "❤️") BotAvatarAction.LOVE_SWOON else BotAvatarAction.GIGGLE_SHIVER
                                        triggerHeaderAvatarBurst(reactAct, 1.85f)
                                    }
                                }
                                dismiss()
                                AppStore.toggleBotBubbleReaction(conv.id, item.id, emoji)
                            }
                        },
                        LinearLayout.LayoutParams(0, dp(42f), 1f),
                    )
                }
                card.addView(reactionStrip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                card.addView(
                    makeDivider(context, p.border),
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)).apply {
                        marginStart = dp(8f)
                        marginEnd = dp(8f)
                        bottomMargin = dp(2f)
                    },
                )
            }
            var currentRow: LinearLayout? = null
            fun addAction(icon: AppIcon, label: String, onTap: () -> Unit) {
                val row = currentRow?.takeIf { it.childCount < 3 } ?: LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    card.addView(this, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                    currentRow = this
                }
                val cell = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(4f), dp(8f), dp(4f), dp(8f))
                    applyPressFeedback(p, cornerRadiusDp = 10f)
                    setOnClickListener {
                        dismiss()
                        onTap()
                    }
                }
                cell.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(17f), dp(17f))
                        setImageDrawable(AppIconDrawable(icon, p.textPrimary, dpF(1.85f)))
                    },
                )
                cell.addView(
                    TextView(context).apply {
                        text = label
                        textSize = 11.5f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                        gravity = Gravity.CENTER
                        maxLines = 1
                    },
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(4f)
                    },
                )
                row.addView(cell, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            addAction(AppIcon.COPY, L("复制", "Copy")) {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Milo", rawPayload))
                MiloToast.show(context, L("已复制", "Copied"))
            }
            addAction(AppIcon.FORWARD, L("转发", "Forward")) {
                collapseIme()
                BotSheets.showForwardSheet(context, conv.id, listOf(item.id))
            }
            addAction(AppIcon.REPLY, L("回复", "Reply")) {
                replyingToBubble = item
                isVoiceHoldMode = false
                syncVoiceModeUi()
                rebuildReplyBanner()
                updateListPadding()
                inputField.requestFocus()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(inputField, InputMethodManager.SHOW_IMPLICIT)
            }
            addAction(AppIcon.MULTI_SELECT, L("多选", "Select")) {
                enterMultiSelectMode(item.id)
            }
            addAction(AppIcon.SELECT_TEXT, L("选择", "Select Text")) {
                collapseIme()
                BotSheets.showSelectTextSheet(context, senderName, rawPayload)
            }
            addAction(AppIcon.SHARE, L("分享", "Share")) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, AppStore.conversationDisplayName(conv))
                    putExtra(Intent.EXTRA_TEXT, rawPayload)
                }
                try {
                    context.startActivity(Intent.createChooser(shareIntent, L("分享消息", "Share Message")))
                } catch (_: Throwable) {
                    MiloToast.show(context, L("未找到可用的分享应用", "No app available to share"))
                }
            }
            if (conv.isInSideChat && rawPayload.isNotBlank()) {
                addAction(AppIcon.FILE, L("记入记忆", "Save Memory")) {
                    if (AppStore.distillSideChatBubbleToMemory(conv.botId, rawPayload)) {
                        MiloToast.show(context, L("已记入长期记忆", "Saved to long-term memory"))
                    } else {
                        MiloToast.show(context, L("该要点已在长期记忆中", "Already in long-term memory"))
                    }
                }
            }
            card
        }
    }

    // --- 多选 (multi-select) mode ---

    private fun enterMultiSelectMode(initialBubbleId: String) {
        if (currentConvId.isEmpty()) return
        collapseIme()
        isMultiSelectMode = true
        selectedBubbleIds.clear()
        selectedBubbleIds.add(initialBubbleId)
        if (replyingToBubble != null) {
            replyingToBubble = null
            rebuildReplyBanner()
        }
        buildMultiSelectBar()
        backBtn.visibility = View.GONE
        headerIdentityCapsule.visibility = View.GONE
        moreBtn.visibility = View.GONE
        onMultiSelectChanged?.invoke(true)
        multiSelectCancelBtn.visibility = View.VISIBLE
        multiSelectTitleCapsule.visibility = View.VISIBLE
        bottomComposerWrap.animate().cancel()
        bottomComposerWrap.animate().alpha(0f).setDuration(MiloMotion.PRESS_UP_MS).setInterpolator(MiloMotion.EASE_OUT).withEndAction {
            if (isMultiSelectMode) bottomComposerWrap.visibility = View.INVISIBLE
        }.start()
        multiSelectBar.translationY = -restDockBasePx().toFloat()
        multiSelectBar.visibility = View.VISIBLE
        multiSelectBar.alpha = 0f
        multiSelectBar.animate().cancel()
        multiSelectBar.animate().alpha(1f).setDuration(MiloMotion.QUICK_MS).setInterpolator(MiloMotion.EASE_OUT).withEndAction(null).start()
        refreshMultiSelectChrome()
        updateListPadding()
        updateScrollToBottomVisibility()
        syncBottomScrim()
        adapter.notifyDataSetChanged()
    }

    private fun exitMultiSelectMode() {
        if (!isMultiSelectMode) return
        isMultiSelectMode = false
        selectedBubbleIds.clear()
        backBtn.visibility = View.VISIBLE
        headerIdentityCapsule.visibility = View.VISIBLE
        moreBtn.visibility = View.VISIBLE
        onMultiSelectChanged?.invoke(false)
        multiSelectCancelBtn.visibility = View.GONE
        multiSelectTitleCapsule.visibility = View.GONE
        multiSelectBar.animate().cancel()
        multiSelectBar.visibility = View.GONE
        bottomComposerWrap.animate().cancel()
        bottomComposerWrap.visibility = View.VISIBLE
        bottomComposerWrap.animate().alpha(1f).setDuration(MiloMotion.QUICK_MS).setInterpolator(MiloMotion.EASE_OUT).withEndAction(null).start()
        updateListPadding()
        updateScrollToBottomVisibility()
        syncBottomScrim()
        adapter.notifyDataSetChanged()
    }

    /** Back press while selecting leaves 多选 instead of popping the chat. */
    fun exitMultiSelectIfActive(): Boolean {
        if (!isMultiSelectMode) return false
        exitMultiSelectMode()
        return true
    }

    private fun toggleBubbleSelection(bubbleId: String) {
        if (!selectedBubbleIds.remove(bubbleId)) {
            selectedBubbleIds.add(bubbleId)
        }
        adapter.notifyBubbleChanged(bubbleId)
        refreshMultiSelectChrome()
    }

    private fun selectedBubblesInOrder(): List<BotChatBubble> {
        val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return emptyList()
        return conv.activeMessages().filter { it.id in selectedBubbleIds && !it.isContextResetMarker }
    }

    private fun refreshMultiSelectChrome() {
        if (!isMultiSelectMode) return
        val p = AppStore.palette
        val count = selectedBubbleIds.size
        multiSelectCancelBtn.applyLiquidGlass(p.isDark, dpF(20f), elevationDp = 6f)
        multiSelectCancelLabel.setTextColor(p.textPrimary)
        multiSelectTitleCapsule.applyLiquidGlass(p.isDark, dpF(20f), elevationDp = 6f)
        multiSelectTitle.setTextColor(p.textPrimary)
        multiSelectTitle.text = if (count > 0) L("已选择 $count 条", "$count selected") else L("选择消息", "Select Messages")
        val enabled = count > 0
        multiSelectActionCells.forEach { cell ->
            cell.alpha = if (enabled) 1f else 0.38f
        }
    }

    private fun buildMultiSelectBar() {
        val p = AppStore.palette
        multiSelectBar.removeAllViews()
        multiSelectActionCells.clear()
        multiSelectBar.background = roundedBg(p.composerBg, dpF(24f), dp(0.75f).coerceAtLeast(1), p.borderStrong)

        fun addCell(icon: AppIcon, label: String, tint: Int, onTap: (View) -> Unit) {
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(4f), 0, dp(4f))
                setOnClickListener { v ->
                    if (selectedBubbleIds.isEmpty()) {
                        HapticsEngine.destructiveWarning(v)
                        MiloToast.show(context, L("请先选择消息", "Select messages first"))
                        return@setOnClickListener
                    }
                    onTap(v)
                }
            }
            cell.addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(icon, tint, dpF(1.85f)))
                },
                LinearLayout.LayoutParams(dp(19f), dp(19f)),
            )
            cell.addView(
                TextView(context).apply {
                    text = label
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(tint)
                },
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(3f)
                },
            )
            multiSelectActionCells.add(cell)
            multiSelectBar.addView(cell, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }

        addCell(AppIcon.FORWARD, L("转发", "Forward"), p.textPrimary) { _ ->
            val ids = selectedBubblesInOrder().map { it.id }
            if (ids.isEmpty()) return@addCell
            BotSheets.showForwardSheet(context, currentConvId, ids) {
                exitMultiSelectMode()
            }
        }
        addCell(AppIcon.COPY, L("复制", "Copy"), p.textPrimary) { v ->
            val conv = AppStore.botConversations.firstOrNull { it.id == currentConvId } ?: return@addCell
            val picked = selectedBubblesInOrder()
            if (picked.isEmpty()) return@addCell
            val payload = if (picked.size == 1) {
                val first = picked.first()
                when {
                    first.forwardRecord != null -> "${MiloL10n.localize(first.forwardRecord.title)}\n${first.forwardRecord.lines.joinToString("\n")}"
                    first.text.isNotBlank() -> first.text.trim()
                    else -> AppStore.botBubblePlainText(first)
                }
            } else {
                picked.joinToString("\n") {
                    val sender = AppStore.botBubbleSenderName(conv, it)
                    val displaySender = if (it.isFromUser) L("我", "Me") else sender
                    L("$displaySender：${AppStore.botBubblePlainText(it)}", "$displaySender: ${AppStore.botBubblePlainText(it)}")
                }
            }
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Milo", payload))
            MiloToast.show(context, if (picked.size > 1) L("已复制 ${picked.size} 条消息", "Copied ${picked.size} messages") else L("已复制", "Copied"))
            exitMultiSelectMode()
        }
        addCell(AppIcon.TRASH, L("删除", "Delete"), p.danger) { v ->
            HapticsEngine.destructiveWarning(v)
            val ids = selectedBubblesInOrder().map { it.id }
            if (ids.isEmpty()) return@addCell
            MonochromeDialog.showConfirmDestructive(
                context = context,
                title = L("删除 ${ids.size} 条消息？", "Delete ${ids.size} message(s)?"),
                message = L("仅从当前聊天记录中移除，删除后无法恢复。", "Removes only from current chat history and cannot be undone."),
                confirmLabel = L("删除", "Delete"),
            ) {
                val convId = currentConvId
                exitMultiSelectMode()
                val removed = AppStore.deleteBotBubbles(convId, ids)
                if (removed > 0) MiloToast.show(context, L("已删除 $removed 条消息", "Deleted $removed message(s)"))
            }
        }
    }

    // --- Quiet Luxury Bubble Adapter with DiffUtil ---

    private inner class BubbleAdapter : RecyclerView.Adapter<BubbleAdapter.Holder>() {
        private var conv: BotConversation? = null
        private var bubbles: List<BotChatBubble> = emptyList()
        private var sigs: MutableList<BotBubbleRenderSig> = ArrayList()
        var flashBubbleId: String? = null

        private fun buildSingleSig(
            targetConv: BotConversation,
            list: List<BotChatBubble>,
            index: Int,
            dark: Boolean,
            bubbleColor: Int,
            accentColor: Int,
            scale: Float,
            isGroup: Boolean,
            lastUserBubbleId: String?,
            latestBrowserBubbleId: String?,
            lastNonMarkerIdx: Int,
        ): BotBubbleRenderSig {
            val item = list[index]
            val sep = timeSeparatorForList(list, index)
            val spk = if (item.isFromUser) {
                null
            } else {
                item.speakerBotId?.let { AppStore.botById(it) } ?: AppStore.botById(targetConv.botId)
            }
            return BotBubbleRenderSig.fromBubble(
                item = item,
                isLatestUserBubble = item.isFromUser && item.id == lastUserBubbleId,
                takeoverSuperseded = item.takeoverCard?.isBrowserTakeover == true &&
                    (item.id != latestBrowserBubbleId || index < lastNonMarkerIdx),
                timeSeparator = sep,
                multiSelect = isMultiSelectMode,
                checked = item.id in selectedBubbleIds,
                isDark = dark,
                isEnglish = MiloL10n.isEnglish,
                fontScale = scale,
                userBubbleColor = bubbleColor,
                accentColor = accentColor,
                isGroup = isGroup,
                speakerName = spk?.name,
                speakerStyle = spk?.avatarStyle?.name,
                speakerColor = spk?.avatarColor,
            )
        }

        private fun buildSigs(targetConv: BotConversation, list: List<BotChatBubble>): MutableList<BotBubbleRenderSig> {
            val pal = AppStore.palette
            val dark = pal.isDark
            val bubbleColor = pal.wechatBubbleOut
            val accentColor = pal.accent
            val scale = AppStore.chatFontScale.scaleFactor
            val isGroup = targetConv.kind == BotConvKind.GROUP
            val lastUserBubbleId = list.lastOrNull { it.isFromUser && !it.isContextResetMarker }?.id
            val latestBrowserBubbleId = list.lastOrNull { it.takeoverCard?.isBrowserTakeover == true && it.takeoverCard?.isResolved == false }?.id
            val lastNonMarkerIdx = list.indexOfLast { !it.isContextResetMarker }
            return ArrayList<BotBubbleRenderSig>(list.size).apply {
                for (index in list.indices) {
                    add(
                        buildSingleSig(
                            targetConv = targetConv,
                            list = list,
                            index = index,
                            dark = dark,
                            bubbleColor = bubbleColor,
                            accentColor = accentColor,
                            scale = scale,
                            isGroup = isGroup,
                            lastUserBubbleId = lastUserBubbleId,
                            latestBrowserBubbleId = latestBrowserBubbleId,
                            lastNonMarkerIdx = lastNonMarkerIdx,
                        ),
                    )
                }
            }
        }

        private val displayedTexts = ArrayList<String>()
        private val payloadBotStream = Any()
        private val payloadBubbleMeta = Any()
        private var lastStreamMetaSig: Int = Int.MIN_VALUE

        fun patchStreamingBubble(bubbleId: String, displayedText: String): Boolean {
            val idx = if (bubbles.isNotEmpty() && bubbles[bubbles.lastIndex].id == bubbleId) {
                bubbles.lastIndex
            } else {
                bubbles.indexOfLast { it.id == bubbleId }
            }
            if (idx < 0 || idx >= displayedTexts.size) return false
            if (displayedTexts[idx] == displayedText) return false
            displayedTexts[idx] = displayedText
            val holder = recyclerView.findViewHolderForAdapterPosition(idx) as? Holder
            if (holder != null) {
                holder.bindStreamPayload(bubbles[idx], conv, displayedText)
            } else {
                notifyItemChanged(idx, payloadBotStream)
            }
            return true
        }

        fun submit(conv: BotConversation, items: List<BotChatBubble>, forceImmediate: Boolean = false) {
            val p = AppStore.palette
            val nextMetaSig = (((if (p.isDark) 1 else 0) * 31 + AppStore.chatFontScale.ordinal) * 31 +
                (if (isMultiSelectMode) 1 else 0)) * 31 + (if (MiloL10n.isEnglish) 1 else 0)

            // In-place streaming tail fast-path: during active streaming ticks when the conversation,
            // item count, theme/font/multiselect meta, and bubble IDs are unchanged, update ONLY the
            // streaming bubble in-place — completely skipping O(N) buildSigs + DiffUtil.calculateDiff!
            if (!forceImmediate &&
                AppStore.isDispatchingStreamingTick &&
                this.conv?.id == conv.id &&
                bubbles.isNotEmpty() &&
                bubbles.size == items.size &&
                sigs.size == items.size &&
                displayedTexts.size == items.size &&
                lastStreamMetaSig == nextMetaSig &&
                !isMultiSelectMode &&
                flashBubbleId == null
            ) {
                val targetBubbleId = AppStore.lastStreamingBotBubbleId
                val targetIdx = when {
                    targetBubbleId != null && bubbles[bubbles.lastIndex].id == targetBubbleId -> bubbles.lastIndex
                    targetBubbleId != null -> bubbles.indexOfLast { it.id == targetBubbleId }
                    else -> bubbles.lastIndex
                }
                if (targetIdx >= 0 &&
                    bubbles[targetIdx].id == items[targetIdx].id &&
                    bubbles[0].id == items[0].id &&
                    !items[targetIdx].isFromUser
                ) {
                    val newSig = buildSingleSig(
                        targetConv = conv,
                        list = items,
                        index = targetIdx,
                        dark = p.isDark,
                        bubbleColor = p.wechatBubbleOut,
                        accentColor = p.accent,
                        scale = AppStore.chatFontScale.scaleFactor,
                        isGroup = conv.kind == BotConvKind.GROUP,
                        lastUserBubbleId = null,
                        latestBrowserBubbleId = null,
                        lastNonMarkerIdx = items.lastIndex,
                    )
                    val newDisp = displayedTextForBubble(items[targetIdx])
                    val changeMode = BotBubbleDiffHelper.classifyChange(
                        oldSig = sigs[targetIdx],
                        newSig = newSig,
                        oldDisplayedText = displayedTexts[targetIdx],
                        newDisplayedText = newDisp,
                        metaUnchanged = true,
                        isFlashing = false,
                    )
                    this.conv = conv
                    this.bubbles = items
                    sigs[targetIdx] = newSig
                    displayedTexts[targetIdx] = newDisp
                    when (changeMode) {
                        BotBubbleChangeMode.SAME -> return
                        BotBubbleChangeMode.STREAM_IN_PLACE -> {
                            val holder = recyclerView.findViewHolderForAdapterPosition(targetIdx) as? Holder
                            if (holder != null) {
                                holder.bindStreamPayload(items[targetIdx], conv, newDisp)
                            } else {
                                notifyItemChanged(targetIdx, payloadBotStream)
                            }
                            return
                        }
                        BotBubbleChangeMode.META_IN_PLACE -> {
                            notifyItemChanged(targetIdx, payloadBubbleMeta)
                            return
                        }
                        BotBubbleChangeMode.FULL_REBIND -> {
                            notifyItemChanged(targetIdx)
                            return
                        }
                    }
                }
            }

            val nextSigs = buildSigs(conv, items)
            val nextDisplayed = ArrayList<String>(items.size)
            for (item in items) {
                nextDisplayed.add(displayedTextForBubble(item))
            }
            if (forceImmediate || bubbles.isEmpty()) {
                this.conv = conv
                this.bubbles = items
                this.sigs = nextSigs
                this.displayedTexts.clear()
                this.displayedTexts.addAll(nextDisplayed)
                this.lastStreamMetaSig = nextMetaSig
                notifyDataSetChanged()
                return
            }
            val old = bubbles
            val oldSigs = sigs
            val oldDisplayed = ArrayList(displayedTexts)
            val metaUnchanged = lastStreamMetaSig == nextMetaSig
            val diff = DiffUtil.calculateDiff(
                object : DiffUtil.Callback() {
                    override fun getOldListSize(): Int = old.size
                    override fun getNewListSize(): Int = items.size
                    override fun areItemsTheSame(o: Int, n: Int): Boolean = old[o].id == items[n].id
                    override fun areContentsTheSame(o: Int, n: Int): Boolean {
                        if (o >= oldSigs.size || n >= nextSigs.size) return false
                        return BotBubbleDiffHelper.classifyChange(
                            oldSig = oldSigs[o],
                            newSig = nextSigs[n],
                            oldDisplayedText = oldDisplayed.getOrNull(o),
                            newDisplayedText = nextDisplayed[n],
                            metaUnchanged = metaUnchanged,
                            isFlashing = flashBubbleId == items[n].id,
                        ) == BotBubbleChangeMode.SAME
                    }

                    override fun getChangePayload(o: Int, n: Int): Any? {
                        if (o >= oldSigs.size || n >= nextSigs.size) return null
                        return when (
                            BotBubbleDiffHelper.classifyChange(
                                oldSig = oldSigs[o],
                                newSig = nextSigs[n],
                                oldDisplayedText = oldDisplayed.getOrNull(o),
                                newDisplayedText = nextDisplayed[n],
                                metaUnchanged = metaUnchanged,
                                isFlashing = flashBubbleId == items[n].id,
                            )
                        ) {
                            BotBubbleChangeMode.STREAM_IN_PLACE -> payloadBotStream
                            BotBubbleChangeMode.META_IN_PLACE -> payloadBubbleMeta
                            BotBubbleChangeMode.SAME, BotBubbleChangeMode.FULL_REBIND -> null
                        }
                    }
                },
                false,
            )
            this.conv = conv
            this.bubbles = items
            this.sigs = nextSigs
            this.displayedTexts.clear()
            this.displayedTexts.addAll(nextDisplayed)
            this.lastStreamMetaSig = nextMetaSig
            diff.dispatchUpdatesTo(this)
        }

        override fun getItemCount(): Int = bubbles.size

        fun notifyBubbleChanged(bubbleId: String) {
            val idx = bubbles.indexOfFirst { it.id == bubbleId }
            val curConv = conv
            if (idx >= 0 && curConv != null) {
                sigs = buildSigs(curConv, bubbles)
                notifyItemChanged(idx)
            } else {
                notifyDataSetChanged()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LinearLayout(parent.context))

        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it === payloadBotStream }) {
                val item = bubbles[position]
                val displayText = displayedTexts.getOrNull(position) ?: item.text
                holder.bindStreamPayload(item, conv, displayText)
                return
            }
            if (payloads.isNotEmpty() && payloads.all { it === payloadBubbleMeta }) {
                val item = bubbles[position]
                holder.bindMetaPayload(item, conv)
                return
            }
            onBindViewHolder(holder, position)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = bubbles[position]
            holder.bindTimeSeparator(timeSeparatorForList(bubbles, position))
            val displayText = displayedTexts.getOrNull(position) ?: item.text
            holder.bind(item, conv, displayText)
            if (item.id == flashBubbleId) {
                flashBubbleId = null
                holder.triggerFlash()
            }
        }

        /** WeChat-style: first message, day change, or a gap of 5+ minutes. Reset markers never carry one. */
        private fun timeSeparatorForList(list: List<BotChatBubble>, position: Int): String? {
            val item = list[position]
            if (item.isContextResetMarker) return null
            var prevIdx = position - 1
            while (prevIdx >= 0 && list[prevIdx].isContextResetMarker) prevIdx--
            val prevMs = if (prevIdx >= 0) list[prevIdx].createdAtMs else null
            return if (BotTimeFormat.needsSeparator(prevMs, item.createdAtMs)) {
                MiloL10n.localize(BotTimeFormat.separatorLabel(item.createdAtMs))
            } else {
                null
            }
        }

        inner class Holder(val outer: LinearLayout) : RecyclerView.ViewHolder(outer) {
            private var lastDownRawX = 0f
            private var lastDownRawY = 0f
            private var flashAnimator: android.animation.ValueAnimator? = null
            private var boundBubbleId: String? = null
            private var boundConvId: String? = null
            private var boundBubbleItem: BotChatBubble? = null
            private var boundMaxContentW: Int = 0
            private var boundBubbleCol: MaxWidthLinearLayout? = null
            private var boundSingleTv: SelectableProseTextView? = null
            private var boundMdCol: LinearLayout? = null
            private var boundPresenceView: BotLivePresenceView? = null
            private var boundPresenceTraceBox: ExpandedBotTraceBoxView? = null
            private var boundPresenceExpanded: Boolean = false
            private var boundIsStreamingBubble: Boolean = false
            private var boundAttachmentCount: Int = 0
            private var boundReactionSlot: FrameLayout? = null
            private var boundReactionTopStart: Boolean = true
            private var boundReceiptTv: TextView? = null
            private var boundReactionKeys: Set<String> = emptySet()
            val root = SelectableRowLayout(outer.context)
            private val timeLabel = TextView(outer.context).apply {
                textSize = 11.5f
                typeface = fontRegular
                gravity = Gravity.CENTER
                visibility = View.GONE
                isClickable = false
                isLongClickable = false
            }

            init {
                outer.orientation = LinearLayout.VERTICAL
                outer.clipChildren = false
                outer.clipToPadding = false
                outer.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12f)
                }
                outer.addView(
                    timeLabel,
                    LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = dp(4f)
                        bottomMargin = dp(12f)
                    },
                )
                root.orientation = LinearLayout.HORIZONTAL
                outer.addView(root, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }

            fun bindTimeSeparator(label: String?) {
                if (label == null) {
                    timeLabel.visibility = View.GONE
                    return
                }
                timeLabel.text = label
                timeLabel.setTextColor(AppStore.palette.textMuted)
                timeLabel.visibility = View.VISIBLE
            }

            fun triggerFlash() {
                flashAnimator?.cancel()
                val p = AppStore.palette
                val maxAlpha = if (p.isDark) 52 else 30
                val radius = dpF(18f)
                root.background = roundedBg(ColorUtils.setAlphaComponent(p.accent, maxAlpha), radius)
                flashAnimator = android.animation.ValueAnimator.ofFloat(1f, 0f).apply {
                    duration = 950L
                    startDelay = 120L
                    addUpdateListener { anim ->
                        val frac = anim.animatedValue as Float
                        val a = (maxAlpha * frac).toInt().coerceIn(0, maxAlpha)
                        if (a <= 0) {
                            root.background = null
                        } else {
                            root.background = roundedBg(ColorUtils.setAlphaComponent(p.accent, a), radius)
                        }
                    }
                    start()
                }
            }

            private var lastDisabledMdTags: Array<Any?> = emptyArray()

            private fun disableChildTextLongClick(view: View) {
                if (view.isLongClickable) {
                    view.isLongClickable = false
                }
                if (view is ViewGroup) {
                    for (i in 0 until view.childCount) {
                        disableChildTextLongClick(view.getChildAt(i))
                    }
                }
            }

            /** Disables long-click only on Markdown child views whose unit tag changed since last tick. */
            private fun disableChangedMdChildrenLongClick(mdCol: LinearLayout) {
                val count = mdCol.childCount
                val prev = lastDisabledMdTags
                val next = if (prev.size == count) prev else arrayOfNulls(count)
                for (i in 0 until count) {
                    val child = mdCol.getChildAt(i)
                    val curTag = child.tag
                    if (i >= prev.size || prev[i] !== curTag) {
                        disableChildTextLongClick(child)
                        next[i] = curTag
                    }
                }
                lastDisabledMdTags = next
            }

            private fun attachBubbleLongPress(target: View, item: BotChatBubble, conv: BotConversation?) {
                if (item.isContextResetMarker || conv == null) return
                target.setOnTouchListener { v, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        lastDownRawX = ev.rawX
                        lastDownRawY = ev.rawY
                    }
                    false
                }
                target.isLongClickable = true
                target.setMiloLongClickListener { v ->
                    HapticsEngine.longPressActivate(v)
                    val sx = if (lastDownRawX > 0f) lastDownRawX else {
                        val loc = IntArray(2)
                        v.getLocationOnScreen(loc)
                        loc[0] + v.width * 0.5f
                    }
                    val sy = if (lastDownRawY > 0f) lastDownRawY else {
                        val loc = IntArray(2)
                        v.getLocationOnScreen(loc)
                        loc[1] + v.height * 0.5f
                    }
                    showBubbleActionPopover(
                        root,
                        sx,
                        sy,
                        boundBubbleItem?.takeIf { it.id == item.id } ?: item,
                        conv,
                    )
                    true
                }
            }

            private fun buildReplyQuoteCard(quote: BotReplyQuote, onDarkBubble: Boolean): View {
                val p = AppStore.palette
                val bgColor = if (onDarkBubble) 0x24FFFFFF else p.bgElevated
                val barColor = if (onDarkBubble) p.wechatBubbleOutText else p.accent
                val textColor = if (onDarkBubble) ColorUtils.setAlphaComponent(p.wechatBubbleOutText, 215) else p.textSecondary
                val box = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(9f), dp(6f), dp(10f), dp(6f))
                    background = roundedBg(bgColor, dpF(10f))
                    setOnClickListener {
                        val idx = bubbles.indexOfFirst { b -> b.id == quote.bubbleId }
                        if (idx >= 0) {
                            flashBubbleId = quote.bubbleId
                            recyclerView.smoothScrollToPosition(idx)
                            (recyclerView.findViewHolderForAdapterPosition(idx) as? Holder)?.let { visibleHolder ->
                                flashBubbleId = null
                                visibleHolder.triggerFlash()
                            }
                        } else {
                            MiloToast.show(context, L("原消息不在当前列表中", "Original message not in current list"))
                        }
                    }
                }
                box.addView(
                    View(context).apply { background = roundedBg(barColor, dpF(1.5f)) },
                    LinearLayout.LayoutParams(dp(2.5f), dp(22f)).apply { marginEnd = dp(7f) },
                )
                val displayQuoteSender = if (quote.senderName == "我") L("我", "Me") else MiloL10n.localize(quote.senderName)
                val displayQuoteExcerpt = MiloL10n.localize(quote.excerpt)
                box.addView(
                    TextView(context).apply {
                        text = L("$displayQuoteSender：$displayQuoteExcerpt", "$displayQuoteSender: $displayQuoteExcerpt")
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(textColor)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        isLongClickable = false
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                return box
            }

            private fun buildAttachmentStripViews(
                attachments: List<ComposerAttachment>,
                item: BotChatBubble,
                conv: BotConversation?,
                alignEnd: Boolean,
                maxContainerWidthPx: Int,
            ): List<View> {
                val p = AppStore.palette
                val result = mutableListOf<View>()
                val visualAtts = attachments.filter { AttachmentMediaPreview.isVisualMedia(it) }
                val fileAtts = attachments.filterNot { AttachmentMediaPreview.isVisualMedia(it) }

                if (visualAtts.isNotEmpty()) {
                    val isSingle = visualAtts.size == 1
                    val cardW = if (isSingle) minOf(dp(196f), maxContainerWidthPx) else dp(116f)
                    val cardH = if (isSingle) dp(142f) else dp(116f)
                    val mediaRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = (if (alignEnd) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
                    }
                    visualAtts.forEachIndexed { idx, att ->
                        val card = FrameLayout(context).apply {
                            background = roundedBg(p.bgElevated, dpF(14f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                            applySoftShadow(this, 1.5f)
                            setOnClickListener {
                                AttachmentMediaPreview.showFullScreenViewer(context, visualAtts, idx)
                            }
                            attachBubbleLongPress(this, item, conv)
                        }
                        val thumb = ImageView(context).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            clipToOutline = true
                            outlineProvider = object : ViewOutlineProvider() {
                                override fun getOutline(view: View, outline: Outline) {
                                    outline.setRoundRect(0, 0, view.width, view.height, dpF(14f))
                                }
                            }
                        }
                        card.addView(thumb, FrameLayout.LayoutParams(cardW, cardH))
                        if (AttachmentMediaPreview.isVideoAttachment(att)) {
                            val playCircle = FrameLayout(context).apply {
                                background = roundedBg(0x99000000.toInt(), dpF(17f))
                                addView(
                                    ImageView(context).apply {
                                        layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER).apply {
                                            marginStart = dp(1.5f)
                                        }
                                        setImageDrawable(AppIconDrawable(AppIcon.PLAY, 0xFFFFFFFF.toInt(), dpF(1.9f)))
                                    },
                                )
                            }
                            card.addView(playCircle, FrameLayout.LayoutParams(dp(34f), dp(34f), Gravity.CENTER))
                            val durPill = TextView(context).apply {
                                textSize = MiloTypography.BADGE
                                typeface = android.graphics.Typeface.MONOSPACE
                                fontFeatureSettings = "tnum"
                                setTextColor(0xFFFFFFFF.toInt())
                                setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
                                background = roundedBg(0xAE000000.toInt(), dpF(8f))
                                visibility = View.GONE
                            }
                            card.addView(
                                durPill,
                                FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                                    bottomMargin = dp(6f)
                                    marginEnd = dp(6f)
                                },
                            )
                            AttachmentMediaPreview.bindThumbnail(
                                thumb,
                                att,
                                cardW * 2,
                                cardH * 2,
                                onDurationLoaded = { dur ->
                                    durPill.text = dur
                                    durPill.visibility = View.VISIBLE
                                },
                            )
                        } else {
                            AttachmentMediaPreview.bindThumbnail(thumb, att, cardW * 2, cardH * 2)
                        }
                        mediaRow.addView(
                            card,
                            LinearLayout.LayoutParams(cardW, cardH).apply {
                                if (idx > 0) marginStart = dp(6f)
                            },
                        )
                    }
                    if (isSingle) {
                        result.add(mediaRow)
                    } else {
                        result.add(
                            HorizontalScrollView(context).apply {
                                isHorizontalScrollBarEnabled = false
                                overScrollMode = View.OVER_SCROLL_NEVER
                                addView(mediaRow, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                            },
                        )
                    }
                }

                if (fileAtts.isNotEmpty()) {
                    val attRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = (if (alignEnd) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
                    }
                    val attScroll = HorizontalScrollView(context).apply {
                        isHorizontalScrollBarEnabled = false
                        overScrollMode = View.OVER_SCROLL_NEVER
                        addView(attRow, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    }
                    fileAtts.forEachIndexed { idx, att ->
                        val icon = attachmentIcon(att.kind)
                        val pill = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = roundedBg(
                                fillColor = p.bgSurface,
                                radiusPx = dpF(14f),
                                strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                                strokeColor = p.borderStrong,
                            )
                            setPadding(dp(10f), dp(6f), dp(11f), dp(6f))
                            setOnClickListener {
                                AttachmentMediaPreview.openOrPreviewAttachment(context, att, visualAtts)
                            }
                            attachBubbleLongPress(this, item, conv)
                        }
                        pill.addView(
                            ImageView(context).apply {
                                layoutParams = LinearLayout.LayoutParams(dp(13.5f), dp(13.5f)).apply { marginEnd = dp(5f) }
                                setImageDrawable(AppIconDrawable(icon, p.textSecondary, dpF(1.8f)))
                            },
                        )
                        val fileCol = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                        }
                        fileCol.addView(
                            TextView(context).apply {
                                text = att.name
                                textSize = 12.5f
                                typeface = fontMedium
                                setTextColor(p.textPrimary)
                                maxLines = 1
                                maxWidth = dp(170f)
                                ellipsize = TextUtils.TruncateAt.MIDDLE
                                isLongClickable = false
                            },
                        )
                        val meta = listOfNotNull(att.inferredExtension(), att.formattedSizeLabel()).joinToString(" · ")
                        if (meta.isNotBlank()) {
                            fileCol.addView(
                                TextView(context).apply {
                                    text = meta
                                    textSize = MiloTypography.BADGE
                                    typeface = fontRegular
                                    setTextColor(p.textMuted)
                                    maxLines = 1
                                    isLongClickable = false
                                },
                            )
                        }
                        pill.addView(fileCol)
                        attRow.addView(
                            pill,
                            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                if (idx > 0) marginStart = dp(6f)
                            },
                        )
                    }
                    result.add(attScroll)
                }
                return result
            }

            fun bind(item: BotChatBubble, conv: BotConversation?, displayText: String = item.text) {
                bindContent(item, conv, displayText)
                applySelectionDecor(item)
            }

            fun bindMetaPayload(item: BotChatBubble, conv: BotConversation?) {
                boundBubbleItem = item
                if (item.isFromUser) {
                    val receiptTv = boundReceiptTv
                    if (receiptTv != null) {
                        val receiptText = when (item.deliveryStatus) {
                            BotDeliveryStatus.SENDING -> L("发送中…", "Sending…")
                            BotDeliveryStatus.SENT -> L("✓ 已送达", "✓ Delivered")
                            BotDeliveryStatus.READ, BotDeliveryStatus.REPLIED -> L("✓✓ 已读", "✓✓ Read")
                            else -> ""
                        }
                        if (receiptText.isNotEmpty()) {
                            receiptTv.text = receiptText
                            receiptTv.visibility = View.VISIBLE
                        } else {
                            receiptTv.visibility = View.GONE
                        }
                    }
                }
                val slot = boundReactionSlot
                if (slot != null && conv != null) {
                    val nextKeys = item.reactions.mapTo(HashSet()) { "${it.actorId}|${it.emoji}|${it.isFromUser}" }
                    val addedNew = nextKeys.any { it !in boundReactionKeys }
                    boundReactionKeys = nextKeys
                    populateReactionSlot(slot, item.reactions, conv.id, item.id, animatePop = addedNew)
                    return
                }
                bind(item, conv, item.text)
            }

            fun bindStreamPayload(item: BotChatBubble, conv: BotConversation?, displayText: String) {
                boundBubbleItem = item
                val presence = boundPresenceView
                if (presence != null) {
                    val trimmedThinking = item.thinkingText?.trim().orEmpty()
                    val visibleSteps = com.nexusai.app.ui.chat.filterDisplayProcessSteps(item.processSteps)
                    val hasTrace = trimmedThinking.isNotEmpty() || visibleSteps.isNotEmpty()
                    val traceBox = boundPresenceTraceBox
                    val needsRebuild = displayText.isNotBlank() ||
                        item.attachments.isNotEmpty() ||
                        boundPresenceExpanded != item.isProcessExpanded ||
                        (item.isProcessExpanded && hasTrace && conv != null && traceBox == null) ||
                        (!hasTrace && traceBox != null)
                    if (needsRebuild) {
                        bind(item, conv, displayText)
                        return
                    }
                    presence.bind(
                        createdAtMs = item.createdAtMs,
                        activityLabel = item.activityLabel,
                        thinkingText = trimmedThinking,
                        processStepsCount = visibleSteps.size,
                        canExpandTrace = (hasTrace || item.isProcessExpanded) && conv != null,
                        maxWidthPx = boundMaxContentW,
                        isExpanded = item.isProcessExpanded,
                    ) {
                        if (conv != null) AppStore.toggleProcessExpanded(conv.id, item.id)
                    }
                    if (traceBox != null && conv != null) {
                        traceBox.bind(item, trimmedThinking, conv.id)
                    }
                    return
                }
                if (!boundIsStreamingBubble ||
                    boundBubbleId != item.id ||
                    boundConvId != conv?.id ||
                    boundBubbleCol == null ||
                    boundAttachmentCount != item.attachments.size ||
                    isMultiSelectMode
                ) {
                    bind(item, conv, displayText)
                    return
                }
                val p = AppStore.palette
                val stabilizedDisplay = StreamingMarkdownStabilizer.stabilize(displayText)
                val blocks = ChatMarkdownRenderer.tokenizeBlocks(stabilizedDisplay)
                val needsCardWidth = item.approvalCard != null ||
                    item.questionCard != null ||
                    item.takeoverCard != null ||
                    item.runDiffCard != null ||
                    item.attachments.isNotEmpty() ||
                    item.isProcessExpanded ||
                    blocks.size > 1 ||
                    blocks.any { it !is MdBlock.ParagraphBlock }

                if (!needsCardWidth && boundSingleTv != null && boundMdCol == null) {
                    val paraText = (blocks.firstOrNull() as? MdBlock.ParagraphBlock)?.text ?: stabilizedDisplay
                    val fontScale = AppStore.chatFontScale.scaleFactor
                    boundSingleTv!!.apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, MiloTypography.CHAT_BODY * fontScale)
                        setTextColor(p.textPrimary)
                        ChatMarkdownRenderer.bindStreamingInlineText(
                            tv = this,
                            text = paraText,
                            highlightQuery = null,
                            textColor = p.textPrimary,
                            scaleFactor = fontScale,
                            isStreaming = true,
                        )
                        ChatMarkdownRenderer.attachLinkTapSupport(this)
                    }
                    return
                }

                val existingMdCol = boundMdCol
                if (existingMdCol != null) {
                    ChatMarkdownRenderer.renderInto(
                        container = existingMdCol,
                        text = stabilizedDisplay,
                        selectableText = false,
                        streamingTailFade = true,
                        pretokenizedBlocks = blocks,
                        onCopyCode = { code ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("code", code))
                            MiloToast.show(context, L("已复制代码", "Code copied"))
                        },
                    )
                    disableChangedMdChildrenLongClick(existingMdCol)
                    return
                }

                val col = boundBubbleCol ?: return
                val oldSingle = boundSingleTv
                val insertIdx = if (oldSingle != null) col.indexOfChild(oldSingle) else -1
                val mdContainer = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                }
                ChatMarkdownRenderer.renderInto(
                    container = mdContainer,
                    text = stabilizedDisplay,
                    selectableText = false,
                    streamingTailFade = true,
                    pretokenizedBlocks = blocks,
                    onCopyCode = { code ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("code", code))
                        MiloToast.show(context, L("已复制代码", "Code copied"))
                    },
                )
                lastDisabledMdTags = emptyArray()
                disableChangedMdChildrenLongClick(mdContainer)
                if (insertIdx >= 0) {
                    col.removeViewAt(insertIdx)
                    col.addView(
                        mdContainer,
                        insertIdx,
                        LinearLayout.LayoutParams(boundMaxContentW, LinearLayout.LayoutParams.WRAP_CONTENT),
                    )
                } else {
                    col.addView(
                        mdContainer,
                        LinearLayout.LayoutParams(boundMaxContentW, LinearLayout.LayoutParams.WRAP_CONTENT),
                    )
                }
                boundSingleTv = null
                boundMdCol = mdContainer
            }

            /** 多选: leading check mark, whole-row tap toggles, and children stop receiving touches. */
            private fun applySelectionDecor(item: BotChatBubble) {
                val selectable = isMultiSelectMode && !item.isContextResetMarker
                root.interceptAllTouches = selectable
                if (!selectable) {
                    root.setOnClickListener(null)
                    root.isClickable = false
                    return
                }
                val p = AppStore.palette
                val checked = item.id in selectedBubbleIds
                val mark = FrameLayout(context).apply {
                    background = if (checked) {
                        roundedBg(p.accent, dpF(11f))
                    } else {
                        roundedBg(Color.TRANSPARENT, dpF(11f), dp(1.3f).coerceAtLeast(1), p.borderStrong)
                    }
                    if (checked) {
                        addView(
                            ImageView(context).apply {
                                setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.onAccent, dpF(2.2f)))
                            },
                            LayoutParams(dp(12f), dp(12f), Gravity.CENTER),
                        )
                    }
                }
                root.addView(
                    mark,
                    0,
                    LinearLayout.LayoutParams(dp(22f), dp(22f)).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        marginStart = dp(2f)
                        marginEnd = dp(10f)
                    },
                )
                if (item.isFromUser) {
                    root.addView(View(context), 1, LinearLayout.LayoutParams(0, 1, 1f))
                }
                root.contentDescription = if (checked) L("已选中，点按取消", "Selected, tap to deselect") else L("未选中，点按选择", "Not selected, tap to select")
                root.setOnClickListener {
                    toggleBubbleSelection(item.id)
                }
                root.isFocusable = false
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    root.defaultFocusHighlightEnabled = false
                }
            }

            private fun buildForwardRecordCard(record: BotForwardRecord, maxWidthPx: Int, item: BotChatBubble, conv: BotConversation?): View {
                val p = AppStore.palette
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(13f), dp(11f), dp(13f), dp(9f))
                    background = roundedBg(p.bgSurface, dpF(16f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                    applySoftShadow(this, 1.5f)
                    layoutParams = LinearLayout.LayoutParams(minOf(maxWidthPx, dp(256f)), LayoutParams.WRAP_CONTENT)
                    setOnClickListener {
                        BotSheets.showForwardRecordSheet(context, record)
                    }
                }
                card.addView(
                    TextView(context).apply {
                        text = MiloL10n.localize(record.title)
                        textSize = 14f
                        typeface = fontSemibold
                        setTextColor(p.textPrimary)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
                record.lines.take(4).forEachIndexed { idx, line ->
                    card.addView(
                        TextView(context).apply {
                            text = line
                            textSize = 12f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = if (idx == 0) dp(6f) else dp(2f)
                        },
                    )
                }
                card.addView(
                    makeDivider(context, p.border),
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(0.5f).coerceAtLeast(1)).apply {
                        topMargin = dp(9f)
                        bottomMargin = dp(6f)
                    },
                )
                card.addView(
                    TextView(context).apply {
                        text = L("聊天记录 · ${record.lines.size} 条", "Chat History · ${record.lines.size} messages")
                        textSize = 11f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                )
                attachBubbleLongPress(card, item, conv)
                return card
            }

            private fun bindContent(item: BotChatBubble, conv: BotConversation?, displayText: String = item.text) {
                val p = AppStore.palette
                flashAnimator?.cancel()
                flashAnimator = null
                boundBubbleId = null
                boundConvId = null
                boundBubbleItem = item
                boundMaxContentW = 0
                boundBubbleCol = null
                boundSingleTv = null
                boundMdCol = null
                boundPresenceView?.stopTick()
                boundPresenceView = null
                boundPresenceTraceBox = null
                boundPresenceExpanded = false
                boundIsStreamingBubble = false
                boundAttachmentCount = item.attachments.size
                boundReactionSlot?.animate()?.cancel()
                boundReactionSlot = null
                boundReceiptTv = null
                boundReactionKeys = emptySet()
                root.background = null
                root.removeAllViews()

                if (item.isContextResetMarker) {
                    root.gravity = Gravity.CENTER
                    root.addView(
                        TextView(context).apply {
                            text = MiloL10n.localize(item.text)
                            textSize = 11f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
                            background = roundedBg(p.bgElevated, dpF(10f))
                        },
                    )
                    return
                }

                val screenW = context.resources.displayMetrics.widthPixels
                val rawListW = recyclerView.width.takeIf { it > dp(200f) } ?: screenW
                val multiSelectReserve = if (isMultiSelectMode && !item.isContextResetMarker) dp(36f) else 0
                val innerListW = (rawListW - recyclerView.paddingLeft - recyclerView.paddingRight - multiSelectReserve)
                    .coerceAtLeast(dp(180f))

                if (item.isFromUser) {
                    val maxUserOuterW = (innerListW * 0.88f).toInt().coerceAtLeast(dp(140f))
                    val maxUserContentW = (maxUserOuterW - dp(28f)).coerceAtLeast(dp(112f))
                    val record = item.forwardRecord
                    if (record != null) {
                        root.gravity = Gravity.END or Gravity.TOP
                        root.addView(buildForwardRecordCard(record, maxUserOuterW, item, conv))
                        return
                    }
                    val userCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.END
                        clipChildren = false
                        clipToPadding = false
                    }
                    val hasTextOrBubbleExtras = item.text.isNotBlank() ||
                        item.attachments.isEmpty() ||
                        item.replyQuote != null ||
                        !item.miniProgramTag.isNullOrEmpty() ||
                        item.deliveryStatus == BotDeliveryStatus.QUEUED
                    if (item.attachments.isNotEmpty()) {
                        val attViews = buildAttachmentStripViews(
                            attachments = item.attachments,
                            item = item,
                            conv = conv,
                            alignEnd = true,
                            maxContainerWidthPx = maxUserOuterW,
                        )
                        attViews.forEachIndexed { idx, v ->
                            userCol.addView(
                                v,
                                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                    if (idx < attViews.lastIndex || hasTextOrBubbleExtras) {
                                        bottomMargin = dp(6f)
                                    }
                                },
                            )
                        }
                    }
                    if (hasTextOrBubbleExtras) {
                        val onDarkUserBubble = computeBubbleRelativeLuminance(p.wechatBubbleOut) <= 0.42
                        val bubbleCol = MaxWidthLinearLayout(context, maxUserOuterW).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
                            background = if (bubbleNeedsContrastOutline(p.wechatBubbleOut, p.bgChat)) {
                                roundedBg(
                                    fillColor = p.wechatBubbleOut,
                                    radiusPx = dpF(18f),
                                    strokeWidthPx = dp(0.8f).coerceAtLeast(1),
                                    strokeColor = p.borderStrong,
                                )
                            } else {
                                roundedBg(fillColor = p.wechatBubbleOut, radiusPx = dpF(18f))
                            }
                            applySoftShadow(this, 1f)
                        }
                        val cleanUserDisplayText = com.nexusai.app.model.stripMiloRefContext(item.text)
                        if (item.replyQuote != null) {
                            bubbleCol.addView(
                                buildReplyQuoteCard(item.replyQuote, onDarkBubble = onDarkUserBubble),
                                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                    if (cleanUserDisplayText.isNotBlank() || !item.miniProgramTag.isNullOrEmpty() || item.deliveryStatus == BotDeliveryStatus.QUEUED) {
                                        bottomMargin = dp(6f)
                                    }
                                },
                            )
                        }
                        if (cleanUserDisplayText.isNotBlank() || item.attachments.isEmpty()) {
                            bubbleCol.addView(
                                TextView(context).apply {
                                    text = ChatMarkdownRenderer.formatUserText(context, cleanUserDisplayText, null, p.wechatBubbleOutText)
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.8f * AppStore.chatFontScale.scaleFactor)
                                    setTextColor(p.wechatBubbleOutText)
                                    applyReadableBodyStyle()
                                    setLineSpacing(dpF(5.2f), 1f)
                                    maxWidth = maxUserContentW
                                    isLongClickable = false
                                    ChatMarkdownRenderer.attachLinkTapSupport(this)
                                },
                            )
                        }
                        if (!item.miniProgramTag.isNullOrEmpty()) {
                            addMiniProgramChip(bubbleCol, item.miniProgramTag, onDarkBubble = onDarkUserBubble)
                        }
                        if (item.deliveryStatus == BotDeliveryStatus.QUEUED) {
                            bubbleCol.addView(
                                TextView(context).apply {
                                    text = L("已记下，处理完这步马上看", "Noted — I'll look right after this step")
                                    textSize = 11f
                                    typeface = fontRegular
                                    setTextColor(ColorUtils.setAlphaComponent(p.wechatBubbleOutText, 190))
                                    isLongClickable = false
                                },
                                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                                    gravity = Gravity.END
                                    if (item.text.isNotBlank()) topMargin = dp(4f)
                                },
                            )
                        }
                        attachBubbleLongPress(bubbleCol, item, conv)
                        val bubbleEntry: View = if (conv != null) {
                            wrapWithTopCornerReactions(bubbleCol, item.reactions, conv.id, item.id, topStart = true)
                        } else {
                            bubbleCol
                        }
                        userCol.addView(bubbleEntry, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    } else if (conv != null && userCol.childCount > 0) {
                        val lastIdx = userCol.childCount - 1
                        val lastChild = userCol.getChildAt(lastIdx)
                        val lastLp = lastChild.layoutParams
                        userCol.removeViewAt(lastIdx)
                        userCol.addView(
                            wrapWithTopCornerReactions(lastChild, item.reactions, conv.id, item.id, topStart = true),
                            lastLp,
                        )
                    }
                    val lastUserBubbleId = bubbles.lastOrNull { it.isFromUser && !it.isContextResetMarker }?.id
                    if (item.id == lastUserBubbleId &&
                        item.deliveryStatus != BotDeliveryStatus.QUEUED &&
                        item.deliveryStatus != BotDeliveryStatus.FAILED
                    ) {
                        val receiptText = when (item.deliveryStatus) {
                            BotDeliveryStatus.SENDING -> L("发送中…", "Sending…")
                            BotDeliveryStatus.SENT -> L("✓ 已送达", "✓ Delivered")
                            BotDeliveryStatus.READ, BotDeliveryStatus.REPLIED -> L("✓✓ 已读", "✓✓ Read")
                            else -> ""
                        }
                        if (receiptText.isNotEmpty()) {
                            val receiptTv = TextView(context).apply {
                                text = receiptText
                                textSize = 11f
                                typeface = fontRegular
                                setTextColor(p.textMuted)
                                isLongClickable = false
                            }
                            boundReceiptTv = receiptTv
                            userCol.addView(
                                receiptTv,
                                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                    gravity = Gravity.END
                                    topMargin = dp(3f)
                                    marginEnd = dp(4f)
                                },
                            )
                        }
                    }
                    root.clipChildren = false
                    root.clipToPadding = false
                    root.gravity = Gravity.END or Gravity.TOP
                    if (item.deliveryStatus == BotDeliveryStatus.FAILED && conv != null) {
                        root.addView(
                            buildFailedResendBadge(conv.id, item.id),
                            LinearLayout.LayoutParams(dp(22f), dp(22f)).apply {
                                gravity = Gravity.CENTER_VERTICAL
                                marginEnd = dp(8f)
                            },
                        )
                    }
                    root.addView(userCol, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    return
                }

                val isGroup = conv?.kind == BotConvKind.GROUP
                val speaker = item.speakerBotId?.let { AppStore.botById(it) } ?: conv?.let { AppStore.botById(it.botId) }
                val maxBotOuterW = (innerListW * 0.96f).toInt().coerceAtLeast(dp(180f))
                val maxBotContentW = (maxBotOuterW - dp(28f)).coerceAtLeast(dp(152f))
                val trimmedThinking = item.thinkingText?.trim().orEmpty()
                val visibleSteps = com.nexusai.app.ui.chat.filterDisplayProcessSteps(item.processSteps)
                val hasTrace = trimmedThinking.isNotEmpty() || visibleSteps.isNotEmpty()
                val isPresenceOnlyBubble = item.deliveryStatus == BotDeliveryStatus.REPLYING &&
                    displayText.isBlank() &&
                    item.approvalCard == null &&
                    item.questionCard == null &&
                    item.takeoverCard == null &&
                    item.runDiffCard == null &&
                    item.forwardRecord == null &&
                    item.attachments.isEmpty()

                if (isPresenceOnlyBubble) {
                    val presenceCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.START
                    }
                    val presenceView = BotLivePresenceView(context).apply {
                        bind(
                            createdAtMs = item.createdAtMs,
                            activityLabel = item.activityLabel,
                            thinkingText = trimmedThinking,
                            processStepsCount = visibleSteps.size,
                            canExpandTrace = (hasTrace || item.isProcessExpanded) && conv != null,
                            maxWidthPx = maxBotOuterW,
                            isExpanded = item.isProcessExpanded,
                        ) {
                            if (conv != null) AppStore.toggleProcessExpanded(conv.id, item.id)
                        }
                    }
                    presenceCol.addView(presenceView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    var presenceTraceBox: ExpandedBotTraceBoxView? = null
                    if (item.isProcessExpanded && hasTrace && conv != null) {
                        val stepBox = buildExpandedBotTraceBox(item, trimmedThinking, conv.id)
                        presenceTraceBox = stepBox
                        presenceCol.addView(
                            stepBox,
                            LinearLayout.LayoutParams(maxBotContentW, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                                topMargin = dp(6f)
                            },
                        )
                    }
                    boundBubbleId = item.id
                    boundConvId = conv?.id
                    boundBubbleItem = item
                    boundMaxContentW = maxBotOuterW
                    boundPresenceView = presenceView
                    boundPresenceTraceBox = presenceTraceBox
                    boundPresenceExpanded = item.isProcessExpanded
                    boundIsStreamingBubble = true
                    val speakerEmoji = resolveBotPresenceEmoji(
                        runState = BotRunState.RUNNING,
                        liveStatusText = null,
                        activityLabel = item.activityLabel,
                        hasThinking = trimmedThinking.isNotEmpty(),
                        hasStreamingText = false,
                        hasProcessSteps = visibleSteps.isNotEmpty(),
                    )
                    attachBotRowContainer(presenceCol, isGroup, speaker, speakerLiveEmoji = speakerEmoji)
                    return
                }

                val bubbleCol = MaxWidthLinearLayout(context, maxBotOuterW).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
                    background = roundedBg(
                        fillColor = p.botBubbleIn,
                        radiusPx = dpF(18f),
                    )
                }

                if (item.replyQuote != null) {
                    bubbleCol.addView(
                        buildReplyQuoteCard(item.replyQuote, onDarkBubble = false),
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(7f)
                        },
                    )
                }

                val proactiveBadgeLabel = localizedProactiveKindBadge(item.proactiveKind)
                if (proactiveBadgeLabel != null) {
                    val badgeRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8f), dp(3f), dp(9f), dp(3f))
                        background = roundedBg(p.accentSoft, dpF(999f))
                    }
                    badgeRow.addView(
                        ImageView(context).apply {
                            setImageDrawable(AppIconDrawable(AppIcon.SPARKLE, p.accent, dpF(1.6f)))
                            contentDescription = proactiveBadgeLabel
                        },
                        LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginEnd = dp(4f) },
                    )
                    badgeRow.addView(
                        TextView(context).apply {
                            text = proactiveBadgeLabel
                            textSize = 11.5f
                            typeface = fontMedium
                            setTextColor(p.accent)
                        },
                    )
                    bubbleCol.addView(
                        badgeRow,
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(7f)
                        },
                    )
                }

                if (item.attachments.isNotEmpty()) {
                    buildAttachmentStripViews(
                        attachments = item.attachments,
                        item = item,
                        conv = conv,
                        alignEnd = false,
                        maxContainerWidthPx = maxBotContentW,
                    ).forEach { v ->
                        bubbleCol.addView(
                            v,
                            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = dp(8f)
                            },
                        )
                    }
                }

                // Minimal collapsed L1 trace line (thinking + steps, no box when collapsed)
                if (hasTrace && conv != null) {
                    if (!item.isProcessExpanded) {
                        val durSuffix = visibleSteps.lastOrNull()?.durationLabel?.takeIf { it.isNotBlank() }?.let { " · ${MiloL10n.localize(it)}" }.orEmpty()
                        val traceTitle = when {
                            visibleSteps.isNotEmpty() && trimmedThinking.isNotEmpty() ->
                                L(
                                    "已思考并执行 ${visibleSteps.size} 步$durSuffix ▾",
                                    "Thought & ran ${visibleSteps.size} steps$durSuffix ▾",
                                )
                            visibleSteps.isNotEmpty() ->
                                L(
                                    "已执行 ${visibleSteps.size} 步$durSuffix ▾",
                                    "Ran ${visibleSteps.size} steps$durSuffix ▾",
                                )
                            else -> L("已思考过程 ▾", "Thought process ▾")
                        }
                        bubbleCol.addView(
                            TextView(context).apply {
                                text = traceTitle
                                textSize = 11.5f
                                typeface = fontMedium
                                setTextColor(p.textMuted)
                                setPadding(0, 0, 0, dp(6f))
                                contentDescription = L("$traceTitle，点按展开", "$traceTitle, tap to expand")
                                setOnClickListener {
                                    AppStore.toggleProcessExpanded(conv.id, item.id)
                                }
                            },
                        )
                    } else {
                        val stepBox = buildExpandedBotTraceBox(item, trimmedThinking, conv.id)
                        bubbleCol.addView(
                            stepBox,
                            LinearLayout.LayoutParams(maxBotContentW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) },
                        )
                    }
                }

                // Markdown body: single plain/inline paragraph shrink-wraps naturally; multi-block/cards use exact content width
                val isReplyingBubble = item.deliveryStatus == BotDeliveryStatus.REPLYING
                val effectiveBotText = if (isReplyingBubble) StreamingMarkdownStabilizer.stabilize(displayText) else displayText
                val blocks = ChatMarkdownRenderer.tokenizeBlocks(effectiveBotText)
                val needsCardWidth = item.approvalCard != null ||
                    item.questionCard != null ||
                    item.takeoverCard != null ||
                    item.runDiffCard != null ||
                    item.isProcessExpanded ||
                    blocks.size > 1 ||
                    blocks.any { it !is MdBlock.ParagraphBlock }

                if (!needsCardWidth) {
                    val paraText = (blocks.firstOrNull() as? MdBlock.ParagraphBlock)?.text ?: effectiveBotText
                    val fontScale = AppStore.chatFontScale.scaleFactor
                    val singleTv = SelectableProseTextView(context).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, MiloTypography.CHAT_BODY * fontScale)
                        typeface = fontRegular
                        applyReadableBodyStyle()
                        setTextColor(p.textPrimary)
                        setLineSpacing(dpF(6.2f), 1f)
                        maxWidth = maxBotContentW
                        ChatMarkdownRenderer.bindStreamingInlineText(
                            tv = this,
                            text = paraText,
                            highlightQuery = null,
                            textColor = p.textPrimary,
                            scaleFactor = fontScale,
                            isStreaming = isReplyingBubble,
                        )
                        ChatMarkdownRenderer.attachLinkTapSupport(this)
                    }
                    bubbleCol.addView(
                        singleTv,
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
                    )
                    if (isReplyingBubble) {
                        boundSingleTv = singleTv
                    }
                } else {
                    val mdContainer = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                    }
                    ChatMarkdownRenderer.renderInto(
                        container = mdContainer,
                        text = effectiveBotText,
                        selectableText = false,
                        streamingTailFade = isReplyingBubble,
                        pretokenizedBlocks = blocks,
                        onCopyCode = { code ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("code", code))
                            MiloToast.show(context, L("已复制代码", "Code copied"))
                        },
                    )
                    lastDisabledMdTags = emptyArray()
                    bubbleCol.addView(
                        mdContainer,
                        LinearLayout.LayoutParams(maxBotContentW, LinearLayout.LayoutParams.WRAP_CONTENT),
                    )
                    if (item.deliveryStatus == BotDeliveryStatus.REPLYING) {
                        boundMdCol = mdContainer
                    }
                }

                // Run Diff Card (monochrome hairline)
                if (item.runDiffCard != null && conv != null) {
                    val diff = item.runDiffCard
                    val diffChip = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                        background = roundedBg(p.bgElevated, dpF(11f), dp(0.5f).coerceAtLeast(1), p.border)
                        setOnClickListener {
                            BotSheets.showRunDiffSheet(context, diff) { quote ->
                                isVoiceHoldMode = false
                                syncVoiceModeUi()
                                inputField.setText(quote)
                                inputField.setSelection(quote.length)
                                inputField.requestFocus()
                            }
                        }
                    }
                    diffChip.addView(
                        ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f)).apply { marginEnd = dp(6f) }
                            setImageDrawable(AppIconDrawable(AppIcon.CODE, p.textSecondary, dpF(1.85f)))
                        },
                    )
                    diffChip.addView(
                        TextView(context).apply {
                            text = "${MiloL10n.localize(diff.summary)} ▸"
                            textSize = 11.5f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                        },
                    )
                    bubbleCol.addView(diffChip, LinearLayout.LayoutParams(maxBotContentW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
                }

                // Restrained Monochrome Hairline Approval Pause Card
                if (item.approvalCard != null && conv != null) {
                    val ap = item.approvalCard
                    val apBox = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(11f), dp(10f), dp(11f), dp(10f))
                        background = roundedBg(p.bgElevated, dpF(12f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                    }
                    val apHeader = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    apHeader.addView(
                        View(context).apply { background = roundedBg(p.warning, dpF(3f)) },
                        LinearLayout.LayoutParams(dp(6f), dp(6f)).apply { marginEnd = dp(6f) },
                    )
                    apHeader.addView(
                        TextView(context).apply {
                            text = "${MiloL10n.localize(ap.riskLabel)} · ${ap.hostName}"
                            textSize = 11f
                            typeface = fontMedium
                            setTextColor(p.textSecondary)
                        },
                    )
                    apBox.addView(apHeader)
                    apBox.addView(
                        TextView(context).apply {
                            text = MiloL10n.localize(ap.title)
                            textSize = 13f
                            typeface = fontSemibold
                            setTextColor(p.textPrimary)
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3f) },
                    )
                    apBox.addView(
                        TextView(context).apply {
                            text = ap.commandPreview
                            textSize = 11f
                            typeface = Typeface.MONOSPACE
                            setTextColor(p.codeText)
                            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                            background = roundedBg(p.codeBg, dpF(8f))
                        },
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
                    )
                    if (ap.decision == ApprovalDecision.PENDING) {
                        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                        btnRow.addView(
                            TextView(context).apply {
                                text = L("批准执行", "Approve")
                                textSize = 12f
                                typeface = fontMedium
                                gravity = Gravity.CENTER
                                setTextColor(p.bgSurface)
                                setPadding(dp(12f), dp(7.5f), dp(12f), dp(7.5f))
                                background = roundedBg(p.textPrimary, dpF(10f))
                                setOnClickListener {
                                    AppStore.resolveBotApproval(conv.id, item.id, approve = true)
                                }
                            },
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
                        )
                        btnRow.addView(
                            TextView(context).apply {
                                text = L("驳回", "Deny")
                                textSize = 12f
                                typeface = fontMedium
                                gravity = Gravity.CENTER
                                setTextColor(p.danger)
                                setPadding(dp(12f), dp(7.5f), dp(12f), dp(7.5f))
                                background = roundedBg(p.bgSurface, dpF(10f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                                setOnClickListener {
                                    AppStore.resolveBotApproval(conv.id, item.id, approve = false)
                                }
                            },
                            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                        )
                        apBox.addView(btnRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
                    } else {
                        apBox.addView(
                            TextView(context).apply {
                                text = if (ap.decision == ApprovalDecision.APPROVED) {
                                    L("✓ 已批准并在宿主机执行", "✓ Approved & running on host")
                                } else {
                                    L("✕ 已驳回执行", "✕ Execution denied")
                                }
                                textSize = 11.5f
                                typeface = fontMedium
                                setTextColor(if (ap.decision == ApprovalDecision.APPROVED) p.accent else p.danger)
                            },
                            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
                        )
                    }
                    bubbleCol.addView(apBox, LinearLayout.LayoutParams(maxBotContentW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
                }

                // Restrained Hairline Question Card
                if (item.questionCard != null && conv != null) {
                    val qc = item.questionCard
                    val qBox = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(11f), dp(10f), dp(11f), dp(10f))
                        background = roundedBg(p.bgElevated, dpF(12f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                    }
                    val qHeader = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    qHeader.addView(
                        View(context).apply { background = roundedBg(p.accent, dpF(3f)) },
                        LinearLayout.LayoutParams(dp(6f), dp(6f)).apply { marginEnd = dp(6f) },
                    )
                    qHeader.addView(
                        TextView(context).apply {
                            text = qc.question
                            textSize = 12.5f
                            typeface = fontMedium
                            setTextColor(p.textPrimary)
                        },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    qBox.addView(qHeader, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7f) })
                    qc.options.forEach { opt ->
                        val chosen = qc.selectedOption == opt
                        qBox.addView(
                            TextView(context).apply {
                                text = if (chosen) "✓ $opt" else opt
                                textSize = 12f
                                typeface = if (chosen) fontSemibold else fontRegular
                                setTextColor(if (chosen) p.accent else p.textPrimary)
                                setPadding(dp(10f), dp(7.5f), dp(10f), dp(7.5f))
                                background = roundedBg(
                                    if (chosen) p.accentSoft else p.bgSurface,
                                    dpF(9f),
                                    dp(0.5f).coerceAtLeast(1),
                                    if (chosen) p.accent else p.border,
                                )
                                setOnClickListener {
                                    if (qc.selectedOption == null) {
                                        AppStore.answerBotQuestion(conv.id, item.id, opt)
                                    }
                                }
                            },
                            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(5f) },
                        )
                    }
                    bubbleCol.addView(qBox, LinearLayout.LayoutParams(maxBotContentW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
                }

                // Live Portrait Browser Takeover Card (Muse-grade) or Restrained Hairline Takeover Card
                if (item.takeoverCard != null && conv != null) {
                    val tk = item.takeoverCard
                    if (tk.isBrowserTakeover) {
                        val itemIdx = bubbles.indexOfFirst { it.id == item.id }
                        val latestBrowserId = bubbles.lastOrNull {
                            it.takeoverCard?.isBrowserTakeover == true && it.takeoverCard?.isResolved == false
                        }?.id
                        val lastNonMarker = bubbles.indexOfLast { !it.isContextResetMarker }
                        val liveCard = InlineBrowserTakeoverCardView(
                            context = context,
                            convId = conv.id,
                            bubbleId = item.id,
                            bubbleCreatedAtMs = item.createdAtMs,
                            isLatestBrowserCard = item.id == latestBrowserId,
                            hasNewerMessagesAfter = itemIdx >= 0 && itemIdx < lastNonMarker,
                            card = tk,
                            botName = AppStore.conversationDisplayName(conv).ifBlank { "Milo" },
                            onResolve = { AppStore.resolveBotTakeover(conv.id, item.id) },
                            onDismiss = { AppStore.dismissBotTakeover(conv.id, item.id) },
                        )
                        bubbleCol.addView(
                            liveCard,
                            LinearLayout.LayoutParams(maxBotContentW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) },
                        )
                    } else {
                        val tkBox = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(11f), dp(10f), dp(11f), dp(10f))
                            background = roundedBg(p.bgElevated, dpF(12f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                        }
                        val tkHeader = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        tkHeader.addView(
                            View(context).apply { background = roundedBg(p.danger, dpF(3f)) },
                            LinearLayout.LayoutParams(dp(6f), dp(6f)).apply { marginEnd = dp(6f) },
                        )
                        tkHeader.addView(
                            TextView(context).apply {
                                text = "${MiloL10n.localize(tk.title)} · ${tk.hostName}"
                                textSize = 12.5f
                                typeface = fontSemibold
                                setTextColor(p.textPrimary)
                            },
                        )
                        tkBox.addView(tkHeader)
                        tkBox.addView(
                            TextView(context).apply {
                                text = MiloL10n.localize(tk.detail)
                                textSize = 11.5f
                                typeface = fontRegular
                                setTextColor(p.textSecondary)
                            },
                            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
                        )
                        if (!tk.isResolved) {
                            tkBox.addView(
                                TextView(context).apply {
                                    text = L("我已接管并完成确认 · 交还 Bot 继续", "Completed takeover · Hand back to Bot")
                                    textSize = 12f
                                    typeface = fontMedium
                                    gravity = Gravity.CENTER
                                    setTextColor(p.bgSurface)
                                    setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                                    background = roundedBg(p.textPrimary, dpF(10f))
                                    setOnClickListener {
                                        AppStore.resolveBotTakeover(conv.id, item.id)
                                    }
                                },
                                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) },
                            )
                        } else {
                            tkBox.addView(
                                TextView(context).apply {
                                    text = L("✓ 已完成人工接管并恢复运行", "✓ Takeover completed & resumed")
                                    textSize = 11.5f
                                    typeface = fontMedium
                                    setTextColor(p.accent)
                                },
                                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
                            )
                        }
                        bubbleCol.addView(tkBox, LinearLayout.LayoutParams(maxBotContentW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
                    }
                }

                if (!item.miniProgramTag.isNullOrEmpty()) {
                    addMiniProgramChip(bubbleCol, item.miniProgramTag)
                }

                if (item.deliveryStatus == BotDeliveryStatus.REPLYING && displayText.isNotBlank()) {
                    val typingFooter = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    typingFooter.addView(
                        BotTypingDotsView(context, dotDiameterDp = 4.6f).apply { tintColor = p.textMuted },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) },
                    )
                    typingFooter.addView(
                        TextView(context).apply {
                            text = L("正在输入…", "Typing…")
                            textSize = 11f
                            typeface = fontRegular
                            setTextColor(p.textMuted)
                            isLongClickable = false
                        },
                    )
                    bubbleCol.addView(
                        typingFooter,
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(6f)
                        },
                    )
                }

                if (conv != null &&
                    (item.deliveryStatus == BotDeliveryStatus.INTERRUPTED || item.deliveryStatus == BotDeliveryStatus.FAILED)
                ) {
                    bubbleCol.addView(
                        buildRetryFooter(conv.id, item),
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(8f)
                        },
                    )
                }

                disableChildTextLongClick(bubbleCol)
                attachBubbleLongPress(bubbleCol, item, conv)

                if (item.deliveryStatus == BotDeliveryStatus.REPLYING) {
                    boundBubbleId = item.id
                    boundConvId = conv?.id
                    boundBubbleItem = item
                    boundMaxContentW = maxBotContentW
                    boundBubbleCol = bubbleCol
                    boundIsStreamingBubble = true
                }

                val botContentContainer: View = if (conv != null) {
                    wrapWithTopCornerReactions(bubbleCol, item.reactions, conv.id, item.id, topStart = false)
                } else {
                    bubbleCol
                }
                val speakerEmoji = if (item.deliveryStatus == BotDeliveryStatus.REPLYING) {
                    resolveBotPresenceEmoji(
                        runState = BotRunState.RUNNING,
                        liveStatusText = null,
                        activityLabel = item.activityLabel,
                        hasThinking = trimmedThinking.isNotEmpty(),
                        hasStreamingText = displayText.isNotBlank(),
                        hasProcessSteps = visibleSteps.isNotEmpty(),
                    )
                } else {
                    null
                }
                attachBotRowContainer(botContentContainer, isGroup, speaker, speakerLiveEmoji = speakerEmoji)
            }

            private fun attachBotRowContainer(
                contentView: View,
                isGroup: Boolean,
                speaker: BotContact?,
                speakerLiveEmoji: String? = null,
            ) {
                val p = AppStore.palette
                root.clipChildren = false
                root.clipToPadding = false
                root.gravity = Gravity.START or Gravity.TOP
                if (isGroup) {
                    val botWrap = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.START
                        clipChildren = false
                        clipToPadding = false
                    }
                    val speakerRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(2f), 0, dp(4f), 0)
                        if (speaker != null) {
                            setOnClickListener {
                                collapseIme()
                                onOpenProfile(speaker.id)
                            }
                        }
                    }
                    if (speaker != null) {
                        speakerRow.addView(
                            ImageView(context).apply {
                                scaleType = ImageView.ScaleType.FIT_XY
                                setImageDrawable(BotAvatarDrawable(speaker.avatarStyle, speaker.avatarColor))
                            },
                            LinearLayout.LayoutParams(dp(20f), dp(20f)).apply { marginEnd = dp(6f) },
                        )
                    }
                    speakerRow.addView(
                        TextView(context).apply {
                            text = speaker?.name ?: L("联系人", "Contact")
                            textSize = 13f
                            typeface = fontMedium
                            setTextColor(p.textSecondary)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                    )
                    if (!speakerLiveEmoji.isNullOrBlank()) {
                        speakerRow.addView(
                            TextView(context).apply {
                                text = speakerLiveEmoji
                                textSize = 13f
                                includeFontPadding = false
                            },
                            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                                marginStart = dp(4f)
                            },
                        )
                    }
                    botWrap.addView(
                        speakerRow,
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(5f)
                        },
                    )
                    botWrap.addView(contentView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                    root.addView(botWrap, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                } else {
                    root.addView(contentView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                }
            }

            private fun buildExpandedBotTraceBox(
                item: BotChatBubble,
                trimmedThinking: String,
                convId: String,
            ): ExpandedBotTraceBoxView = ExpandedBotTraceBoxView(context).apply {
                bind(item, trimmedThinking, convId)
            }

            /**
             * Wraps a bubble view with a zero-layout-shift Muse-style floating corner reaction slot.
             * The bubble keeps exact 0px margins whether reactions exist or not, preventing any
             * vertical jitter or scroll jump when 👀 / 👍 badges appear or vanish.
             */
            private fun wrapWithTopCornerReactions(
                bubbleView: View,
                reactions: List<BotBubbleReaction>,
                convId: String,
                bubbleId: String,
                topStart: Boolean,
            ): FrameLayout {
                val wrap = FrameLayout(context).apply {
                    clipChildren = false
                    clipToPadding = false
                }
                wrap.addView(
                    bubbleView,
                    FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
                )
                val slot = FrameLayout(context).apply {
                    clipChildren = false
                    clipToPadding = false
                    translationY = -dpF(10f)
                    translationX = if (topStart) -dpF(6f) else dpF(6f)
                    elevation = dpF(3f)
                }
                wrap.addView(
                    slot,
                    FrameLayout.LayoutParams(
                        LayoutParams.WRAP_CONTENT,
                        LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or (if (topStart) Gravity.START else Gravity.END),
                    ),
                )
                boundReactionSlot = slot
                boundReactionTopStart = topStart
                boundReactionKeys = reactions.mapTo(HashSet()) { "${it.actorId}|${it.emoji}|${it.isFromUser}" }
                populateReactionSlot(slot, reactions, convId, bubbleId, animatePop = false)
                return wrap
            }

            private fun populateReactionSlot(
                slot: FrameLayout,
                reactions: List<BotBubbleReaction>,
                convId: String,
                bubbleId: String,
                animatePop: Boolean,
            ) {
                slot.animate().cancel()
                slot.removeAllViews()
                if (reactions.isEmpty()) {
                    slot.visibility = View.GONE
                    return
                }
                val badge = buildReactionsCornerBadge(reactions, convId, bubbleId)
                slot.addView(badge, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                slot.visibility = View.VISIBLE
                if (animatePop && !isReduceMotionEnabled(context)) {
                    slot.scaleX = 0.35f
                    slot.scaleY = 0.35f
                    slot.alpha = 0f
                    slot.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(200L)
                        .setInterpolator(OvershootInterpolator(1.4f))
                        .start()
                } else {
                    slot.scaleX = 1f
                    slot.scaleY = 1f
                    slot.alpha = 1f
                }
            }

            private fun buildReactionsCornerBadge(
                reactions: List<BotBubbleReaction>,
                convId: String,
                bubbleId: String,
            ): LinearLayout {
                val p = AppStore.palette
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    elevation = dpF(3f)
                    clipChildren = false
                    clipToPadding = false
                }
                val order = LinkedHashMap<String, Pair<Int, Boolean>>()
                for (r in reactions) {
                    if (r.emoji.isEmpty()) continue
                    val prev = order[r.emoji]
                    if (prev == null) {
                        order[r.emoji] = 1 to r.isFromUser
                    } else {
                        order[r.emoji] = (prev.first + 1) to (prev.second || r.isFromUser)
                    }
                }
                var idx = 0
                order.forEach { (emoji, meta) ->
                    val (count, hasUser) = meta
                    val pill = TextView(context).apply {
                        text = if (count > 1) "$emoji $count" else emoji
                        textSize = 11.5f
                        typeface = if (hasUser) fontSemibold else fontMedium
                        setTextColor(if (hasUser) p.accent else p.textSecondary)
                        gravity = Gravity.CENTER
                        includeFontPadding = false
                        minWidth = dp(24f)
                        minHeight = dp(24f)
                        setPadding(dp(if (count > 1) 7f else 5f), dp(2f), dp(if (count > 1) 7f else 5f), dp(2f))
                        background = roundedBg(
                            fillColor = if (hasUser) p.accentSoft else p.bgSurface,
                            radiusPx = dpF(12f),
                            strokeWidthPx = dp(0.75f).coerceAtLeast(1),
                            strokeColor = if (hasUser) ColorUtils.setAlphaComponent(p.accent, 155) else p.borderStrong,
                        )
                        applySoftShadow(this, 3f)
                        contentDescription = L("表情回应 $emoji，点按切换", "Reaction $emoji, tap to toggle")
                        setOnClickListener {
                            if (!hasUser) {
                                if (emoji in setOf("👍", "❤️", "🔥")) {
                                    val reactAct = if (emoji == "❤️") BotAvatarAction.LOVE_SWOON else BotAvatarAction.GIGGLE_SHIVER
                                    triggerHeaderAvatarBurst(reactAct, 1.85f)
                                }
                            }
                            AppStore.toggleBotBubbleReaction(convId, bubbleId, emoji)
                        }
                    }
                    row.addView(
                        pill,
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            if (idx > 0) marginStart = dp(3f)
                        },
                    )
                    idx++
                }
                return row
            }

            private fun buildFailedResendBadge(convId: String, bubbleId: String): View {
                val p = AppStore.palette
                return TextView(context).apply {
                    text = "!"
                    textSize = 13f
                    typeface = fontSemibold
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    setTextColor(Color.WHITE)
                    background = roundedBg(p.danger, dpF(11f))
                    contentDescription = L("发送失败，点按重发", "Send failed, tap to resend")
                    setOnClickListener {
                        AppStore.resendFailedBotBubble(convId, bubbleId)
                    }
                }
            }

            private fun buildRetryFooter(convId: String, item: BotChatBubble): View {
                val p = AppStore.palette
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(
                    View(context).apply { background = roundedBg(p.danger, dpF(3f)) },
                    LinearLayout.LayoutParams(dp(6f), dp(6f)).apply { marginEnd = dp(6f) },
                )
                row.addView(
                    TextView(context).apply {
                        text = if (item.deliveryStatus == BotDeliveryStatus.FAILED) L("生成失败", "Failed") else L("已中断", "Interrupted")
                        textSize = 12f
                        typeface = fontRegular
                        setTextColor(p.textMuted)
                    },
                )
                row.addView(
                    TextView(context).apply {
                        text = L("重试", "Retry")
                        textSize = 12f
                        typeface = fontMedium
                        setTextColor(p.accent)
                        setPadding(dp(10f), dp(4f), dp(4f), dp(4f))
                        contentDescription = L("重新生成这条回复", "Regenerate this reply")
                        setOnClickListener {
                            AppStore.retryBotReply(convId, item.id)
                        }
                    },
                )
                return row
            }

            private fun addMiniProgramChip(parent: LinearLayout, tag: String, onDarkBubble: Boolean = false) {
                val p = AppStore.palette
                val mpObj = AppStore.miniPrograms.firstOrNull { it.name == tag } ?: AppStore.miniPrograms.firstOrNull() ?: return
                val mpCard = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
                    background = roundedBg(if (onDarkBubble) 0x24FFFFFF else p.bgElevated, dpF(10f))
                    setOnClickListener {
                        onLaunchMiniProgram(mpObj)
                    }
                }
                mpCard.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(14f), dp(14f)).apply { marginEnd = dp(6f) }
                        setImageDrawable(
                            AppIconDrawable(
                                mpObj.icon,
                                if (onDarkBubble) p.wechatBubbleOutText else ensureReadableAccentArgb(mpObj.accentColor, p.isDark),
                                dpF(1.9f),
                            ),
                        )
                    },
                )
                mpCard.addView(
                    TextView(context).apply {
                        text = L("小程序 · ${mpObj.localizedName()}", "Mini App · ${mpObj.localizedName()}")
                        textSize = 11.5f
                        typeface = fontMedium
                        setTextColor(if (onDarkBubble) p.wechatBubbleOutText else p.textPrimary)
                    },
                )
                parent.addView(mpCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
            }
        }
    }
}

/**
 * 120Hz C++20 zero-allocation Hold-to-Talk Voice Waveform Capsule (Mira + WeChat tactile flow).
 */
internal fun voiceSlideToEdit(upwardDp: Float, editing: Boolean): Boolean =
    upwardDp > if (editing) 32f else 42f

private class VoiceHoldCapsuleView(
    context: Context,
    private val onVoiceSent: (String) -> Unit,
    private val onVoiceToTextEdit: (String) -> Unit,
) : View(context), Choreographer.FrameCallback {

    private var isHolding = false
    private var isSlideToEdit = false
    private var downY = 0f
    private var phaseRad = 0f
    private var packedWave = NativePhysicsEngine.packVoiceWave8(0f, 0.1f)
    private var lastFrameNanos = 0L
    private var liveTranscript = ""
    private var completedFinalText: String? = null
    private var pendingReleaseAction: Int = 0 // 0=none, 1=send, 2=edit
    private var pendingReleaseFallback: Runnable? = null
    private val speechController by lazy { com.nexusai.app.core.MiloSpeechController(context) }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = context.dpF(13.5f)
        typeface = fontMedium
    }
    private val bgRect = RectF()
    private val barRect = RectF()

    private fun cancelPendingReleaseFallback() {
        pendingReleaseFallback?.let { removeCallbacks(it) }
        pendingReleaseFallback = null
    }

    private fun deliverVoiceTranscript(raw: String, action: Int) {
        cancelPendingReleaseFallback()
        val clean = raw.trim()
        if (clean.isEmpty()) {
            com.nexusai.app.ui.components.MiloToast.show(
                context,
                L("未识别到清晰语音，请靠近麦克风重试", "No clear speech detected. Please move closer and try again."),
            )
            return
        }
        if (action == 2) onVoiceToTextEdit(clean) else onVoiceSent(clean)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.RECORD_AUDIO,
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    com.nexusai.app.MainActivity.ensurePermission(context, android.Manifest.permission.RECORD_AUDIO) { ok ->
                        com.nexusai.app.ui.components.MiloToast.show(
                            context,
                            if (ok) {
                                L("麦克风已授权，请重新按住说话", "Microphone allowed. Hold to talk again.")
                            } else {
                                L("需要麦克风权限才能发送语音", "Microphone permission required for voice input")
                            },
                        )
                    }
                    return true
                }
                cancelPendingReleaseFallback()
                downY = event.rawY
                isHolding = true
                isSlideToEdit = false
                pendingReleaseAction = 0
                liveTranscript = ""
                completedFinalText = null
                phaseRad = 0f
                lastFrameNanos = 0L
                HapticsEngine.longPressActivate(this)
                parent?.requestDisallowInterceptTouchEvent(true)
                speechController.startListening(
                    onPartial = { partial ->
                        if (partial.isNotBlank()) liveTranscript = partial
                    },
                    onFinal = { finalText ->
                        val resolved = finalText.ifBlank { liveTranscript }.trim()
                        if (resolved.isNotBlank()) {
                            liveTranscript = resolved
                            completedFinalText = resolved
                        }
                        val act = pendingReleaseAction
                        pendingReleaseAction = 0
                        if (act != 0) {
                            deliverVoiceTranscript(resolved, act)
                        }
                    },
                    onError = { err ->
                        cancelPendingReleaseFallback()
                        val act = pendingReleaseAction
                        pendingReleaseAction = 0
                        if (act != 0) {
                            val fallback = completedFinalText ?: liveTranscript
                            if (fallback.isNotBlank()) {
                                deliverVoiceTranscript(fallback, act)
                            } else {
                                com.nexusai.app.ui.components.MiloToast.show(context, err)
                            }
                        } else if (isHolding) {
                            isHolding = false
                            parent?.requestDisallowInterceptTouchEvent(false)
                            Choreographer.getInstance().removeFrameCallback(this)
                            invalidate()
                            com.nexusai.app.ui.components.MiloToast.show(context, err)
                        }
                    },
                )
                Choreographer.getInstance().postFrameCallback(this)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isHolding) return false
                val nextSlideEdit = voiceSlideToEdit((downY - event.rawY) / resources.displayMetrics.density, isSlideToEdit)
                if (nextSlideEdit != isSlideToEdit) {
                    isSlideToEdit = nextSlideEdit
                    HapticsEngine.gestureDetent(this)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isHolding) return false
                parent?.requestDisallowInterceptTouchEvent(false)
                val shouldEdit = isSlideToEdit
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                isHolding = false
                isSlideToEdit = false
                Choreographer.getInstance().removeFrameCallback(this)
                invalidate()
                if (cancelled) {
                    cancelPendingReleaseFallback()
                    pendingReleaseAction = 0
                    completedFinalText = null
                    speechController.cancelListening()
                } else {
                    val act = if (shouldEdit) 2 else 1
                    val readyFinal = completedFinalText
                    if (!readyFinal.isNullOrBlank()) {
                        pendingReleaseAction = 0
                        completedFinalText = null
                        deliverVoiceTranscript(readyFinal, act)
                    } else {
                        pendingReleaseAction = act
                        speechController.stopListening()
                        cancelPendingReleaseFallback()
                        val fallbackRunnable = Runnable {
                            if (pendingReleaseAction == act) {
                                val fallback = completedFinalText ?: liveTranscript
                                pendingReleaseAction = 0
                                completedFinalText = null
                                deliverVoiceTranscript(fallback, act)
                            }
                        }
                        pendingReleaseFallback = fallbackRunnable
                        postDelayed(fallbackRunnable, 1200L)
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!isHolding) return
        val dt = if (lastFrameNanos == 0L) 0.0083f else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.033f)
        lastFrameNanos = frameTimeNanos
        phaseRad += dt * 7.8f
        val energy = if (isSlideToEdit) 0.45f else 0.88f
        packedWave = NativePhysicsEngine.packVoiceWave8(phaseRad, energy)
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = AppStore.palette
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        bgRect.set(0f, 0f, w, h)
        bgPaint.color = when {
            isHolding && isSlideToEdit -> p.accentSoft
            isHolding -> p.textPrimary
            else -> p.bgElevated
        }
        canvas.drawRoundRect(bgRect, h * 0.5f, h * 0.5f, bgPaint)

        if (!isHolding) {
            textPaint.color = p.textPrimary
            val cy = h * 0.5f - (textPaint.descent() + textPaint.ascent()) * 0.5f
            canvas.drawText(L("按住说话 · 上滑转文字", "Hold to Talk · Slide Up to Edit"), w * 0.5f, cy, textPaint)
            return
        }

        val barColor = if (isSlideToEdit) p.accent else p.bgSurface
        barPaint.color = barColor
        val barW = dpF(3.2f)
        val gap = dpF(5f)
        val totalBarsW = 8 * barW + 7 * gap
        val startX = dpF(16f)
        val maxBarH = h * 0.56f
        val midY = h * 0.5f
        for (i in 0 until 8) {
            val frac = NativePhysicsEngine.unpackVoiceBarFraction(packedWave, i)
            val bh = (maxBarH * frac).coerceAtLeast(dpF(4f))
            val left = startX + i * (barW + gap)
            barRect.set(left, midY - bh * 0.5f, left + barW, midY + bh * 0.5f)
            canvas.drawRoundRect(barRect, barW * 0.5f, barW * 0.5f, barPaint)
        }

        textPaint.color = barColor
        val textCenterX = (startX + totalBarsW + w - dpF(12f)) * 0.5f
        val cy = h * 0.5f - (textPaint.descent() + textPaint.ascent()) * 0.5f
        canvas.drawText(
            if (isSlideToEdit) L("松手填入输入框", "Release to Insert Text") else L("正在聆听 · 上滑编辑", "Listening · Slide Up to Edit"),
            textCenterX,
            cy,
            textPaint,
        )
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelPendingReleaseFallback()
        isHolding = false
        pendingReleaseAction = 0
        completedFinalText = null
        speechController.release()
        Choreographer.getInstance().removeFrameCallback(this)
    }
}

private class SelectableRowLayout(context: Context) : LinearLayout(context) {
    /** When true (多选 mode) the row swallows every touch so taps toggle selection instead of hitting children. */
    var interceptAllTouches: Boolean = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        interceptAllTouches || super.onInterceptTouchEvent(ev)
}

private class MaxWidthLinearLayout(
    context: Context,
    private val maxWidthPx: Int,
) : LinearLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val cappedSpec = if (maxWidthPx > 0 && (mode == MeasureSpec.UNSPECIFIED || size > maxWidthPx)) {
            val resolvedMode = if (mode == MeasureSpec.EXACTLY) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST
            MeasureSpec.makeMeasureSpec(maxWidthPx, resolvedMode)
        } else {
            widthMeasureSpec
        }
        super.onMeasure(cappedSpec, heightMeasureSpec)
    }
}

internal data class BotBubbleRenderSig(
    val id: String,
    val isFromUser: Boolean,
    val isContextResetMarker: Boolean,
    val text: String,
    val timestamp: String,
    val miniProgramTag: String?,
    val speakerBotId: String?,
    val engineBadge: String?,
    val deliveryStatus: BotDeliveryStatus,
    val thinkingText: String?,
    val activityLabel: String?,
    val reactions: List<BotBubbleReaction>,
    val isLatestUserBubble: Boolean,
    val processCount: Int,
    val processSignature: Int,
    val isProcessExpanded: Boolean,
    val hasApprovalCard: Boolean,
    val approvalDecision: ApprovalDecision?,
    val hasQuestionCard: Boolean,
    val questionSelected: String?,
    val hasRunDiffCard: Boolean,
    val runDiffSummary: String?,
    val runDiffFilesCount: Int,
    val hasTakeoverCard: Boolean,
    val takeoverResolved: Boolean?,
    val takeoverPageUrl: String?,
    val takeoverPreviewLen: Int,
    val takeoverSuperseded: Boolean,
    val attachmentsSignature: List<ComposerAttachment>,
    val replyQuoteId: String?,
    val replyQuoteExcerpt: String?,
    val hasForwardRecord: Boolean,
    val forwardTitle: String?,
    val forwardLinesCount: Int,
    val timeSeparator: String?,
    val multiSelect: Boolean,
    val checked: Boolean,
    val isDark: Boolean,
    val isEnglish: Boolean = false,
    val fontScale: Float,
    val userBubbleColor: Int,
    val accentColor: Int,
    val isGroup: Boolean,
    val speakerName: String?,
    val speakerStyle: String?,
    val speakerColor: Int?,
) {
    val isPresenceOnly: Boolean
        get() = !isFromUser &&
            !isContextResetMarker &&
            deliveryStatus == BotDeliveryStatus.REPLYING &&
            text.isBlank() &&
            !hasForwardRecord &&
            attachmentsSignature.isEmpty() &&
            !hasApprovalCard &&
            !hasQuestionCard &&
            !hasTakeoverCard &&
            !hasRunDiffCard

    companion object {
        fun computeProcessSignature(steps: List<BotProcessStep>): Int {
            if (steps.isEmpty()) return 0
            var procHash = 0
            for (st in steps) {
                procHash = 31 * procHash + st.uid.hashCode()
                procHash = 31 * procHash + st.title.hashCode()
                procHash = 31 * procHash + st.durationLabel.hashCode()
                procHash = 31 * procHash + st.outputLog.length
                procHash = 31 * procHash + if (st.isWarning) 1 else 0
            }
            return procHash
        }

        fun fromBubble(
            item: BotChatBubble,
            isLatestUserBubble: Boolean = false,
            takeoverSuperseded: Boolean = false,
            timeSeparator: String? = null,
            multiSelect: Boolean = false,
            checked: Boolean = false,
            isDark: Boolean = false,
            isEnglish: Boolean = false,
            fontScale: Float = 1f,
            userBubbleColor: Int = 0,
            accentColor: Int = 0,
            isGroup: Boolean = false,
            speakerName: String? = null,
            speakerStyle: String? = null,
            speakerColor: Int? = null,
        ): BotBubbleRenderSig = BotBubbleRenderSig(
            id = item.id,
            isFromUser = item.isFromUser,
            isContextResetMarker = item.isContextResetMarker,
            text = item.text,
            timestamp = item.timestamp,
            miniProgramTag = item.miniProgramTag,
            speakerBotId = item.speakerBotId,
            engineBadge = item.engineBadge,
            deliveryStatus = item.deliveryStatus,
            thinkingText = item.thinkingText,
            activityLabel = item.activityLabel,
            reactions = if (item.reactions.isEmpty()) emptyList() else item.reactions.toList(),
            isLatestUserBubble = isLatestUserBubble,
            processCount = item.processSteps.size,
            processSignature = computeProcessSignature(item.processSteps),
            isProcessExpanded = item.isProcessExpanded,
            hasApprovalCard = item.approvalCard != null,
            approvalDecision = item.approvalCard?.decision,
            hasQuestionCard = item.questionCard != null,
            questionSelected = item.questionCard?.selectedOption,
            hasRunDiffCard = item.runDiffCard != null,
            runDiffSummary = item.runDiffCard?.summary,
            runDiffFilesCount = item.runDiffCard?.files?.size ?: 0,
            hasTakeoverCard = item.takeoverCard != null,
            takeoverResolved = item.takeoverCard?.isResolved,
            takeoverPageUrl = item.takeoverCard?.pageUrl,
            takeoverPreviewLen = item.takeoverCard?.previewBase64?.length ?: 0,
            takeoverSuperseded = takeoverSuperseded,
            attachmentsSignature = if (item.attachments.isEmpty()) emptyList() else item.attachments.toList(),
            replyQuoteId = item.replyQuote?.bubbleId,
            replyQuoteExcerpt = item.replyQuote?.excerpt,
            hasForwardRecord = item.forwardRecord != null,
            forwardTitle = item.forwardRecord?.title,
            forwardLinesCount = item.forwardRecord?.lines?.size ?: 0,
            timeSeparator = timeSeparator,
            multiSelect = multiSelect,
            checked = checked,
            isDark = isDark,
            isEnglish = isEnglish,
            fontScale = fontScale,
            userBubbleColor = userBubbleColor,
            accentColor = accentColor,
            isGroup = isGroup,
            speakerName = speakerName,
            speakerStyle = speakerStyle,
            speakerColor = speakerColor,
        )
    }
}

internal enum class BotBubbleChangeMode {
    SAME,
    STREAM_IN_PLACE,
    META_IN_PLACE,
    FULL_REBIND,
}

internal object BotBubbleDiffHelper {
    private val receiptOnlyStatuses = setOf(
        BotDeliveryStatus.SENDING,
        BotDeliveryStatus.SENT,
        BotDeliveryStatus.READ,
        BotDeliveryStatus.REPLIED,
    )

    fun canStreamInPlace(oldSig: BotBubbleRenderSig, newSig: BotBubbleRenderSig): Boolean {
        if (oldSig.isDark != newSig.isDark ||
            oldSig.isEnglish != newSig.isEnglish ||
            oldSig.fontScale != newSig.fontScale ||
            oldSig.userBubbleColor != newSig.userBubbleColor ||
            oldSig.accentColor != newSig.accentColor ||
            oldSig.multiSelect != newSig.multiSelect ||
            oldSig.checked != newSig.checked ||
            oldSig.timeSeparator != newSig.timeSeparator ||
            oldSig.isGroup != newSig.isGroup ||
            oldSig.speakerBotId != newSig.speakerBotId ||
            oldSig.speakerName != newSig.speakerName ||
            oldSig.speakerStyle != newSig.speakerStyle ||
            oldSig.speakerColor != newSig.speakerColor
        ) {
            return false
        }
        // Expanding or collapsing the trace panel MUST trigger a full rebind so the expanded box is
        // reliably mounted or unmounted and never swallowed by an in-place stream update.
        if (oldSig.isProcessExpanded != newSig.isProcessExpanded) return false

        if (oldSig.isPresenceOnly && newSig.isPresenceOnly) {
            return oldSig.reactions == newSig.reactions &&
                oldSig.replyQuoteId == newSig.replyQuoteId &&
                oldSig.replyQuoteExcerpt == newSig.replyQuoteExcerpt &&
                oldSig.miniProgramTag == newSig.miniProgramTag &&
                oldSig.engineBadge == newSig.engineBadge
        }

        return !oldSig.isFromUser &&
            !newSig.isFromUser &&
            !oldSig.isContextResetMarker &&
            !newSig.isContextResetMarker &&
            oldSig.deliveryStatus == BotDeliveryStatus.REPLYING &&
            newSig.deliveryStatus == BotDeliveryStatus.REPLYING &&
            oldSig.text.isNotBlank() &&
            newSig.text.isNotBlank() &&
            oldSig.activityLabel == newSig.activityLabel &&
            oldSig.thinkingText == newSig.thinkingText &&
            oldSig.reactions == newSig.reactions &&
            oldSig.replyQuoteId == newSig.replyQuoteId &&
            oldSig.replyQuoteExcerpt == newSig.replyQuoteExcerpt &&
            oldSig.attachmentsSignature == newSig.attachmentsSignature &&
            oldSig.processCount == newSig.processCount &&
            oldSig.processSignature == newSig.processSignature &&
            oldSig.hasApprovalCard == newSig.hasApprovalCard &&
            oldSig.approvalDecision == newSig.approvalDecision &&
            oldSig.hasQuestionCard == newSig.hasQuestionCard &&
            oldSig.questionSelected == newSig.questionSelected &&
            oldSig.hasTakeoverCard == newSig.hasTakeoverCard &&
            oldSig.takeoverResolved == newSig.takeoverResolved &&
            oldSig.takeoverPageUrl == newSig.takeoverPageUrl &&
            oldSig.takeoverPreviewLen == newSig.takeoverPreviewLen &&
            oldSig.takeoverSuperseded == newSig.takeoverSuperseded &&
            oldSig.hasRunDiffCard == newSig.hasRunDiffCard &&
            oldSig.runDiffSummary == newSig.runDiffSummary &&
            oldSig.runDiffFilesCount == newSig.runDiffFilesCount &&
            oldSig.miniProgramTag == newSig.miniProgramTag &&
            oldSig.engineBadge == newSig.engineBadge &&
            oldSig.hasForwardRecord == newSig.hasForwardRecord &&
            oldSig.forwardTitle == newSig.forwardTitle &&
            oldSig.forwardLinesCount == newSig.forwardLinesCount
    }

    /**
     * Returns true when only lightweight bubble chrome changed (reactions and/or user read-receipt status),
     * allowing an in-place overlay & receipt text patch with zero ViewHolder rebuild flash or height jitter.
     */
    fun canUpdateMetaInPlace(oldSig: BotBubbleRenderSig, newSig: BotBubbleRenderSig): Boolean {
        if (oldSig.isFromUser != newSig.isFromUser ||
            oldSig.isContextResetMarker ||
            newSig.isContextResetMarker
        ) {
            return false
        }
        if (oldSig.text != newSig.text ||
            oldSig.timestamp != newSig.timestamp ||
            oldSig.miniProgramTag != newSig.miniProgramTag ||
            oldSig.speakerBotId != newSig.speakerBotId ||
            oldSig.engineBadge != newSig.engineBadge ||
            oldSig.thinkingText != newSig.thinkingText ||
            oldSig.activityLabel != newSig.activityLabel ||
            oldSig.processCount != newSig.processCount ||
            oldSig.processSignature != newSig.processSignature ||
            oldSig.isProcessExpanded != newSig.isProcessExpanded ||
            oldSig.hasApprovalCard != newSig.hasApprovalCard ||
            oldSig.approvalDecision != newSig.approvalDecision ||
            oldSig.hasQuestionCard != newSig.hasQuestionCard ||
            oldSig.questionSelected != newSig.questionSelected ||
            oldSig.hasTakeoverCard != newSig.hasTakeoverCard ||
            oldSig.takeoverResolved != newSig.takeoverResolved ||
            oldSig.takeoverPageUrl != newSig.takeoverPageUrl ||
            oldSig.takeoverPreviewLen != newSig.takeoverPreviewLen ||
            oldSig.takeoverSuperseded != newSig.takeoverSuperseded ||
            oldSig.hasRunDiffCard != newSig.hasRunDiffCard ||
            oldSig.runDiffSummary != newSig.runDiffSummary ||
            oldSig.runDiffFilesCount != newSig.runDiffFilesCount ||
            oldSig.attachmentsSignature != newSig.attachmentsSignature ||
            oldSig.replyQuoteId != newSig.replyQuoteId ||
            oldSig.replyQuoteExcerpt != newSig.replyQuoteExcerpt ||
            oldSig.hasForwardRecord != newSig.hasForwardRecord ||
            oldSig.forwardTitle != newSig.forwardTitle ||
            oldSig.forwardLinesCount != newSig.forwardLinesCount ||
            oldSig.timeSeparator != newSig.timeSeparator ||
            oldSig.isLatestUserBubble != newSig.isLatestUserBubble ||
            oldSig.multiSelect != newSig.multiSelect ||
            oldSig.checked != newSig.checked ||
            oldSig.isDark != newSig.isDark ||
            oldSig.isEnglish != newSig.isEnglish ||
            oldSig.fontScale != newSig.fontScale ||
            oldSig.userBubbleColor != newSig.userBubbleColor ||
            oldSig.accentColor != newSig.accentColor ||
            oldSig.isGroup != newSig.isGroup ||
            oldSig.speakerName != newSig.speakerName ||
            oldSig.speakerStyle != newSig.speakerStyle ||
            oldSig.speakerColor != newSig.speakerColor
        ) {
            return false
        }
        if (oldSig.deliveryStatus != newSig.deliveryStatus) {
            if (!oldSig.isFromUser ||
                oldSig.deliveryStatus !in receiptOnlyStatuses ||
                newSig.deliveryStatus !in receiptOnlyStatuses
            ) {
                return false
            }
        }
        return oldSig.reactions != newSig.reactions || oldSig.deliveryStatus != newSig.deliveryStatus
    }

    fun classifyChange(
        oldSig: BotBubbleRenderSig,
        newSig: BotBubbleRenderSig,
        oldDisplayedText: String?,
        newDisplayedText: String,
        metaUnchanged: Boolean,
        isFlashing: Boolean,
    ): BotBubbleChangeMode {
        if (isFlashing) return BotBubbleChangeMode.FULL_REBIND
        if (metaUnchanged && canStreamInPlace(oldSig, newSig)) {
            val same = if (oldSig.isPresenceOnly && newSig.isPresenceOnly) {
                oldSig.activityLabel == newSig.activityLabel &&
                    oldSig.thinkingText == newSig.thinkingText &&
                    oldSig.processCount == newSig.processCount &&
                    oldSig.processSignature == newSig.processSignature
            } else {
                oldDisplayedText == newDisplayedText
            }
            return if (same) BotBubbleChangeMode.SAME else BotBubbleChangeMode.STREAM_IN_PLACE
        }
        if (oldSig == newSig && oldDisplayedText == newDisplayedText) {
            return BotBubbleChangeMode.SAME
        }
        if (metaUnchanged && canUpdateMetaInPlace(oldSig, newSig)) {
            return BotBubbleChangeMode.META_IN_PLACE
        }
        return BotBubbleChangeMode.FULL_REBIND
    }
}

/**
 * Stateful expanded thinking & process-step card for Bot bubbles.
 * Updates header, thinking body, and step list in place across streaming chunks so active
 * thinking tokens never detach the view or cancel in-flight collapse taps.
 */
private class ExpandedBotTraceBoxView(context: Context) : LinearLayout(context) {
    private var boundConvId: String = ""
    private var boundBubbleId: String = ""
    private var boundSteps: List<BotProcessStep> = emptyList()
    private var boundThinking: String = ""
    private var lastBgColor: Int = Int.MIN_VALUE
    private var lastStepsSig: Int = Int.MIN_VALUE
    private var lastStepsTextColor: Int = Int.MIN_VALUE
    private var stepsHealPosted: Boolean = false
    private val stepsHealRunnable = Runnable {
        stepsHealPosted = false
        if (!isAttachedToWindow || visibility == View.GONE) return@Runnable
        stepsCol.forceLayout()
        requestLayout()
        com.nexusai.app.ui.chat.ensureLayoutChainReachesRoot(this, forceRootSchedule = true)
    }

    private val headerTv = TextView(context).apply {
        textSize = 11.5f
        typeface = fontMedium
        minHeight = dp(32f)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(2f), 0, dp(4f))
        setOnClickListener {
            if (boundConvId.isNotEmpty() && boundBubbleId.isNotEmpty()) {
                AppStore.toggleProcessExpanded(boundConvId, boundBubbleId)
            }
        }
    }

    private val thinkTv = SelectableProseTextView(context).apply {
        textSize = 11.5f
        typeface = fontRegular
        setLineSpacing(dpF(1.5f), 1.08f)
        setPadding(0, dp(2f), 0, dp(2f))
    }

    private val thinkScroll = CappedThinkingScrollView(context, dp(200f)).apply {
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = true
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(16f))
        overScrollMode = View.OVER_SCROLL_NEVER
        visibility = View.GONE
        addView(
            thinkTv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
    }

    private val stepsCol = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
    }

    private val logLinkTv = TextView(context).apply {
        text = L("查看完整日志 ▸", "View full log ▸")
        textSize = 12.5f
        typeface = fontMedium
        minHeight = dp(44f)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4f), dp(8f), dp(4f))
        contentDescription = L("查看完整日志", "View full log")
        setOnClickListener {
            BotSheets.showProcessLogSheet(context, boundSteps, boundThinking.ifEmpty { null })
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(10f), dp(6f), dp(10f), dp(8f))
        addView(
            headerTv,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        addView(
            thinkScroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2f)
            },
        )
        addView(
            stepsCol,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        addView(
            logLinkTv,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
    }

    fun bind(item: BotChatBubble, trimmedThinking: String, convId: String) {
        val p = AppStore.palette
        val visibleSteps = com.nexusai.app.ui.chat.filterDisplayProcessSteps(item.processSteps)
        val bubbleChanged = boundBubbleId != item.id
        boundConvId = convId
        boundBubbleId = item.id
        boundSteps = visibleSteps
        boundThinking = trimmedThinking

        if (lastBgColor != p.bgElevated) {
            lastBgColor = p.bgElevated
            background = roundedBg(p.bgElevated, dpF(10f))
        }

        val durSuffix = visibleSteps.lastOrNull()?.durationLabel?.takeIf { it.isNotBlank() }?.let { " · ${MiloL10n.localize(it)}" }.orEmpty()
        val headerLabel = when {
            visibleSteps.isNotEmpty() && trimmedThinking.isNotEmpty() ->
                L(
                    "已思考并执行 ${visibleSteps.size} 步$durSuffix ▴",
                    "Thought & ran ${visibleSteps.size} steps$durSuffix ▴",
                )
            visibleSteps.isNotEmpty() ->
                L(
                    "已执行 ${visibleSteps.size} 步$durSuffix ▴",
                    "Ran ${visibleSteps.size} steps$durSuffix ▴",
                )
            else -> L("思考过程 ▴", "Thought process ▴")
        }
        if (headerTv.text?.toString() != headerLabel) {
            headerTv.text = headerLabel
        }
        headerTv.setTextColor(p.textSecondary)
        headerTv.contentDescription = L("$headerLabel，点按收起", "$headerLabel, tap to collapse")

        if (bubbleChanged) {
            thinkScroll.resetManualScroll()
            thinkTv.streamingInkAnimator.clear()
        }
        val isReplying = item.deliveryStatus == BotDeliveryStatus.REPLYING
        if (trimmedThinking.isNotEmpty()) {
            thinkScroll.visibility = View.VISIBLE
            thinkScroll.updateMaxHeightPx(if (visibleSteps.isNotEmpty()) dp(168f) else dp(200f))
            thinkTv.setTextColor(p.textSecondary)
            if (thinkTv.text?.toString() != trimmedThinking || (isReplying && thinkTv.streamingInkAnimator.hasActiveWaves())) {
                val prepared = thinkTv.streamingInkAnimator.prepareContent(
                    tv = thinkTv,
                    content = trimmedThinking,
                    isStreaming = isReplying,
                )
                if (prepared is android.text.Spannable) {
                    thinkTv.setText(prepared, TextView.BufferType.SPANNABLE)
                } else {
                    thinkTv.text = prepared
                }
            }
            if (isReplying && !thinkScroll.userScrolledManually) {
                thinkScroll.scrollToBottomInternal()
            }
        } else {
            thinkScroll.visibility = View.GONE
            thinkTv.streamingInkAnimator.clear()
            if (!thinkTv.text.isNullOrEmpty()) {
                thinkTv.text = ""
            }
        }

        val stepsSig = (BotBubbleRenderSig.computeProcessSignature(visibleSteps) * 31 + visibleSteps.size) * 31 +
            (if (MiloL10n.isEnglish) 1 else 0)
        if (visibleSteps.isEmpty()) {
            if (stepsCol.visibility != View.GONE) {
                stepsCol.visibility = View.GONE
                stepsCol.removeAllViews()
            }
            lastStepsSig = stepsSig
            lastStepsTextColor = p.textPrimary
        } else {
            stepsCol.visibility = View.VISIBLE
            if (lastStepsSig != stepsSig || lastStepsTextColor != p.textPrimary || stepsCol.childCount != visibleSteps.size) {
                lastStepsSig = stepsSig
                lastStepsTextColor = p.textPrimary
                stepsCol.removeAllViews()
                visibleSteps.forEach { st ->
                    val kind = com.nexusai.app.ui.chat.resolveEffectiveToolKind(st)
                    val action = com.nexusai.app.ui.chat.resolveStepActionTitle(st)
                    val target = com.nexusai.app.ui.chat.resolveStepTargetText(st)
                    val dur = com.nexusai.app.ui.chat.formatStepDurationLabel(
                        st,
                        parentIsStreaming = item.deliveryStatus == BotDeliveryStatus.REPLYING,
                    )
                    val row = LinearLayout(context).apply {
                        orientation = HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(4f), 0, dp(2f))
                    }
                    row.addView(
                        ImageView(context).apply {
                            setImageDrawable(
                                AppIconDrawable(
                                    com.nexusai.app.ui.chat.iconForToolKind(kind),
                                    if (st.isWarning) p.danger else p.textMuted,
                                    dpF(1.6f),
                                ),
                            )
                        },
                        LayoutParams(dp(12f), dp(12f)).apply { marginEnd = dp(5f) },
                    )
                    val mainLabel = if (target.isNotEmpty() && !action.contains(target, ignoreCase = true)) {
                        "$action · $target"
                    } else {
                        action
                    }
                    row.addView(
                        TextView(context).apply {
                            text = mainLabel
                            textSize = 11.5f
                            typeface = fontRegular
                            setTextColor(if (st.isWarning) p.danger else p.textPrimary)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) },
                    )
                    if (dur.isNotEmpty()) {
                        row.addView(
                            TextView(context).apply {
                                text = dur
                                textSize = 11f
                                typeface = fontRegular
                                fontFeatureSettings = "tnum"
                                setTextColor(if (st.isWarning) p.danger else p.textMuted)
                            },
                        )
                    }
                    stepsCol.addView(row)
                }
                com.nexusai.app.ui.chat.ensureLayoutChainReachesRoot(stepsCol, forceRootSchedule = false)
            } else if (com.nexusai.app.ui.chat.hasUnlaidOutVisibleDescendant(stepsCol)) {
                com.nexusai.app.ui.chat.ensureLayoutChainReachesRoot(stepsCol, forceRootSchedule = true)
            }
        }

        val showBotLog = visibleSteps.isNotEmpty() || trimmedThinking.isNotEmpty()
        logLinkTv.visibility = if (showBotLog) View.VISIBLE else View.GONE
        logLinkTv.text = L("查看完整日志 ▸", "View full log ▸")
        logLinkTv.contentDescription = L("查看完整日志", "View full log")
        logLinkTv.setTextColor(p.accent)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (visibility == View.VISIBLE &&
            stepsCol.visibility == View.VISIBLE &&
            stepsCol.childCount > 0 &&
            width > 0 &&
            height > 0 &&
            com.nexusai.app.ui.chat.hasUnlaidOutVisibleDescendant(stepsCol)
        ) {
            val contentW = if (stepsCol.width > 0) stepsCol.width else (width - paddingLeft - paddingRight).coerceAtLeast(0)
            if (contentW > 0) {
                val wSpec = MeasureSpec.makeMeasureSpec(contentW, MeasureSpec.EXACTLY)
                val hSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                stepsCol.measure(wSpec, hSpec)
                val leftPx = if (stepsCol.width > 0) stepsCol.left else paddingLeft
                val topPx = if (stepsCol.width > 0 || stepsCol.top > 0) {
                    stepsCol.top
                } else if (thinkScroll.visibility == View.VISIBLE && thinkScroll.bottom > 0) {
                    thinkScroll.bottom
                } else {
                    headerTv.bottom.coerceAtLeast(paddingTop)
                }
                stepsCol.layout(
                    leftPx,
                    topPx,
                    leftPx + stepsCol.measuredWidth,
                    topPx + stepsCol.measuredHeight,
                )
                if (!stepsHealPosted) {
                    stepsHealPosted = true
                    post(stepsHealRunnable)
                }
            }
        }
        super.dispatchDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (stepsHealPosted) {
            removeCallbacks(stepsHealRunnable)
            stepsHealPosted = false
        }
    }
}
