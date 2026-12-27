package com.nexusai.app.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.roundedBg
import com.nexusai.app.state.AppStore
import kotlin.math.abs

/** The hint, tactile detent and release must use the same latched threshold. */
internal fun pullReady(rawPx: Float, thresholdPx: Float, wasReady: Boolean): Boolean =
    rawPx >= if (wasReady) thresholdPx * (76f / 88f) else thresholdPx

/**
 * Pull-down reveal container driven by C++20 rubber-band & spring physics.
 */
class PullDownRevealLayout(context: Context) : FrameLayout(context) {

    var isPullEnabled: Boolean = true
        set(value) {
            field = value
            if (!value && (isOpen || isDragging || springAnimator.isRunning)) {
                resetDrag()
                close(animate = false)
            }
        }

    private var customHintIdleText: String? = null
    private var customHintReadyText: String? = null

    var hintIdleText: String
        get() = customHintIdleText?.let { localizePullHint(it) } ?: L("下拉打开小程序", "Pull down to open mini-apps")
        set(value) {
            customHintIdleText = value
        }

    var hintReadyText: String
        get() = customHintReadyText?.let { localizePullHint(it) } ?: L("松手打开小程序", "Release to open mini-apps")
        set(value) {
            customHintReadyText = value
        }

    private fun localizePullHint(raw: String): String {
        if (!MiloL10n.isEnglish) return raw
        return when (raw.trim()) {
            "下拉打开小程序" -> "Pull down to open mini-apps"
            "松手打开小程序" -> "Release to open mini-apps"
            "下拉打开插件库" -> "Pull down to open plugins"
            "松手打开插件库" -> "Release to open plugins"
            else -> MiloL10n.localize(raw)
        }
    }
    var onOpenStateChanged: ((Boolean) -> Unit)? = null
    var onOffsetChanged: ((offsetPx: Float, fraction: Float) -> Unit)? = null

    var topSafeInsetPx: Int = 0
        set(value) {
            if (field == value) return
            field = value
            dotsIndicator.topSafeInsetPx = value
            val lp = dotsIndicator.layoutParams
            val desiredH = value + dp(92f)
            if (lp.height != desiredH) {
                lp.height = desiredH
                dotsIndicator.layoutParams = lp
            }
        }

    val isDarkShelfVisible: Boolean
        get() = isOpen || contentHost.translationY > dp(8f)

    val revealContainer = FrameLayout(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        alpha = 0f
        visibility = View.INVISIBLE
    }

    val contentHost = FrameLayout(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }

    private val dotsIndicator = WeChatThreeDotView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(72f))
        visibility = View.GONE
    }

    private val closeHandleTouchArea = FrameLayout(context).apply {
        visibility = View.GONE
        setPadding(dp(20f), dp(8f), dp(20f), dp(10f))
        setOnClickListener { close(animate = true) }
    }
    private val closeHandleBar = View(context)

    private var scrollableTargetProvider: (() -> View?)? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val triggerThresholdPx = dpF(88f)

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var isDragging = false
    private var draggingFromOpen = false
    private var startOffsetOnDrag = 0f
    private var crossedThreshold = false
    private var currentRawPullPx = 0f

    var isOpen: Boolean = false
        private set

    private val springAnimator = ChoreographerSpringAnimator(
        stiffness = 460f,
        dampingRatio = 0.94f,
        onUpdate = { offsetPx -> applyVisualOffset(offsetPx) },
        onSettle = {
            if (!isOpen && contentHost.translationY <= 0.5f) {
                revealContainer.visibility = View.INVISIBLE
                dotsIndicator.visibility = View.GONE
                closeHandleTouchArea.visibility = View.GONE
                applySoftShadow(contentHost, 0f)
                onOffsetChanged?.invoke(0f, 0f)
            }
        },
    )

    init {
        closeHandleTouchArea.addView(
            closeHandleBar,
            LayoutParams(dp(38f), dp(4f), Gravity.CENTER),
        )

        addView(revealContainer)
        addView(dotsIndicator)
        addView(contentHost)
        contentHost.addView(
            closeHandleTouchArea,
            LayoutParams(dp(96f), dp(26f)).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            },
        )
        applyTheme()
    }

    fun setContent(view: View, scrollableTarget: (() -> View?)? = null) {
        scrollableTargetProvider = scrollableTarget
        while (contentHost.childCount > 1) {
            contentHost.removeViewAt(0)
        }
        contentHost.addView(view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setRevealContent(view: View) {
        revealContainer.removeAllViews()
        revealContainer.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun applyTheme() {
        val p = AppStore.palette
        setBackgroundColor(p.miniShelfBg)
        dotsIndicator.dotColor = 0xFFE8E8E8.toInt()
        dotsIndicator.hintColor = 0x99FFFFFF.toInt()
        closeHandleBar.background = roundedBg(p.textMuted, dpF(2f))
    }

    fun open(animate: Boolean = true) {
        if (!isPullEnabled) return
        val revealHeight = measureRevealHeight()
        isOpen = true
        revealContainer.visibility = View.VISIBLE
        closeHandleTouchArea.visibility = View.VISIBLE
        closeHandleTouchArea.bringToFront()
        dotsIndicator.visibility = View.GONE
        applySoftShadow(contentHost, 12f)
        onOpenStateChanged?.invoke(true)
        if (animate && ValueAnimator.areAnimatorsEnabled()) {
            springAnimator.animateTo(contentHost.translationY, revealHeight)
        } else {
            springAnimator.snapTo(revealHeight)
        }
    }

    fun close(animate: Boolean = true) {
        isOpen = false
        closeHandleTouchArea.visibility = View.GONE
        onOpenStateChanged?.invoke(false)
        if (animate && ValueAnimator.areAnimatorsEnabled()) {
            springAnimator.animateTo(contentHost.translationY, 0f)
        } else {
            springAnimator.snapTo(0f)
            revealContainer.visibility = View.INVISIBLE
            dotsIndicator.visibility = View.GONE
            applySoftShadow(contentHost, 0f)
            onOffsetChanged?.invoke(0f, 0f)
        }
    }

    private fun measureRevealHeight(): Float {
        val maxRevealH = if (height > 0) (height * 0.66f).coerceAtLeast(dpF(210f)) else dpF(480f)
        if (revealContainer.height > dp(80f)) {
            return revealContainer.height.toFloat().coerceIn(dpF(176f), maxRevealH)
        }
        val widthSpec = MeasureSpec.makeMeasureSpec(width.coerceAtLeast(dp(320f)), MeasureSpec.EXACTLY)
        val heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        revealContainer.measure(widthSpec, heightSpec)
        return revealContainer.measuredHeight.toFloat().coerceIn(dpF(176f), maxRevealH)
    }

    private fun canContentScrollUp(): Boolean {
        val target = scrollableTargetProvider?.invoke()
        if (target != null && target.canScrollVertically(-1)) return true
        for (i in 0 until contentHost.childCount) {
            val child = contentHost.getChildAt(i)
            if (child !== closeHandleTouchArea && child.canScrollVertically(-1)) return true
        }
        return false
    }

    private fun resetDrag() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        isDragging = false
        crossedThreshold = false
        currentRawPullPx = 0f
    }

    private fun handleSecondaryPointerUp(ev: MotionEvent) {
        val actionIndex = ev.actionIndex
        val pointerId = ev.getPointerId(actionIndex)
        if (pointerId == activePointerId) {
            val newIndex = if (actionIndex == 0) 1 else 0
            if (newIndex < ev.pointerCount) {
                activePointerId = ev.getPointerId(newIndex)
                downX = ev.getX(newIndex)
                // A replacement finger inherits the distance already pulled.
                downY = ev.getY(newIndex) - if (isDragging && !draggingFromOpen) currentRawPullPx + touchSlop else 0f
                startOffsetOnDrag = contentHost.translationY
            } else {
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isPullEnabled) return false

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetDrag()
                activePointerId = ev.getPointerId(0)
                downX = ev.x
                downY = ev.y
                startOffsetOnDrag = contentHost.translationY
                draggingFromOpen = isOpen
                if (isOpen && ev.y > contentHost.translationY) {
                    return false
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                handleSecondaryPointerUp(ev)
            }

            MotionEvent.ACTION_MOVE -> {
                val pIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) ev.findPointerIndex(activePointerId) else 0
                if (pIdx < 0) return false
                val dx = ev.getX(pIdx) - downX
                val dy = ev.getY(pIdx) - downY
                if (isOpen) {
                    if (downY > contentHost.translationY - dp(12f) && abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.15f) {
                        isDragging = true
                        springAnimator.stop()
                        return true
                    }
                    return false
                }
                if (!canContentScrollUp() && dy > touchSlop && abs(dy) > abs(dx) * 1.2f) {
                    isDragging = true
                    springAnimator.stop()
                    revealContainer.visibility = View.VISIBLE
                    dotsIndicator.visibility = View.VISIBLE
                    // Android sends this first intercepted MOVE to the child as CANCEL.
                    updatePull(dy)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val pIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) ev.findPointerIndex(activePointerId) else 0
                val curY = if (pIdx >= 0) ev.getY(pIdx) else ev.y
                activePointerId = MotionEvent.INVALID_POINTER_ID
                if (ev.actionMasked == MotionEvent.ACTION_UP && isOpen && !isDragging && downY > contentHost.translationY + dp(4f) && abs(curY - downY) < touchSlop) {
                    close(animate = true)
                    return true
                }
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    private fun updatePull(dy: Float) {
        currentRawPullPx = (dy - touchSlop).coerceAtLeast(0f)
        val dotState = NativePhysicsEngine.computePullDots(currentRawPullPx, triggerThresholdPx)
        contentHost.translationY = dotState.dampedOffsetPx

        val progress = (dotState.dampedOffsetPx / measureRevealHeight()).coerceIn(0f, 1f)
        revealContainer.alpha = (progress * 0.65f).coerceIn(0f, 1f)
        onOffsetChanged?.invoke(dotState.dampedOffsetPx, progress)

        val isReady = pullReady(currentRawPullPx, triggerThresholdPx, crossedThreshold)
        if (isReady != crossedThreshold) {
            crossedThreshold = isReady
            if (isReady) {
                HapticsEngine.gestureDetent(this)
            }
        }

        dotsIndicator.visibility = View.VISIBLE
        dotsIndicator.updatePull(
            containerHeightPx = dotState.dampedOffsetPx,
            spread = dotState.dotSpread,
            centerScale = dotState.centerScale,
            hint = if (isReady) hintReadyText else hintIdleText,
            alphaFraction = ((currentRawPullPx / (triggerThresholdPx * 0.45f)).coerceIn(0f, 1f)) *
                (1f - progress * 0.7f),
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isPullEnabled) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_UP -> {
                handleSecondaryPointerUp(event)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val pIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) event.findPointerIndex(activePointerId) else 0
                if (pIdx < 0) return true
                val dy = event.getY(pIdx) - downY
                if (draggingFromOpen) {
                    val revealH = measureRevealHeight()
                    val nextOffset = (startOffsetOnDrag + dy).coerceIn(0f, revealH + dpF(36f))
                    applyVisualOffset(nextOffset)
                    return true
                } else {
                    updatePull(dy)
                    return true
                }
            }

            MotionEvent.ACTION_UP -> {
                val ready = crossedThreshold
                resetDrag()
                if (draggingFromOpen) {
                    val revealH = measureRevealHeight()
                    if (contentHost.translationY < revealH * 0.72f) {
                        close(animate = true)
                    } else {
                        open(animate = true)
                    }
                } else {
                    if (ready) open(animate = true) else close(animate = true)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                resetDrag()
                if (draggingFromOpen) open(animate = true) else close(animate = true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun applyVisualOffset(offsetPx: Float) {
        contentHost.translationY = offsetPx
        val revealH = measureRevealHeight().coerceAtLeast(1f)
        val fraction = (offsetPx / revealH).coerceIn(0f, 1f)
        revealContainer.alpha = fraction
        revealContainer.translationY = -dpF(10f) * (1f - fraction)
        if (!isOpen && offsetPx > 1f) {
            dotsIndicator.alpha = (1f - fraction).coerceIn(0f, 1f)
        }
        onOffsetChanged?.invoke(offsetPx, fraction)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        springAnimator.stop()
    }
}

private class WeChatThreeDotView(context: Context) : View(context) {

    var dotColor: Int = 0xFFFFFFFF.toInt()
    var hintColor: Int = 0x99FFFFFF.toInt()
    var topSafeInsetPx: Int = 0

    private var pullOffsetPx = 0f
    private var spread = 0f
    private var centerScale = 0.5f
    private var hint = ""
    private var visualAlpha = 0f

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = context.dpF(11f)
        typeface = fontRegular
    }

    fun updatePull(
        containerHeightPx: Float,
        spread: Float,
        centerScale: Float,
        hint: String,
        alphaFraction: Float,
    ) {
        this.pullOffsetPx = containerHeightPx
        this.spread = spread
        this.centerScale = centerScale
        this.hint = hint
        this.visualAlpha = alphaFraction.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (pullOffsetPx <= 2f || visualAlpha <= 0.01f) return

        val cx = width * 0.5f
        val safeTop = topSafeInsetPx.toFloat()
        val cy = (safeTop + (pullOffsetPx * 0.36f).coerceAtLeast(dpF(14f))).coerceAtMost((height - dpF(24f)).coerceAtLeast(safeTop + dpF(14f)))
        val baseRadius = dpF(3.2f)
        val sideDist = dpF(15f) * spread

        dotPaint.color = dotColor
        dotPaint.alpha = (240 * visualAlpha).toInt().coerceIn(0, 255)

        canvas.drawCircle(cx, cy, baseRadius * centerScale, dotPaint)

        if (spread > 0.02f) {
            dotPaint.alpha = (190 * visualAlpha * spread).toInt().coerceIn(0, 255)
            val sideRadius = baseRadius * (0.60f + 0.18f * spread)
            canvas.drawCircle(cx - sideDist, cy, sideRadius, dotPaint)
            canvas.drawCircle(cx + sideDist, cy, sideRadius, dotPaint)
        }

        if (hint.isNotEmpty() && pullOffsetPx > dpF(36f)) {
            textPaint.color = hintColor
            textPaint.alpha = (195 * visualAlpha).toInt().coerceIn(0, 255)
            canvas.drawText(hint, cx, cy + dpF(18f), textPaint)
        }
    }
}
