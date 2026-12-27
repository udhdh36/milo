package com.nexusai.app.ui.bot

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.BotTakeoverCard
import com.nexusai.app.runtime.LiveBrowserManager
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.runtime.QrCodeDecoder
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.MiloToast
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Slim 2.5dp top browser loading progress bar synchronized to 120Hz Choreographer:
 * jumps immediately to 18% on navigation/tap, eases toward 88% while loading,
 * and glides to 100% + fades out smoothly when settled.
 */
class LiveBrowserProgressBar(context: Context) : View(context), Choreographer.FrameCallback {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var progress = 0f
    private var loading = false
    private var fadingOut = false
    private var frameScheduled = false
    private var lastFrameNanos = 0L

    init {
        visibility = GONE
    }

    private fun scheduleFrame(resetClock: Boolean) {
        if (frameScheduled || !isAttachedToWindow) return
        frameScheduled = true
        if (resetClock) lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun cancelFrame() {
        if (frameScheduled) {
            frameScheduled = false
            Choreographer.getInstance().removeFrameCallback(this)
        }
        lastFrameNanos = 0L
    }

    override fun doFrame(frameTimeNanos: Long) {
        frameScheduled = false
        if (!isAttachedToWindow) {
            lastFrameNanos = 0L
            return
        }
        val dtSec = if (lastFrameNanos == 0L) {
            1f / 120f
        } else {
            ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
        }
        lastFrameNanos = frameTimeNanos

        if (loading) {
            val alphaStep = (1f - exp(-2.78f * dtSec)).coerceIn(0f, 1f)
            progress += (0.88f - progress) * alphaStep
            invalidate()
            scheduleFrame(resetClock = false)
        } else if (fadingOut) {
            val alphaStep = (1f - exp(-17.95f * dtSec)).coerceIn(0f, 1f)
            progress += (1f - progress) * alphaStep
            if (progress >= 0.992f) {
                progress = 1f
                invalidate()
                animate().alpha(0f).setDuration(MiloMotion.STANDARD_MS).setInterpolator(MiloMotion.EASE_OUT).withEndAction {
                    if (!loading) {
                        fadingOut = false
                        progress = 0f
                        visibility = GONE
                        alpha = 1f
                    }
                }.start()
            } else {
                invalidate()
                scheduleFrame(resetClock = false)
            }
        }
    }

    fun pulseStart() {
        animate().cancel()
        alpha = 1f
        visibility = VISIBLE
        fadingOut = false
        if (!loading) {
            loading = true
            progress = maxOf(progress, 0.18f)
            cancelFrame()
            scheduleFrame(resetClock = true)
        } else if (progress < 0.22f) {
            progress = 0.22f
            if (!frameScheduled) scheduleFrame(resetClock = true)
        }
        invalidate()
    }

    fun setLoading(isLoading: Boolean) {
        if (isLoading) {
            pulseStart()
        } else if (loading) {
            loading = false
            fadingOut = true
            cancelFrame()
            scheduleFrame(resetClock = true)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (loading || fadingOut) {
            scheduleFrame(resetClock = true)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (progress <= 0f) return
        val p = AppStore.palette
        paint.color = p.accent
        canvas.drawRect(0f, 0f, width * progress.coerceIn(0f, 1f), height.toFloat(), paint)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelFrame()
        animate().cancel()
    }
}

/**
 * Direct invisible native IME bridge EditText: forwards Backspace even when its local buffer is empty
 * so deleting pre-existing text inside the remote webpage works directly through Gboard/system IME
 * with zero clunky extra bottom input bar.
 */
class LiveBrowserImeEditText(context: Context) : AppCompatEditText(context) {
    var onEmptyBackspace: (() -> Unit)? = null
    var onEnterKey: (() -> Unit)? = null

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            onEnterKey?.invoke()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DEL && (text?.isEmpty() == true)) {
            onEmptyBackspace?.invoke()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0 && afterLength == 0 && (text?.isEmpty() == true)) {
                    onEmptyBackspace?.invoke()
                    return true
                }
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (event.keyCode == KeyEvent.KEYCODE_DEL && (text?.isEmpty() == true)) {
                        onEmptyBackspace?.invoke()
                        return true
                    }
                    if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                        onEnterKey?.invoke()
                        return true
                    }
                }
                return super.sendKeyEvent(event)
            }
        }
    }
}

/**
 * Hardware-accelerated Muse-grade live browser canvas:
 * - Native 60Hz Android VelocityTracker + OverScroller inertial scrolling (zero touch-slop lag,
 *   silky native momentum fling immune to 5G/Tailscale network jitter, works on main page AND
 *   inner overflow-y containers).
 * - Automatic 1:1 horizontal touch-drag streaming (`touchStart` -> `touchMove` -> `touchEnd`) for
 *   CAPTCHA sliders (QQ/TCaptcha/Geetest), carousels, and range controls without toggling modes.
 * - Native 120fps two-finger pinch-to-zoom (1.0x - 4.0x) with focal-point anchoring, local pan +
 *   edge-overflow scrolling, and exact inverse-matrix tap coordinate projection.
 * - Muse 👆 Select/Drag mode (`selectDragMode = true`): 1-finger drag sends mouse left-button
 *   drag (`mouseDown` -> `mouseMove` -> `mouseUp`) so users can highlight text to copy or drag sliders.
 * - Supports Watch-Only lock (`controlEnabled = false`) when handed back to the Bot.
 */
class LiveBrowserCanvasView(
    context: Context,
    private val interactive: Boolean,
    private val topCropFillWidth: Boolean = false,
) : View(context) {

    /** Atomic tap at normalized [0..1] remote viewport coordinates. */
    var onTapAt: ((nx: Double, ny: Double) -> Unit)? = null
    /** 60Hz inertial scroll delta in remote CSS pixels at normalized (nx, ny). */
    var onScrollDelta: ((nx: Double, ny: Double, deltaX: Double, deltaY: Double) -> Unit)? = null
    /** Native 1-finger horizontal touch-drag stream ("touchStart" | "touchMove" | "touchEnd" | "touchCancel") for sliders/CAPTCHAs. */
    var onTouchDragStream: ((action: String, nx: Double, ny: Double) -> Unit)? = null
    /** Mouse left-button stream for 👆 Select/Drag mode ("mouseDown" | "mouseMove" | "mouseUp"). */
    var onMouseDragStream: ((action: String, nx: Double, ny: Double, wasTap: Boolean) -> Unit)? = null
    /** Notifies sheet whenever pinch-zoom scale changes (1.0f .. 4.0f). */
    var onZoomChanged: ((Float) -> Unit)? = null
    var onBeforeTouchDown: (() -> Unit)? = null
    var onWatchOnlyTap: (() -> Unit)? = null
    var onPreviewClick: (() -> Unit)? = null
    var onCanvasSizeChanged: ((w: Int, h: Int) -> Unit)? = null

    var controlEnabled: Boolean = true
    var selectDragMode: Boolean = false
    var scrollEmitIntervalMs: Long = 16L

    private var currentBitmap: Bitmap? = null
    private var viewportW: Int = 390
    private var viewportH: Int = 760

    private val dstRect = RectF()
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rippleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2f)
    }
    private val rippleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var rippleX = -1f
    private var rippleY = -1f
    private var rippleStartMs = 0L

    // Pinch-to-zoom & pan state (120fps GPU-transformed)
    private var zoomScale = 1f
    private var panX = 0f
    private var panY = 0f
    private var isPinching = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var zoomAnimator: ValueAnimator? = null

    private val viewConfig = ViewConfiguration.get(context)
    private val touchSlop = LiveBrowserManager.computeEffectiveTouchSlopPx(
        scaledTouchSlopPx = viewConfig.scaledTouchSlop.toFloat(),
        minFloorPx = dpF(12f),
    )
    private val minFlingVelocity = viewConfig.scaledMinimumFlingVelocity.toFloat().coerceAtLeast(dpF(60f))
    private val maxFlingVelocity = viewConfig.scaledMaximumFlingVelocity.toFloat()

    // Single-finger gesture tracking + native Android OverScroller fling physics
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var prevX = 0f
    private var prevY = 0f
    private var maxTouchDist = 0f
    private var isDraggingScroll = false
    private var isTouchDragging = false
    private var mouseDragStarted = false
    private var lastEmitMs = 0L
    private var accScrollCssX = 0.0
    private var accScrollCssY = 0.0
    private var scrollAnchorNx = 0.5
    private var scrollAnchorNy = 0.5
    private var velocityTracker: VelocityTracker? = null

    private val remoteScroller = OverScroller(context).apply {
        setFriction(ViewConfiguration.getScrollFriction() * 1.65f)
    }
    private val localPanScroller = OverScroller(context)
    private var remoteFlingActive = false
    private var localPanFlingActive = false
    private var lastRemoteFlingX = 0
    private var lastRemoteFlingY = 0
    private var lastRemoteFlingEmitMs = 0L
    private var pendingFlingCssX = 0.0
    private var pendingFlingCssY = 0.0

    private val flingTickRunnable = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) {
                stopActiveFling()
                return
            }
            var keepGoing = false
            if (localPanFlingActive) {
                if (localPanScroller.computeScrollOffset()) {
                    panX = localPanScroller.currX.toFloat()
                    panY = localPanScroller.currY.toFloat()
                    clampPanToBounds()
                    invalidate()
                    keepGoing = true
                } else {
                    localPanFlingActive = false
                }
            }
            if (remoteFlingActive) {
                if (remoteScroller.computeScrollOffset()) {
                    val cx = remoteScroller.currX
                    val cy = remoteScroller.currY
                    val dxPx = (cx - lastRemoteFlingX).toFloat()
                    val dyPx = (cy - lastRemoteFlingY).toFloat()
                    lastRemoteFlingX = cx
                    lastRemoteFlingY = cy
                    val dw = (dstRect.width() * zoomScale).coerceAtLeast(1f)
                    val dh = (dstRect.height() * zoomScale).coerceAtLeast(1f)
                    pendingFlingCssX += (dxPx / dw) * viewportW.toDouble()
                    pendingFlingCssY += (dyPx / dh) * viewportH.toDouble()
                    val now = SystemClock.uptimeMillis()
                    if (now - lastRemoteFlingEmitMs >= scrollEmitIntervalMs && (abs(pendingFlingCssX) >= 1.0 || abs(pendingFlingCssY) >= 1.0)) {
                        onScrollDelta?.invoke(scrollAnchorNx, scrollAnchorNy, pendingFlingCssX, pendingFlingCssY)
                        pendingFlingCssX = 0.0
                        pendingFlingCssY = 0.0
                        lastRemoteFlingEmitMs = now
                    }
                    // Cut off ultra-slow sub-pixel tail early so WAN uplinks never trickle 1px wheel events for 2s.
                    val remDist = hypot((remoteScroller.finalX - cx).toDouble(), (remoteScroller.finalY - cy).toDouble())
                    if (remoteScroller.currVelocity < dpF(42f) && remDist < dpF(6f)) {
                        remoteScroller.abortAnimation()
                        if (abs(pendingFlingCssX) >= 1.0 || abs(pendingFlingCssY) >= 1.0) {
                            onScrollDelta?.invoke(scrollAnchorNx, scrollAnchorNy, pendingFlingCssX, pendingFlingCssY)
                        }
                        pendingFlingCssX = 0.0
                        pendingFlingCssY = 0.0
                        remoteFlingActive = false
                    } else {
                        keepGoing = true
                    }
                } else {
                    if (abs(pendingFlingCssX) >= 1.0 || abs(pendingFlingCssY) >= 1.0) {
                        onScrollDelta?.invoke(scrollAnchorNx, scrollAnchorNy, pendingFlingCssX, pendingFlingCssY)
                    }
                    pendingFlingCssX = 0.0
                    pendingFlingCssY = 0.0
                    remoteFlingActive = false
                }
            }
            if (keepGoing) {
                postOnAnimation(this)
            }
        }
    }

    private var multiTouchOccurred = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                stopActiveFling()
                zoomAnimator?.cancel()
                cancelInFlightMouseDrag()
                isPinching = true
                isDraggingScroll = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                lastFocusX = detector.focusX
                lastFocusY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (dstRect.isEmpty) computeDstRect()
                val oldScale = zoomScale
                val newScale = (oldScale * detector.scaleFactor).coerceIn(1f, 4f)
                val fx = detector.focusX
                val fy = detector.focusY
                // Keep the exact webpage pixel under the two-finger midpoint anchored while also panning with focus motion.
                val unzoomedX = (lastFocusX - panX) / oldScale
                val unzoomedY = (lastFocusY - panY) / oldScale
                zoomScale = newScale
                panX = fx - unzoomedX * newScale
                panY = fy - unzoomedY * newScale
                lastFocusX = fx
                lastFocusY = fy
                clampPanToBounds()
                onZoomChanged?.invoke(zoomScale)
                invalidate()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isPinching = false
                if (zoomScale < 1.05f) {
                    resetZoomAnimated()
                }
            }
        },
    ).apply {
        isQuickScaleEnabled = false
    }

    fun currentZoomScale(): Float = zoomScale

    fun resetZoomAnimated() {
        stopActiveFling()
        zoomAnimator?.cancel()
        val startScale = zoomScale
        val startPanX = panX
        val startPanY = panY
        if (!ValueAnimator.areAnimatorsEnabled() ||
            (abs(startScale - 1f) < 0.005f && abs(startPanX) < 0.5f && abs(startPanY) < 0.5f)
        ) {
            zoomScale = 1f
            panX = 0f
            panY = 0f
            onZoomChanged?.invoke(1f)
            invalidate()
            return
        }
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MiloMotion.STANDARD_MS
            interpolator = MiloMotion.EASE_OUT
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                zoomScale = startScale + (1f - startScale) * t
                panX = startPanX * (1f - t)
                panY = startPanY * (1f - t)
                if (t >= 0.999f) {
                    zoomScale = 1f
                    panX = 0f
                    panY = 0f
                }
                onZoomChanged?.invoke(zoomScale)
                invalidate()
            }
            start()
        }
    }

    fun updateFrame(bitmap: Bitmap?, vpW: Int, vpH: Int) {
        if (bitmap != null && !bitmap.isRecycled) {
            currentBitmap = bitmap
        }
        if (vpW > 0) viewportW = vpW
        if (vpH > 0) viewportH = vpH
        computeDstRect()
        clampPanToBounds()
        invalidate()
    }

    fun clearBitmap() {
        currentBitmap = null
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeDstRect()
        clampPanToBounds()
        if (w > 120 && h > 160 && (w != oldw || h != oldh)) {
            onCanvasSizeChanged?.invoke(w, h)
        }
    }

    private fun computeDstRect() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val bmp = currentBitmap
        val srcW = (bmp?.width ?: viewportW).toFloat().coerceAtLeast(1f)
        val srcH = (bmp?.height ?: viewportH).toFloat().coerceAtLeast(1f)
        val srcRatio = srcW / srcH
        val dstRatio = w / h

        if (!interactive || topCropFillWidth) {
            val scale = maxOf(w / srcW, h / srcH)
            val drawW = srcW * scale
            val drawH = srcH * scale
            val left = (w - drawW) * 0.5f
            dstRect.set(left, 0f, left + drawW, drawH)
            return
        }

        if (abs(srcRatio - dstRatio) < 0.10f) {
            dstRect.set(0f, 0f, w, h)
        } else if (srcRatio > dstRatio) {
            val drawH = w / srcRatio
            val top = (h - drawH) * 0.5f
            dstRect.set(0f, top, w, top + drawH)
        } else {
            val drawW = h * srcRatio
            val left = (w - drawW) * 0.5f
            dstRect.set(left, 0f, left + drawW, h)
        }
    }

    private fun clampPanToBounds() {
        if (zoomScale <= 1.001f || dstRect.isEmpty || width <= 0 || height <= 0) {
            zoomScale = zoomScale.coerceAtLeast(1f)
            if (zoomScale <= 1.001f) {
                zoomScale = 1f
                panX = 0f
                panY = 0f
            }
            return
        }
        val vw = width.toFloat()
        val vh = height.toFloat()
        val scaledW = dstRect.width() * zoomScale
        val scaledH = dstRect.height() * zoomScale
        panX = if (scaledW <= vw) {
            (vw - scaledW) * 0.5f - dstRect.left * zoomScale
        } else {
            panX.coerceIn(vw - dstRect.right * zoomScale, -dstRect.left * zoomScale)
        }
        panY = if (scaledH <= vh) {
            (vh - scaledH) * 0.5f - dstRect.top * zoomScale
        } else {
            panY.coerceIn(vh - dstRect.bottom * zoomScale, -dstRect.top * zoomScale)
        }
    }

    private fun projectScreenPoint(x: Float, y: Float): Pair<Double, Double>? {
        if (dstRect.isEmpty) computeDstRect()
        return LiveBrowserManager.projectZoomedTouchToNormalized(
            touchX = x,
            touchY = y,
            dstLeft = dstRect.left,
            dstTop = dstRect.top,
            dstRight = dstRect.right,
            dstBottom = dstRect.bottom,
            zoomScale = zoomScale,
            panX = panX,
            panY = panY,
        )
    }

    private fun stopActiveFling() {
        remoteFlingActive = false
        localPanFlingActive = false
        pendingFlingCssX = 0.0
        pendingFlingCssY = 0.0
        remoteScroller.abortAnimation()
        localPanScroller.abortAnimation()
        removeCallbacks(flingTickRunnable)
    }

    private fun cancelInFlightMouseDrag() {
        if (mouseDragStarted) {
            mouseDragStarted = false
            val norm = projectScreenPoint(prevX, prevY) ?: (0.5 to 0.5)
            onMouseDragStream?.invoke("mouseUp", norm.first, norm.second, false)
        }
        if (isTouchDragging) {
            isTouchDragging = false
            val norm = projectScreenPoint(prevX, prevY) ?: (0.5 to 0.5)
            onTouchDragStream?.invoke("touchCancel", norm.first, norm.second)
        }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = AppStore.palette
        bgPaint.color = if (p.isDark) 0xFF212121.toInt() else 0xFFF4F4F4.toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val bmp = currentBitmap
        if (bmp != null && !bmp.isRecycled) {
            if (dstRect.isEmpty) computeDstRect()
            canvas.save()
            if (zoomScale > 1.001f || panX != 0f || panY != 0f) {
                canvas.translate(panX, panY)
                canvas.scale(zoomScale, zoomScale)
            }
            canvas.drawBitmap(bmp, null, dstRect, bmpPaint)
            canvas.restore()
        }

        if (rippleStartMs > 0L) {
            val elapsed = SystemClock.uptimeMillis() - rippleStartMs
            val dur = 240L
            if (elapsed < dur) {
                val t = elapsed.toFloat() / dur.toFloat()
                val radius = dpF(7f) + dpF(18f) * t
                val alpha = ((1f - t) * 165f).roundToInt().coerceIn(0, 255)
                rippleFillPaint.color = ColorUtils.setAlphaComponent(p.accent, (alpha * 0.22f).roundToInt().coerceIn(0, 255))
                rippleStrokePaint.color = ColorUtils.setAlphaComponent(p.accent, alpha)
                canvas.drawCircle(rippleX, rippleY, radius, rippleFillPaint)
                canvas.drawCircle(rippleX, rippleY, radius, rippleStrokePaint)
                postInvalidateOnAnimation()
            } else {
                rippleStartMs = 0L
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                onPreviewClick?.invoke()
            }
            return true
        }
        if (!controlEnabled) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                onWatchOnlyTap?.invoke()
            }
            return true
        }

        // Always feed two-finger pinch-to-zoom detector first!
        scaleDetector.onTouchEvent(event)
        if (event.pointerCount >= 2 || isPinching || scaleDetector.isInProgress) {
            multiTouchOccurred = true
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                stopActiveFling()
                cancelInFlightMouseDrag()
                activePointerId = MotionEvent.INVALID_POINTER_ID
                isDraggingScroll = false
                recycleVelocityTracker()
            }
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                isPinching = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouchOccurred = false
                parent?.requestDisallowInterceptTouchEvent(true)
                stopActiveFling()
                zoomAnimator?.cancel()
                onBeforeTouchDown?.invoke()
                if (dstRect.isEmpty) computeDstRect()
                activePointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                prevX = event.x
                prevY = event.y
                maxTouchDist = 0f
                isDraggingScroll = false
                isTouchDragging = false
                mouseDragStarted = false
                accScrollCssX = 0.0
                accScrollCssY = 0.0
                // Allow the very first drag frame past touchSlop to dispatch at 0ms with zero timer lag!
                lastEmitMs = 0L
                val anchor = projectScreenPoint(event.x, event.y)
                if (anchor != null) {
                    scrollAnchorNx = anchor.first
                    scrollAnchorNy = anchor.second
                }
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val pIdx = event.findPointerIndex(activePointerId)
                if (pIdx < 0) return true
                velocityTracker?.addMovement(event)
                val x = event.getX(pIdx)
                val y = event.getY(pIdx)
                val distFromDown = hypot((x - downX).toDouble(), (y - downY).toDouble()).toFloat()
                if (distFromDown > maxTouchDist) maxTouchDist = distFromDown

                if (selectDragMode) {
                    if (!mouseDragStarted && maxTouchDist >= touchSlop) {
                        mouseDragStarted = true
                        onMouseDragStream?.invoke("mouseDown", scrollAnchorNx, scrollAnchorNy, false)
                    }
                    val now = SystemClock.uptimeMillis()
                    if (mouseDragStarted && now - lastEmitMs >= 16L && hypot((x - prevX).toDouble(), (y - prevY).toDouble()) >= 1.5) {
                        val norm = projectScreenPoint(x, y)
                        if (norm != null) {
                            onMouseDragStream?.invoke("mouseMove", norm.first, norm.second, false)
                            prevX = x
                            prevY = y
                            lastEmitMs = now
                        }
                    }
                    return true
                }

                // Normal silky browse/scroll + horizontal CAPTCHA slider drag mode
                val dx = x - prevX
                val dy = y - prevY
                if (!isDraggingScroll && !isTouchDragging && maxTouchDist >= touchSlop) {
                    val totalDx = abs(x - downX)
                    val totalDy = abs(y - downY)
                    if (zoomScale <= 1.01f && onTouchDragStream != null && totalDx >= touchSlop && totalDx > totalDy * 1.5f) {
                        isTouchDragging = true
                        onTouchDragStream?.invoke("touchStart", scrollAnchorNx, scrollAnchorNy)
                        projectScreenPoint(x, y)?.let { norm ->
                            onTouchDragStream?.invoke("touchMove", norm.first, norm.second)
                        }
                        prevX = x
                        prevY = y
                        lastEmitMs = SystemClock.uptimeMillis()
                        return true
                    }
                    isDraggingScroll = true
                }
                if (isTouchDragging) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastEmitMs >= 16L && hypot((x - prevX).toDouble(), (y - prevY).toDouble()) >= 1.2) {
                        val norm = projectScreenPoint(x, y)
                        if (norm != null) {
                            onTouchDragStream?.invoke("touchMove", norm.first, norm.second)
                            prevX = x
                            prevY = y
                            lastEmitMs = now
                        }
                    }
                    return true
                }
                prevX = x
                prevY = y
                if (isDraggingScroll) {
                    var remDx = dx
                    var remDy = dy
                    if (zoomScale > 1.01f) {
                        val oldPanX = panX
                        val oldPanY = panY
                        panX += dx
                        panY += dy
                        clampPanToBounds()
                        remDx = dx - (panX - oldPanX)
                        remDy = dy - (panY - oldPanY)
                        invalidate()
                    }
                    // At 1.0x zoom (or when zoomed pan hits vertical edge), stream 60Hz mouseWheel CSS deltas.
                    if (zoomScale <= 1.01f || abs(remDy) > 0.5f) {
                        val dw = (dstRect.width() * zoomScale).coerceAtLeast(1f)
                        val dh = (dstRect.height() * zoomScale).coerceAtLeast(1f)
                        if (zoomScale <= 1.01f) {
                            accScrollCssX += -(remDx / dw) * viewportW.toDouble()
                        }
                        accScrollCssY += -(remDy / dh) * viewportH.toDouble()
                        val now = SystemClock.uptimeMillis()
                        if (now - lastEmitMs >= scrollEmitIntervalMs && (abs(accScrollCssX) >= 0.8 || abs(accScrollCssY) >= 0.8)) {
                            onScrollDelta?.invoke(scrollAnchorNx, scrollAnchorNy, accScrollCssX, accScrollCssY)
                            accScrollCssX = 0.0
                            accScrollCssY = 0.0
                            lastEmitMs = now
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val pIdx = event.findPointerIndex(activePointerId)
                val upX = if (pIdx >= 0) event.getX(pIdx) else prevX
                val upY = if (pIdx >= 0) event.getY(pIdx) else prevY
                activePointerId = MotionEvent.INVALID_POINTER_ID
                val distFromDown = hypot((upX - downX).toDouble(), (upY - downY).toDouble()).toFloat()
                if (distFromDown > maxTouchDist) maxTouchDist = distFromDown
                val wasTap = !multiTouchOccurred && maxTouchDist < touchSlop
                multiTouchOccurred = false

                if (selectDragMode) {
                    if (mouseDragStarted) {
                        mouseDragStarted = false
                        val norm = projectScreenPoint(upX, upY) ?: (scrollAnchorNx to scrollAnchorNy)
                        onMouseDragStream?.invoke("mouseUp", norm.first, norm.second, false)
                    } else if (wasTap) {
                        val norm = projectScreenPoint(upX, upY)
                        if (norm != null) {
                            rippleX = upX
                            rippleY = upY
                            rippleStartMs = SystemClock.uptimeMillis()
                            invalidate()
                            onTapAt?.invoke(norm.first, norm.second)
                        }
                    }
                    recycleVelocityTracker()
                    return true
                }

                if (isTouchDragging) {
                    isTouchDragging = false
                    val norm = projectScreenPoint(upX, upY) ?: (scrollAnchorNx to scrollAnchorNy)
                    onTouchDragStream?.invoke("touchEnd", norm.first, norm.second)
                    recycleVelocityTracker()
                    return true
                }

                if (isDraggingScroll) {
                    isDraggingScroll = false
                    // Flush any accumulated sub-pixel drag delta immediately
                    if (abs(accScrollCssX) >= 0.5 || abs(accScrollCssY) >= 0.5) {
                        onScrollDelta?.invoke(scrollAnchorNx, scrollAnchorNy, accScrollCssX, accScrollCssY)
                        accScrollCssX = 0.0
                        accScrollCssY = 0.0
                    }
                    val vt = velocityTracker
                    if (vt != null) {
                        vt.addMovement(event)
                        vt.computeCurrentVelocity(1000, maxFlingVelocity)
                        val vx = vt.xVelocity
                        val vy = vt.yVelocity
                        if (zoomScale > 1.01f && (abs(vx) >= minFlingVelocity || abs(vy) >= minFlingVelocity)) {
                            val vw = width.toFloat()
                            val vh = height.toFloat()
                            val minPX = (vw - dstRect.right * zoomScale).roundToInt().coerceAtMost(0)
                            val maxPX = (-dstRect.left * zoomScale).roundToInt().coerceAtLeast(minPX)
                            val minPY = (vh - dstRect.bottom * zoomScale).roundToInt().coerceAtMost(0)
                            val maxPY = (-dstRect.top * zoomScale).roundToInt().coerceAtLeast(minPY)
                            localPanScroller.fling(
                                panX.roundToInt(),
                                panY.roundToInt(),
                                vx.roundToInt(),
                                vy.roundToInt(),
                                minPX,
                                maxPX,
                                minPY,
                                maxPY,
                            )
                            localPanFlingActive = true
                            postOnAnimation(flingTickRunnable)
                        } else if (zoomScale <= 1.01f && (abs(vx) >= minFlingVelocity || abs(vy) >= minFlingVelocity)) {
                            // Native Android OverScroller inertial fling -> smooth 60Hz decaying mouseWheel stream!
                            lastRemoteFlingX = 0
                            lastRemoteFlingY = 0
                            pendingFlingCssX = 0.0
                            pendingFlingCssY = 0.0
                            lastRemoteFlingEmitMs = SystemClock.uptimeMillis()
                            remoteScroller.fling(
                                0,
                                0,
                                (-vx).roundToInt(),
                                (-vy).roundToInt(),
                                -250_000,
                                250_000,
                                -250_000,
                                250_000,
                            )
                            remoteFlingActive = true
                            postOnAnimation(flingTickRunnable)
                        }
                    }
                    recycleVelocityTracker()
                    return true
                }

                // Clean single tap -> inverse-project through zoom/pan matrix for 1:1 pixel accuracy!
                recycleVelocityTracker()
                if (wasTap) {
                    val norm = projectScreenPoint(upX, upY)
                    if (norm != null) {
                        rippleX = upX
                        rippleY = upY
                        rippleStartMs = SystemClock.uptimeMillis()
                        invalidate()
                        onTapAt?.invoke(norm.first, norm.second)
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                isDraggingScroll = false
                isPinching = false
                cancelInFlightMouseDrag()
                recycleVelocityTracker()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopActiveFling()
        zoomAnimator?.cancel()
        cancelInFlightMouseDrag()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        isDraggingScroll = false
        isTouchDragging = false
        isPinching = false
        mouseDragStarted = false
        recycleVelocityTracker()
        rippleStartMs = 0L
    }
}

/**
 * Muse-style in-chat live portrait browser card pushed directly into BotChatDetailView bubbles.
 *
 * Includes 3-tier automatic & manual card retraction:
 * 1. Auto-retracts to a compact 1-line capsule after 2.5 minutes of inactivity.
 * 2. Auto-retracts older cards immediately when the user sends a newer message or Bot pushes a newer card.
 * 3. Manual "收起 ▴" / "展开 ▾" toggle + subtle close ("×") without triggering a fake login prompt.
 */
class InlineBrowserTakeoverCardView(
    context: Context,
    private val convId: String,
    private val bubbleId: String,
    private val bubbleCreatedAtMs: Long,
    private val isLatestBrowserCard: Boolean,
    private val hasNewerMessagesAfter: Boolean,
    private val card: BotTakeoverCard,
    private val botName: String = "Milo",
    private val onResolve: () -> Unit,
    private val onDismiss: () -> Unit,
) : LinearLayout(context) {

    private val sessionId = LiveBrowserManager.normalizeSessionId(card.sessionId.ifBlank { convId })
    private var subToken: String? = null
    private var latestUrl: String = card.pageUrl
    private var latestTitle: String = card.pageTitle
    private var isCollapsed: Boolean = LiveBrowserManager.isBubbleCollapsed(
        bubbleId = bubbleId,
        isResolved = card.isResolved,
        bubbleCreatedAtMs = bubbleCreatedAtMs,
        isLatestBrowserCard = isLatestBrowserCard,
        hasNewerMessagesAfter = hasNewerMessagesAfter,
        sessionId = sessionId,
    )

    private var hostBadge: TextView? = null
    private var canvasView: LiveBrowserCanvasView? = null
    private var loadingHint: TextView? = null

    private val idleRetractRunnable = Runnable {
        if (!isAttachedToWindow || card.isResolved || isCollapsed) return@Runnable
        if (LiveBrowserManager.isFullscreenActive(sessionId)) {
            scheduleIdleCheck()
            return@Runnable
        }
        val rem = LiveBrowserManager.remainingIdleMs(bubbleId, bubbleCreatedAtMs)
        if (rem <= 500L) {
            LiveBrowserManager.collapseBubble(bubbleId)
            applyCollapsedState(collapsed = true, animated = true)
        } else {
            postDelayed(this.idleRetractRunnableRef(), rem.coerceIn(500L, LiveBrowserManager.IDLE_COLLAPSE_TIMEOUT_MS))
        }
    }

    private fun idleRetractRunnableRef(): Runnable = idleRetractRunnable

    private val streamListener = object : LiveBrowserManager.Listener {
        override fun onFrameUpdated(frame: LiveBrowserManager.LiveBrowserFrame) {
            if (frame.pageUrl.isNotBlank()) latestUrl = frame.pageUrl
            if (frame.pageTitle.isNotBlank()) latestTitle = frame.pageTitle
            val nextHost = LiveBrowserManager.displayHost(latestUrl.ifBlank { card.hostName })
            hostBadge?.let { badge ->
                if (badge.text?.toString() != nextHost) {
                    badge.text = nextHost
                }
            }
            if (!LiveBrowserManager.isFullscreenActive(sessionId)) {
                canvasView?.updateFrame(frame.bitmap, frame.viewportWidth, frame.viewportHeight)
            }
            if (frame.bitmap != null && loadingHint?.visibility != View.GONE) {
                loadingHint?.visibility = View.GONE
            }
        }

        override fun onError(message: String) {
            loadingHint?.text = message
            loadingHint?.visibility = View.VISIBLE
        }
    }

    init {
        orientation = VERTICAL
        rebuildUI()
    }

    private fun rebuildUI() {
        removeAllViews()
        hostBadge = null
        canvasView = null
        loadingHint = null

        val p = AppStore.palette
        if (card.isResolved) {
            setPadding(dp(11f), dp(9f), dp(11f), dp(9f))
            background = roundedBg(p.bgElevated, dpF(12f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(
                View(context).apply { background = roundedBg(p.success, dpF(3.5f)) },
                LayoutParams(dp(7f), dp(7f)).apply { marginEnd = dp(7f) },
            )
            row.addView(
                TextView(context).apply {
                    val host = LiveBrowserManager.displayHost(latestUrl.ifBlank { card.hostName })
                    text = L("✓ 浏览器任务已结束 · $host", "✓ Browser task finished · $host")
                    textSize = 12f
                    typeface = fontMedium
                    setTextColor(p.textSecondary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            return
        }

        if (isCollapsed) {
            setPadding(dp(11f), dp(8f), dp(8f), dp(8f))
            background = roundedBg(p.bgElevated, dpF(13f), dp(0.5f).coerceAtLeast(1), p.borderStrong)

            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(38f)
                contentDescription = L("已收起的浏览器卡片，点按展开", "Collapsed browser card, tap to expand")
                setOnClickListener {
                    LiveBrowserManager.expandBubble(bubbleId)
                    applyCollapsedState(collapsed = false, animated = true)
                }
            }
            row.addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(AppIcon.GLOBE, p.textSecondary, dpF(1.8f)))
                },
                LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(8f) },
            )
            val textCol = LinearLayout(context).apply { orientation = VERTICAL }
            textCol.addView(
                TextView(context).apply {
                    text = MiloL10n.localize(card.title).ifBlank { L("应用内浏览器", "In-App Browser") }
                    textSize = 12.5f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            textCol.addView(
                TextView(context).apply {
                    val host = LiveBrowserManager.displayHost(latestUrl.ifBlank { card.hostName })
                    text = L("已收起 · $host · 点按恢复", "Collapsed · $host · Tap to restore")
                    textSize = 11f
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            row.addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) })

            val expandChip = TextView(context).apply {
                text = L("展开 ▾", "Expand ▾")
                textSize = 11.5f
                typeface = fontSemibold
                gravity = Gravity.CENTER
                setTextColor(p.textPrimary)
                minimumHeight = dp(34f)
                setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                background = roundedBg(p.bgSurface, dpF(9f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                setOnClickListener {
                    LiveBrowserManager.expandBubble(bubbleId)
                    applyCollapsedState(collapsed = false, animated = true)
                }
            }
            row.addView(expandChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4f) })

            val closeBtn = FrameLayout(context).apply {
                minimumWidth = dp(36f)
                minimumHeight = dp(36f)
                contentDescription = L("关闭此浏览器卡片", "Close browser card")
                addView(
                    ImageView(context).apply {
                        setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textMuted, dpF(1.8f)))
                    },
                    FrameLayout.LayoutParams(dp(14f), dp(14f), Gravity.CENTER),
                )
                setOnClickListener {
                    detachLiveStream()
                    LiveBrowserManager.clearBubbleFoldState(bubbleId)
                    onDismiss()
                }
            }
            row.addView(closeBtn, LayoutParams(dp(36f), dp(36f)))
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            return
        }

        // Expanded Muse-style live preview card
        setPadding(dp(11f), dp(10f), dp(11f), dp(10f))
        background = roundedBg(p.bgElevated, dpF(15f), dp(0.5f).coerceAtLeast(1), p.borderStrong)

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            View(context).apply {
                background = roundedBg(p.accent, dpF(3.5f))
            },
            LayoutParams(dp(7f), dp(7f)).apply { marginEnd = dp(6f) },
        )
        header.addView(
            TextView(context).apply {
                text = MiloL10n.localize(card.title).ifBlank { L("应用内浏览器", "In-App Browser") }
                textSize = 13f
                typeface = fontSemibold
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        val badge = TextView(context).apply {
            text = LiveBrowserManager.displayHost(latestUrl.ifBlank { card.hostName })
            textSize = 11f
            typeface = fontMedium
            setTextColor(p.textSecondary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
            background = roundedBg(p.bgSurface, dpF(8f), dp(0.5f).coerceAtLeast(1), p.border)
        }
        hostBadge = badge
        header.addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(5f) })

        val foldBtn = TextView(context).apply {
            text = L("收起 ▴", "Collapse ▴")
            textSize = 11f
            typeface = fontMedium
            gravity = Gravity.CENTER
            setTextColor(p.textMuted)
            minimumHeight = dp(32f)
            setPadding(dp(8f), dp(4f), dp(6f), dp(4f))
            setOnClickListener {
                LiveBrowserManager.collapseBubble(bubbleId)
                applyCollapsedState(collapsed = true, animated = true)
            }
        }
        header.addView(foldBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(2f) })
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        if (card.detail.isNotBlank()) {
            addView(
                TextView(context).apply {
                    text = MiloL10n.localize(card.detail)
                    textSize = 11.5f
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
            )
        }

        if (card.previewBase64.isNotBlank()) {
            LiveBrowserManager.seedPosterIfNeeded(
                sessionId = sessionId,
                previewBase64 = card.previewBase64,
                pageUrl = card.pageUrl,
                pageTitle = card.pageTitle,
                viewportMode = card.viewportMode,
                viewportWidth = card.viewportWidth,
                viewportHeight = card.viewportHeight,
            )
        }

        val previewFrame = FrameLayout(context).apply {
            clipToOutline = true
            background = roundedBg(if (p.isDark) Color.parseColor("#181818") else Color.parseColor("#F4F4F4"), dpF(13f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
            contentDescription = L("实时浏览器画面，轻点打开浏览器", "Live browser preview, tap to open")
        }

        val canvas = LiveBrowserCanvasView(context, interactive = true, topCropFillWidth = true).apply {
            controlEnabled = true
            scrollEmitIntervalMs = 16L
            onTapAt = { nx, ny ->
                LiveBrowserManager.touchBubbleInteraction(bubbleId)
                LiveBrowserManager.sendInput(sessionId, "tap", x = nx, y = ny) { st ->
                    val fk = st?.focusedInputKind.orEmpty().lowercase()
                    if (fk.isNotBlank() && fk != "iframe") {
                        openFullScreen(initialFocusedKind = fk)
                    }
                }
            }
            onScrollDelta = { nx, ny, dxCss, dyCss ->
                LiveBrowserManager.touchBubbleInteraction(bubbleId)
                LiveBrowserManager.sendInput(sessionId, "scroll", x = nx, y = ny, deltaX = dxCss, deltaY = dyCss)
            }
            onTouchDragStream = { action, nx, ny ->
                LiveBrowserManager.touchBubbleInteraction(bubbleId)
                LiveBrowserManager.sendInput(sessionId, action, x = nx, y = ny)
            }
            onPreviewClick = { openFullScreen() }
        }
        canvasView = canvas
        previewFrame.addView(canvas, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val hint = TextView(context).apply {
            text = L("正在准备实时画面…", "Preparing live view…")
            textSize = 12f
            typeface = fontMedium
            setTextColor(p.textSecondary)
            gravity = Gravity.CENTER
        }
        loadingHint = hint
        previewFrame.addView(hint, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val expandPill = TextView(context).apply {
            text = L("打开浏览器 ↗", "Open Browser ↗")
            textSize = 12.5f
            typeface = fontSemibold
            setTextColor(Color.WHITE)
            setPadding(dp(14f), dp(7.5f), dp(14f), dp(7.5f))
            background = roundedBg(Color.argb(215, 26, 26, 26), dpF(18f))
            contentDescription = L("全屏打开浏览器", "Open browser full screen")
            setOnClickListener {
                openFullScreen()
            }
        }
        previewFrame.addView(
            expandPill,
            FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(10f)
                bottomMargin = dp(10f)
            },
        )

        LiveBrowserManager.latestFrame(sessionId)?.let { cached ->
            canvas.updateFrame(cached.bitmap, cached.viewportWidth, cached.viewportHeight)
            if (cached.bitmap != null) hint.visibility = View.GONE
        }

        addView(
            previewFrame,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(296f)).apply { topMargin = dp(8f) },
        )

        val btnRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val takeBtn = TextView(context).apply {
            text = L("接管", "Take Over")
            textSize = 13f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(p.onAccent)
            minimumHeight = dp(42f)
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            background = roundedBg(p.accent, dpF(21f))
            setOnClickListener {
                openFullScreen()
            }
        }
        val handBackBtn = TextView(context).apply {
            text = L("交回给 $botName", "Hand Back to $botName")
            textSize = 12.5f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(p.textPrimary)
            minimumHeight = dp(42f)
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            background = roundedBg(p.bgSurface, dpF(21f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
            setOnClickListener {
                detachLiveStream()
                LiveBrowserManager.recordRecentSite(context, latestUrl)
                LiveBrowserManager.clearBubbleFoldState(bubbleId)
                onResolve()
            }
        }
        btnRow.addView(takeBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
        btnRow.addView(handBackBtn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(btnRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
    }

    private fun applyCollapsedState(collapsed: Boolean, animated: Boolean) {
        if (isCollapsed == collapsed) return
        isCollapsed = collapsed
        if (collapsed) {
            detachLiveStream()
            removeCallbacks(idleRetractRunnable)
        }
        rebuildUI()
        if (!collapsed && isAttachedToWindow && !card.isResolved) {
            attachLiveStream()
            scheduleIdleCheck()
        }
        if (animated && !isReduceMotionEnabled(context)) {
            alpha = 0.65f
            animate().alpha(1f).setDuration(170L).start()
        }
    }

    private fun attachLiveStream() {
        if (card.isResolved || isCollapsed || subToken != null) return
        subToken = LiveBrowserManager.attach(
            sessionId = sessionId,
            mode = "inline",
            url = card.pageUrl,
            viewportMode = card.viewportMode.ifBlank { "MOBILE" },
            width = card.viewportWidth.coerceAtLeast(360),
            height = card.viewportHeight.coerceAtLeast(640),
            listener = streamListener,
        )
    }

    private fun detachLiveStream() {
        LiveBrowserManager.detach(subToken)
        subToken = null
    }

    private fun scheduleIdleCheck() {
        removeCallbacks(idleRetractRunnable)
        if (card.isResolved || isCollapsed || !isAttachedToWindow) return
        val rem = LiveBrowserManager.remainingIdleMs(bubbleId, bubbleCreatedAtMs)
        postDelayed(idleRetractRunnable, rem.coerceIn(1000L, LiveBrowserManager.IDLE_COLLAPSE_TIMEOUT_MS))
    }

    private fun openFullScreen(initialFocusedKind: String = "") {
        LiveBrowserManager.touchBubbleInteraction(bubbleId)
        LiveBrowserTakeoverSheet.show(
            context = context,
            sessionId = sessionId,
            convId = convId,
            bubbleId = bubbleId,
            botName = botName,
            title = card.title,
            hostName = card.hostName,
            initialUrl = latestUrl.ifBlank { card.pageUrl },
            initialControlMode = "USER",
            initialFocusedInputKind = initialFocusedKind,
            onResolveTakeover = {
                LiveBrowserManager.recordRecentSite(context, latestUrl)
            },
            onStopTask = {
                detachLiveStream()
                LiveBrowserManager.clearBubbleFoldState(bubbleId)
                onDismiss()
            },
            onSheetDismissed = {
                LiveBrowserManager.latestFrame(sessionId)?.let { latest ->
                    canvasView?.updateFrame(latest.bitmap, latest.viewportWidth, latest.viewportHeight)
                    if (latest.bitmap != null) loadingHint?.visibility = View.GONE
                }
            },
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!card.isResolved && !isCollapsed) {
            attachLiveStream()
            scheduleIdleCheck()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(idleRetractRunnable)
        detachLiveStream()
    }
}

/**
 * Full-screen Muse-standard in-app live browser:
 * - Clean single-row header: `✕` | `全由你掌控` / `正在接管控制权…` / `应用内浏览器` + domain | Blue `交回` pill | `•••` menu
 * - Inline editable URL bar (`←` `→` `网址` `↻`) when in control; auto-collapses when handed back (`交回`)
 * - 100% edge-to-edge full-bleed viewport with 1:1 native touch streaming (native 60fps scroll, fling, sliders, taps)
 * - Invisible native IME bridge: tapping webpage inputs opens Gboard directly below the webpage with ZERO extra input bar
 * - Seamless `接管` <-> `交回` watch-only toggle with floating `[Bot名]正在使用浏览器 | 接管` bottom capsule
 * - `•••` menu with `分享链接`, `私密填密码`, `存二维码到相册`, `切换电脑版/手机版`, and destructive `停止任务` confirmation modal
 */
object LiveBrowserTakeoverSheet {

    fun show(
        context: Context,
        sessionId: String,
        convId: String = "",
        bubbleId: String = "",
        botName: String = "Milo",
        title: String = "",
        hostName: String = "",
        initialUrl: String = "",
        initialControlMode: String = "USER",
        initialFocusedInputKind: String = "",
        onResolveTakeover: (() -> Unit)? = null,
        onStopTask: (() -> Unit)? = null,
        onSheetDismissed: (() -> Unit)? = null,
    ) {
        val sid = LiveBrowserManager.normalizeSessionId(sessionId)
        val displayBot = botName.trim().ifEmpty { "Milo" }
        LiveBrowserManager.markFullscreenActive(sid, true)
        MiloRemoteClient.refreshRttPingAsync()
        if (MiloRemoteClient.currentTransportKind() == com.nexusai.app.runtime.TransportKind.RELAY) {
            MiloRemoteClient.triggerFasterRouteCheck()
        }
        if (bubbleId.isNotBlank()) LiveBrowserManager.touchBubbleInteraction(bubbleId)

        val p = AppStore.palette
        val accentColor = p.accent
        val onAccentColor = p.onAccent
        val dangerColor = p.danger
        val chromeBg = p.bgSurface
        val surfacePillBg = p.bgElevated
        val borderTint = p.borderStrong

        val dialog = ComponentDialog(context, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(false)

        var subToken: String? = null
        var currentViewportMode = "MOBILE"
        var controlMode = if (initialControlMode.equals("BOT", ignoreCase = true)) "BOT" else "USER"
        var isTakingOver = (controlMode == "USER")
        var currentUrl = initialUrl
        var hasAttached = false
        var lastSyncedCanvasW = 0
        var lastSyncedCanvasH = 0
        var isDismissing = false
        var handedBackOnce = false

        // Direct invisible IME sync state
        var lastSyncedImeText = ""
        var suppressImeWatcher = false
        var lastFocusedKind = ""
        var detectedQrText = ""

        val root = FrameLayout(context).apply {
            setBackgroundColor(chromeBg)
        }
        val mainColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(chromeBg)
        }
        root.addView(mainColumn, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val progressBar = LiveBrowserProgressBar(context)

        fun dismissSmoothly(afterDismiss: (() -> Unit)? = null) {
            if (isDismissing) return
            isDismissing = true
            if (isReduceMotionEnabled(context)) {
                dialog.dismiss()
                afterDismiss?.invoke()
                return
            }
            root.animate()
                .alpha(0f)
                .scaleX(0.96f)
                .scaleY(0.96f)
                .translationY(context.dpF(18f))
                .setDuration(MiloMotion.QUICK_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .withEndAction {
                    dialog.dismiss()
                    afterDismiss?.invoke()
                }
                .start()
        }

        // === ROW 1: Muse Top Header Bar ===
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12f), context.dp(8f), context.dp(12f), context.dp(8f))
            setBackgroundColor(chromeBg)
        }

        fun makeCircleIconBtn(icon: AppIcon, desc: String, onTap: () -> Unit): FrameLayout =
            FrameLayout(context).apply {
                contentDescription = desc
                minimumWidth = context.dp(40f)
                minimumHeight = context.dp(40f)
                background = roundedBg(surfacePillBg, context.dpF(20f), context.dp(0.5f).coerceAtLeast(1), borderTint)
                addView(
                    ImageView(context).apply {
                        setImageDrawable(AppIconDrawable(icon, p.textPrimary, context.dpF(1.9f)))
                    },
                    FrameLayout.LayoutParams(context.dp(18f), context.dp(18f), Gravity.CENTER),
                )
                setOnClickListener {
                    onTap()
                }
            }

        val closeBtn = makeCircleIconBtn(AppIcon.CLOSE, L("返回对话", "Back to chat")) {
            dismissSmoothly()
        }

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headerTitle = TextView(context).apply {
            text = if (controlMode == "USER") L("正在接管控制权…", "Taking control…") else L("应用内浏览器", "In-App Browser")
            textSize = 15.5f
            typeface = fontSemibold
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val headerSubtitle = TextView(context).apply {
            textSize = 11.5f
            typeface = fontRegular
            setTextColor(p.textMuted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        titleCol.addView(headerTitle)
        titleCol.addView(headerSubtitle)

        val handBackPill = TextView(context).apply {
            text = L("交回", "Hand Back")
            textSize = 13.5f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(onAccentColor)
            minimumHeight = context.dp(36f)
            setPadding(context.dp(16f), context.dp(7f), context.dp(16f), context.dp(7f))
            background = roundedBg(accentColor, context.dpF(18f))
            contentDescription = L("交回控制权给 $displayBot", "Hand control back to $displayBot")
        }

        val moreBtn = makeCircleIconBtn(AppIcon.MORE_DOTS, L("更多操作", "More actions")) {
            // Wired below once overflow menu helper is declared
        }

        topBar.addView(closeBtn, LinearLayout.LayoutParams(context.dp(40f), context.dp(40f)).apply { marginEnd = context.dp(10f) })
        topBar.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8f) })
        topBar.addView(handBackPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(36f)).apply { marginEnd = context.dp(8f) })
        topBar.addView(moreBtn, LinearLayout.LayoutParams(context.dp(40f), context.dp(40f)))
        mainColumn.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // === ROW 2: Muse Inline Address & Navigation Bar (ONLY shown in USER control mode) ===
        val navBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(8f), context.dp(2f), context.dp(8f), context.dp(10f))
            setBackgroundColor(chromeBg)
        }

        fun makeNavArrowBtn(icon: AppIcon, desc: String, rot: Float = 0f, onTap: () -> Unit): FrameLayout =
            FrameLayout(context).apply {
                contentDescription = desc
                minimumWidth = context.dp(38f)
                minimumHeight = context.dp(38f)
                addView(
                    ImageView(context).apply {
                        setImageDrawable(AppIconDrawable(icon, p.textPrimary, context.dpF(1.85f)))
                        rotation = rot
                    },
                    FrameLayout.LayoutParams(context.dp(18f), context.dp(18f), Gravity.CENTER),
                )
                setOnClickListener {
                    onTap()
                }
            }

        val backBtn = makeNavArrowBtn(AppIcon.ARROW_LEFT, L("后退", "Back")) {
            progressBar.pulseStart()
            LiveBrowserManager.sendInput(sid, "back")
        }.apply { alpha = 0.32f }

        val forwardBtn = makeNavArrowBtn(AppIcon.ARROW_LEFT, L("前进", "Forward"), rot = 180f) {
            progressBar.pulseStart()
            LiveBrowserManager.sendInput(sid, "forward")
        }.apply { alpha = 0.32f }

        val urlInput = EditText(context).apply {
            hint = L("网址", "URL")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = fontRegular
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setSingleLine(true)
            setSelectAllOnFocus(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            minimumHeight = context.dp(40f)
            setPadding(context.dp(14f), context.dp(8f), context.dp(14f), context.dp(8f))
            background = roundedBg(surfacePillBg, context.dpF(12f), context.dp(0.5f).coerceAtLeast(1), borderTint)
            disableHandwritingPopup(this)
            if (!LiveBrowserManager.isBlankPageUrl(currentUrl)) {
                setText(currentUrl)
            }
        }

        val reloadBtn = makeNavArrowBtn(AppIcon.REFRESH, L("刷新", "Reload")) {
            progressBar.pulseStart()
            LiveBrowserManager.sendInput(sid, "reload")
        }

        navBar.addView(backBtn, LinearLayout.LayoutParams(context.dp(38f), context.dp(38f)))
        navBar.addView(forwardBtn, LinearLayout.LayoutParams(context.dp(38f), context.dp(38f)).apply { marginEnd = context.dp(4f) })
        navBar.addView(urlInput, LinearLayout.LayoutParams(0, context.dp(40f), 1f).apply { marginEnd = context.dp(4f) })
        navBar.addView(reloadBtn, LinearLayout.LayoutParams(context.dp(38f), context.dp(38f)))
        mainColumn.addView(navBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // === MAIN FULL-BLEED VIEWPORT ===
        val viewportContainer = FrameLayout(context).apply {
            setBackgroundColor(if (p.isDark) Color.parseColor("#212121") else Color.parseColor("#F4F4F4"))
        }

        // Invisible 2px direct native IME bridge — pops Gboard directly over the webpage with zero extra bar!
        val imeInput = LiveBrowserImeEditText(context).apply {
            alpha = 0.01f
            isFocusable = true
            isFocusableInTouchMode = true
            background = null
            setTextColor(Color.TRANSPARENT)
            setHintTextColor(Color.TRANSPARENT)
            isCursorVisible = false
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            disableHandwritingPopup(this)
        }
        viewportContainer.addView(imeInput, FrameLayout.LayoutParams(2, 2, Gravity.TOP or Gravity.START))

        fun resetImeBufferSilently() {
            suppressImeWatcher = true
            val isNumericOnly = (imeInput.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER ||
                (imeInput.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE
            val seed = if (isNumericOnly) "" else LiveBrowserManager.IME_SENTINEL
            imeInput.setText(seed)
            val actual = imeInput.text?.toString().orEmpty()
            lastSyncedImeText = actual
            if (actual.isNotEmpty()) {
                imeInput.setSelection(actual.length)
            }
            suppressImeWatcher = false
        }

        fun applyImeInputTypeForKind(kind: String) {
            val desired = when (kind.lowercase()) {
                "password" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                "email" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                "number" -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                "tel" -> InputType.TYPE_CLASS_PHONE
                "url" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (imeInput.inputType != desired) {
                suppressImeWatcher = true
                imeInput.inputType = desired
                imeInput.imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                suppressImeWatcher = false
            }
        }

        fun openWebKeyboard(kind: String, resetBuffer: Boolean = true) {
            if (controlMode != "USER" || urlInput.hasFocus()) return
            applyImeInputTypeForKind(kind)
            if (resetBuffer) {
                resetImeBufferSilently()
            }
            imeInput.requestFocus()
            showSoftKeyboard(context, imeInput)
        }

        fun dispatchWebEnterSubmit() {
            if (controlMode != "USER") return
            val curr = imeInput.text?.toString().orEmpty()
            val (bksp, added) = LiveBrowserManager.computeImeDelta(lastSyncedImeText, curr)
            if (bksp > 0) {
                LiveBrowserManager.sendInput(sid, "key", key = "Backspace", repeat = bksp)
            }
            if (added.isNotEmpty()) {
                LiveBrowserManager.sendInput(sid, "text", text = added)
            }
            progressBar.pulseStart()
            LiveBrowserManager.sendInput(sid, "key", key = "Enter")
            resetImeBufferSilently()
        }

        imeInput.onEmptyBackspace = {
            if (controlMode == "USER") {
                LiveBrowserManager.sendInput(sid, "key", key = "Backspace")
                resetImeBufferSilently()
            }
        }
        imeInput.onEnterKey = {
            dispatchWebEnterSubmit()
        }
        imeInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (suppressImeWatcher || s == null || controlMode != "USER") return
                val compStart = BaseInputConnection.getComposingSpanStart(s)
                val compEnd = BaseInputConnection.getComposingSpanEnd(s)
                if (compStart != -1 && compEnd != -1 && compStart != compEnd) {
                    return
                }
                val curr = s.toString()
                val (backspaces, added) = LiveBrowserManager.computeImeDelta(lastSyncedImeText, curr)
                if (backspaces > 0) {
                    LiveBrowserManager.sendInput(sid, "key", key = "Backspace", repeat = backspaces)
                }
                if (added.isNotEmpty()) {
                    if (added.contains('\n') || added.contains('\r')) {
                        val normalized = added.replace("\r\n", "\n").replace('\r', '\n')
                        val parts = normalized.split('\n')
                        for (i in parts.indices) {
                            if (parts[i].isNotEmpty()) {
                                LiveBrowserManager.sendInput(sid, "text", text = parts[i])
                            }
                            if (i < parts.lastIndex) {
                                progressBar.pulseStart()
                                LiveBrowserManager.sendInput(sid, "key", key = "Enter")
                            }
                        }
                        resetImeBufferSilently()
                        return
                    }
                    LiveBrowserManager.sendInput(sid, "text", text = added)
                }
                val isNumericOnly = (imeInput.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER ||
                    (imeInput.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE
                if (!isNumericOnly && !curr.startsWith(LiveBrowserManager.IME_SENTINEL)) {
                    suppressImeWatcher = true
                    val cleanTail = curr.replace("\u200B", "")
                    val reseeded = LiveBrowserManager.IME_SENTINEL + cleanTail
                    imeInput.setText(reseeded)
                    val actual = imeInput.text?.toString().orEmpty()
                    lastSyncedImeText = actual
                    if (actual.isNotEmpty()) {
                        imeInput.setSelection(actual.length)
                    }
                    suppressImeWatcher = false
                } else {
                    lastSyncedImeText = curr
                }
            }
        })
        resetImeBufferSilently()
        imeInput.setOnEditorActionListener { _, actionId, event ->
            val isEnterDown = event == null ||
                (event.action == KeyEvent.ACTION_DOWN && (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER))
            when (actionId) {
                EditorInfo.IME_ACTION_GO,
                EditorInfo.IME_ACTION_SEARCH,
                EditorInfo.IME_ACTION_SEND,
                EditorInfo.IME_ACTION_DONE -> {
                    dispatchWebEnterSubmit()
                    true
                }
                EditorInfo.IME_ACTION_NEXT -> {
                    LiveBrowserManager.sendInput(sid, "key", key = "Tab")
                    resetImeBufferSilently()
                    true
                }
                EditorInfo.IME_ACTION_UNSPECIFIED -> {
                    if (isEnterDown) {
                        dispatchWebEnterSubmit()
                    }
                    true
                }
                else -> false
            }
        }

        val canvasView = LiveBrowserCanvasView(context, interactive = true).apply {
            controlEnabled = (controlMode == "USER")
        }

        // Clean built-in Muse-style Start Screen when on about:blank / no URL yet
        val startScreenOverlay = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(context.dp(28f), context.dp(24f), context.dp(28f), context.dp(48f))
            setBackgroundColor(if (p.isDark) Color.parseColor("#212121") else Color.parseColor("#F9F9F9"))
            visibility = if (LiveBrowserManager.isBlankPageUrl(currentUrl) && !isTakingOver) View.VISIBLE else View.GONE
        }
        val startIconBubble = FrameLayout(context).apply {
            background = roundedBg(p.accentSoft, context.dpF(34f))
            addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(AppIcon.GLOBE, accentColor, context.dpF(2f)))
                },
                FrameLayout.LayoutParams(context.dp(32f), context.dp(32f), Gravity.CENTER),
            )
        }
        startScreenOverlay.addView(startIconBubble, LinearLayout.LayoutParams(context.dp(68f), context.dp(68f)).apply { bottomMargin = context.dp(16f) })
        startScreenOverlay.addView(
            TextView(context).apply {
                text = "Milo Browser"
                textSize = 22f
                typeface = fontSemibold
                setTextColor(p.textPrimary)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(6f) },
        )
        startScreenOverlay.addView(
            TextView(context).apply {
                text = L("输入网址或搜索词", "Enter a URL or search query")
                textSize = 13f
                typeface = fontRegular
                setTextColor(p.textSecondary)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(22f) },
        )

        fun navigateToRawInput(rawInput: String) {
            val targetUrl = LiveBrowserManager.normalizeAddressBarInput(rawInput)
            if (targetUrl.isBlank()) return
            currentUrl = targetUrl
            startScreenOverlay.visibility = View.GONE
            urlInput.clearFocus()
            hideSoftKeyboard(context, urlInput)
            urlInput.setText(targetUrl)
            progressBar.pulseStart()
            LiveBrowserManager.recordRecentSite(context, targetUrl)
            LiveBrowserManager.sendInput(sid, "navigate", url = targetUrl) { st ->
                if (st == null || !st.isLoading) progressBar.setLoading(false)
            }
        }

        val quickSites = buildList {
            add(LiveBrowserManager.RecentBrowserSite("google.com", "https://www.google.com"))
            for (s in LiveBrowserManager.getRecentSites(context)) {
                if (none { it.host.equals(s.host, ignoreCase = true) }) add(s)
                if (size >= 5) break
            }
        }
        val quickScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        for (site in quickSites) {
            quickRow.addView(
                TextView(context).apply {
                    text = site.host
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    gravity = Gravity.CENTER
                    minimumHeight = context.dp(38f)
                    setPadding(context.dp(14f), context.dp(8f), context.dp(14f), context.dp(8f))
                    background = roundedBg(surfacePillBg, context.dpF(19f), context.dp(0.5f).coerceAtLeast(1), borderTint)
                    setOnClickListener {
                        navigateToRawInput(site.url)
                    }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = context.dp(4f)
                    marginEnd = context.dp(4f)
                },
            )
        }
        quickScroll.addView(quickRow)
        startScreenOverlay.addView(quickScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        urlInput.setOnEditorActionListener { _, actionId, event ->
            val isEnterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || isEnterKey) {
                navigateToRawInput(urlInput.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }

        // Subtle floating autofill pill ONLY on password pages when user has control
        val pwdBanner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14f), context.dp(9f), context.dp(14f), context.dp(9f))
            background = roundedBg(Color.argb(232, 23, 23, 23), context.dpF(20f))
            visibility = View.GONE
            contentDescription = L("检测到密码框，点此加密填充密码", "Password field detected, tap for encrypted autofill")
            addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(AppIcon.LOCK, Color.WHITE, context.dpF(1.8f)))
                },
                LinearLayout.LayoutParams(context.dp(14f), context.dp(14f)).apply { marginEnd = context.dp(7f) },
            )
            addView(
                TextView(context).apply {
                    text = L("加密填充密码", "Encrypted Autofill")
                    textSize = 12.5f
                    typeface = fontSemibold
                    setTextColor(Color.WHITE)
                },
            )
            setOnClickListener {
                showPrivateCredentialDialog(context, sid, currentUrl)
            }
        }

        // QR detected banner (after user runs 存二维码 from `•••` menu)
        val qrBanner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12f), context.dp(9f), context.dp(12f), context.dp(9f))
            background = roundedBg(p.bgSurface, context.dpF(14f), context.dp(1f), borderTint)
            visibility = View.GONE
        }
        val qrBannerText = TextView(context).apply {
            textSize = 12f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val qrOpenBtn = TextView(context).apply {
            text = L("打开授权", "Open Link")
            textSize = 12f
            typeface = fontSemibold
            setTextColor(onAccentColor)
            setPadding(context.dp(10f), context.dp(6f), context.dp(10f), context.dp(6f))
            background = roundedBg(accentColor, context.dpF(9f))
            setOnClickListener {
                val target = detectedQrText.trim()
                if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        copyToClipboard(context, target)
                        MiloToast.show(context, L("已复制二维码链接", "Copied QR link"))
                    }
                } else if (MiloOfferCodec.isOfferInput(target)) {
                    copyToClipboard(context, target)
                    MiloToast.show(context, L("已复制 Milo 配对链接", "Copied Milo pairing link"))
                } else if (target.isNotBlank()) {
                    copyToClipboard(context, target)
                    MiloToast.show(context, L("已复制二维码内容", "Copied QR content"))
                }
            }
        }
        qrBanner.addView(qrBannerText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8f) })
        qrBanner.addView(qrOpenBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Local Browser Handoff banner (shown after user opens page in in-app Chrome Custom Tab / local browser)
        val localHandoffBanner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12f), context.dp(9f), context.dp(12f), context.dp(9f))
            background = roundedBg(p.bgSurface, context.dpF(14f), context.dp(1f), borderTint)
            visibility = View.GONE
        }
        val localHandoffText = TextView(context).apply {
            text = L("已从本机网页返回", "Returned from local browser")
            textSize = 12f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val localHandoffPasteBtn = TextView(context).apply {
            text = L("粘贴凭证交回", "Paste Token")
            textSize = 12f
            typeface = fontSemibold
            setTextColor(onAccentColor)
            setPadding(context.dp(10f), context.dp(6f), context.dp(10f), context.dp(6f))
            background = roundedBg(accentColor, context.dpF(9f))
            contentDescription = L("粘贴剪贴板凭证并交回给助手", "Paste clipboard token and hand back")
        }
        val localHandoffCloseBtn = FrameLayout(context).apply {
            minimumWidth = context.dp(32f)
            minimumHeight = context.dp(32f)
            contentDescription = L("关闭提示条", "Dismiss banner")
            addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textMuted, context.dpF(1.8f)))
                },
                FrameLayout.LayoutParams(context.dp(13f), context.dp(13f), Gravity.CENTER),
            )
            setOnClickListener { localHandoffBanner.visibility = View.GONE }
        }
        localHandoffBanner.addView(localHandoffText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8f) })
        localHandoffBanner.addView(localHandoffPasteBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(4f) })
        localHandoffBanner.addView(localHandoffCloseBtn, LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)))

        // === MUSE FLOATING USER CONTROL CAPSULE (👆 划选/拖拽 | ❐ 复制 | 📋 粘贴 | ⌨️ 键盘) ===
        // Floats cleanly above the nav bar when idle AND lifts directly above the soft keyboard when typing!
        var selectDragMode = false
        var isSoftKeyboardVisible = false
        var isCopyBusy = false
        var noticeHideRunnable: Runnable? = null

        val noticeCard = TextView(context).apply {
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(if (p.isDark) Color.parseColor("#ECECEC") else Color.parseColor("#0D0D0D"))
            setPadding(context.dp(18f), context.dp(13f), context.dp(18f), context.dp(13f))
            background = roundedBg(
                if (p.isDark) Color.argb(242, 48, 48, 48) else Color.argb(248, 255, 255, 255),
                context.dpF(16f),
                context.dp(0.6f).coerceAtLeast(1),
                borderTint,
            )
            elevation = context.dpF(10f)
            visibility = View.GONE
        }

        fun showBrowserNotice(message: String, durationMs: Long = 2400L) {
            noticeHideRunnable?.let { noticeCard.removeCallbacks(it) }
            noticeCard.animate().cancel()
            noticeCard.text = message
            noticeCard.alpha = 0f
            noticeCard.visibility = View.VISIBLE
            noticeCard.animate().alpha(1f).setDuration(MiloMotion.PRESS_UP_MS).setInterpolator(MiloMotion.EASE_OUT).start()
            val hide = Runnable {
                noticeCard.animate().alpha(0f).setDuration(MiloMotion.STANDARD_MS).setInterpolator(MiloMotion.EASE_OUT).withEndAction {
                    noticeCard.visibility = View.GONE
                }.start()
            }
            noticeHideRunnable = hide
            noticeCard.postDelayed(hide, durationMs)
        }

        val zoomResetPill = TextView(context).apply {
            text = L("1.0× 还原", "1.0× Reset")
            textSize = 12f
            typeface = fontSemibold
            setTextColor(Color.WHITE)
            setPadding(context.dp(12f), context.dp(6f), context.dp(12f), context.dp(6f))
            background = roundedBg(Color.argb(214, 23, 23, 23), context.dpF(16f), context.dp(0.6f).coerceAtLeast(1), Color.argb(46, 255, 255, 255))
            elevation = context.dpF(6f)
            visibility = View.GONE
            contentDescription = L("还原缩放比例", "Reset zoom")
            setOnClickListener {
                canvasView.resetZoomAnimated()
            }
        }

        val capsuleBgColor = Color.argb(232, 26, 26, 26)
        val capsuleBorderColor = Color.argb(38, 255, 255, 255)
        val userControlCapsule = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(8f), context.dp(5f), context.dp(8f), context.dp(5f))
            background = roundedBg(capsuleBgColor, context.dpF(26f), context.dp(0.75f).coerceAtLeast(1), capsuleBorderColor)
            elevation = context.dpF(10f)
            visibility = if (controlMode == "USER") View.VISIBLE else View.GONE
        }

        val handIconDrawable = AppIconDrawable(AppIcon.POINTER_HAND, Color.argb(215, 255, 255, 255), context.dpF(1.9f))
        val copyIconDrawable = AppIconDrawable(AppIcon.COPY, Color.argb(215, 255, 255, 255), context.dpF(1.85f))
        val pasteIconDrawable = AppIconDrawable(AppIcon.CLIPBOARD_PASTE, Color.argb(215, 255, 255, 255), context.dpF(1.85f))
        val kbIconDrawable = AppIconDrawable(AppIcon.KEYBOARD, Color.argb(215, 255, 255, 255), context.dpF(1.85f))

        fun makeCapsuleIconBtn(drawable: AppIconDrawable, desc: String, onTap: () -> Unit): FrameLayout =
            FrameLayout(context).apply {
                contentDescription = desc
                minimumWidth = context.dp(42f)
                minimumHeight = context.dp(38f)
                addView(
                    ImageView(context).apply { setImageDrawable(drawable) },
                    FrameLayout.LayoutParams(context.dp(20f), context.dp(20f), Gravity.CENTER),
                )
                setOnClickListener {
                    onTap()
                }
            }

        lateinit var handModeBtn: FrameLayout
        fun refreshHandModeBtnUI() {
            canvasView.selectDragMode = selectDragMode
            if (selectDragMode) {
                handModeBtn.background = roundedBg(accentColor, context.dpF(19f))
                handIconDrawable.setColor(onAccentColor)
            } else {
                handModeBtn.background = null
                handIconDrawable.setColor(Color.argb(215, 255, 255, 255))
            }
        }

        handModeBtn = makeCapsuleIconBtn(handIconDrawable, L("切换划选文字与拖拽模式", "Toggle text selection & drag mode")) {
            selectDragMode = !selectDragMode
            refreshHandModeBtnUI()
            if (selectDragMode) {
                showBrowserNotice(L("划选模式：拖动选中文字后点复制", "Select mode: drag to select text, then copy"))
            } else {
                showBrowserNotice(L("浏览模式", "Browse mode"), 1600L)
            }
        }

        val copyStatusText = TextView(context).apply {
            text = L("正在复制...", "Copying...")
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(Color.argb(220, 255, 255, 255))
            setPadding(context.dp(6f), 0, context.dp(8f), 0)
            visibility = View.GONE
        }

        val copyBtn = makeCapsuleIconBtn(copyIconDrawable, L("复制远程浏览器选中文字", "Copy selected text from remote browser")) {
            if (isCopyBusy) return@makeCapsuleIconBtn
            isCopyBusy = true
            copyStatusText.visibility = View.VISIBLE
            LiveBrowserManager.copySelection(sid) { selected ->
                isCopyBusy = false
                copyStatusText.visibility = View.GONE
                val txt = selected.orEmpty()
                if (txt.isNotEmpty()) {
                    copyToClipboard(context, txt)
                    showBrowserNotice(L("已复制到手机剪贴板", "Copied to clipboard"))
                } else {
                    showBrowserNotice(
                        L("请先选中文字再复制", "Select text first before copying"),
                        2200L,
                    )
                }
            }
        }

        val pasteBtn = makeCapsuleIconBtn(pasteIconDrawable, L("粘贴手机剪贴板内容到浏览器", "Paste clipboard into browser")) {
            val clipText = readFromClipboard(context)
            if (clipText.isEmpty()) {
                showBrowserNotice(L("手机剪贴板暂无文字可粘贴", "Clipboard has no text to paste"), 2000L)
                return@makeCapsuleIconBtn
            }
            LiveBrowserManager.pasteText(sid, clipText) { ok ->
                if (ok) {
                    showBrowserNotice(L("粘贴内容已发送到浏览器", "Pasted into browser"))
                } else {
                    showBrowserNotice(L("粘贴失败，请先点击网页输入框", "Paste failed. Tap a webpage input field first"), 2200L)
                }
            }
        }

        val capsuleBkspBtn = TextView(context).apply {
            text = "⌫"
            textSize = 15f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(Color.argb(235, 255, 255, 255))
            minimumWidth = context.dp(38f)
            minimumHeight = context.dp(34f)
            visibility = View.GONE
            contentDescription = L("退格删除", "Backspace")
            setOnClickListener {
                if (controlMode == "USER") {
                    LiveBrowserManager.sendInput(sid, "key", key = "Backspace")
                }
            }
        }
        val capsuleEnterBtn = TextView(context).apply {
            text = "↵"
            textSize = 15f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(onAccentColor)
            minimumWidth = context.dp(38f)
            minimumHeight = context.dp(34f)
            background = roundedBg(accentColor, context.dpF(17f))
            visibility = View.GONE
            contentDescription = L("回车确认", "Enter")
            setOnClickListener {
                dispatchWebEnterSubmit()
            }
        }

        lateinit var kbToggleBtn: FrameLayout
        fun refreshKeyboardToggleUI() {
            if (isSoftKeyboardVisible) {
                kbToggleBtn.background = roundedBg(Color.argb(56, 255, 255, 255), context.dpF(19f))
                kbIconDrawable.setColor(Color.WHITE)
                capsuleBkspBtn.visibility = View.VISIBLE
                capsuleEnterBtn.visibility = View.VISIBLE
            } else {
                kbToggleBtn.background = null
                kbIconDrawable.setColor(Color.argb(215, 255, 255, 255))
                capsuleBkspBtn.visibility = View.GONE
                capsuleEnterBtn.visibility = View.GONE
            }
        }

        kbToggleBtn = makeCapsuleIconBtn(kbIconDrawable, L("唤起或收起键盘", "Toggle keyboard")) {
            if (isSoftKeyboardVisible) {
                imeInput.clearFocus()
                urlInput.clearFocus()
                hideSoftKeyboard(context, imeInput)
                hideSoftKeyboard(context, urlInput)
            } else {
                if (urlInput.hasFocus()) urlInput.clearFocus()
                openWebKeyboard(lastFocusedKind.ifBlank { "text" })
            }
        }

        userControlCapsule.addView(handModeBtn, LinearLayout.LayoutParams(context.dp(44f), context.dp(38f)).apply { marginEnd = context.dp(2f) })
        userControlCapsule.addView(copyBtn, LinearLayout.LayoutParams(context.dp(44f), context.dp(38f)).apply { marginEnd = context.dp(2f) })
        userControlCapsule.addView(pasteBtn, LinearLayout.LayoutParams(context.dp(44f), context.dp(38f)).apply { marginEnd = context.dp(2f) })
        userControlCapsule.addView(capsuleBkspBtn, LinearLayout.LayoutParams(context.dp(38f), context.dp(34f)).apply { marginEnd = context.dp(4f) })
        userControlCapsule.addView(capsuleEnterBtn, LinearLayout.LayoutParams(context.dp(38f), context.dp(34f)).apply { marginEnd = context.dp(4f) })
        userControlCapsule.addView(kbToggleBtn, LinearLayout.LayoutParams(context.dp(44f), context.dp(38f)))
        userControlCapsule.addView(copyStatusText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // === MUSE FLOATING WATCH-ONLY BOTTOM CAPSULE (Shown when controlMode == "BOT") ===
        val watchBottomBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14f), context.dp(10f), context.dp(12f), context.dp(10f))
            background = roundedBg(if (p.isDark) Color.parseColor("#2A2A2A") else p.bgSurface, context.dpF(24f), context.dp(1f), borderTint)
            elevation = context.dpF(10f)
            visibility = if (controlMode == "BOT") View.VISIBLE else View.GONE
        }
        val botBadge = TextView(context).apply {
            text = displayBot.take(1).uppercase()
            textSize = 13f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(onAccentColor)
            background = roundedBg(accentColor, context.dpF(16f))
        }
        val watchStatusLabel = TextView(context).apply {
            text = L("${displayBot}正在使用浏览器", "$displayBot is using the browser")
            textSize = 14f
            typeface = fontSemibold
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val takeOverPill = TextView(context).apply {
            text = L("接管", "Take Over")
            textSize = 13.5f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(onAccentColor)
            minimumHeight = context.dp(36f)
            setPadding(context.dp(18f), context.dp(7f), context.dp(18f), context.dp(7f))
            background = roundedBg(accentColor, context.dpF(18f))
            contentDescription = L("接管浏览器控制权", "Take over browser control")
        }
        watchBottomBar.addView(botBadge, LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)).apply { marginEnd = context.dp(10f) })
        watchBottomBar.addView(watchStatusLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(10f) })
        watchBottomBar.addView(takeOverPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(36f)))

        viewportContainer.addView(canvasView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        viewportContainer.addView(startScreenOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        viewportContainer.addView(progressBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(2.5f), Gravity.TOP))
        viewportContainer.addView(
            qrBanner,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                marginStart = context.dp(10f)
                marginEnd = context.dp(10f)
                topMargin = context.dp(10f)
            },
        )
        viewportContainer.addView(
            localHandoffBanner,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                marginStart = context.dp(10f)
                marginEnd = context.dp(10f)
                topMargin = context.dp(10f)
            },
        )
        viewportContainer.addView(
            zoomResetPill,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                marginEnd = context.dp(12f)
                topMargin = context.dp(12f)
            },
        )
        viewportContainer.addView(
            pwdBanner,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = context.dp(72f)
            },
        )
        viewportContainer.addView(
            noticeCard,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                marginStart = context.dp(14f)
                marginEnd = context.dp(14f)
                bottomMargin = context.dp(72f)
            },
        )
        viewportContainer.addView(
            userControlCapsule,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = context.dp(14f)
            },
        )
        viewportContainer.addView(
            watchBottomBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                marginStart = context.dp(14f)
                marginEnd = context.dp(14f)
                bottomMargin = context.dp(16f)
            },
        )
        mainColumn.addView(viewportContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        var lastHeaderTitleText = ""
        var lastHeaderSubtitleText = ""
        var lastTitleGravity = -1
        var appliedFlagSecure: Boolean? = null
        var lastIsLoading: Boolean? = null
        var lastCanGoBack: Boolean? = null
        var lastCanGoForward: Boolean? = null

        fun setVisibilityIfChanged(v: View, desired: Int) {
            if (v.visibility != desired) v.visibility = desired
        }

        fun refreshHeaderAndControlUI() {
            val hostDisp = if (LiveBrowserManager.isBlankPageUrl(currentUrl)) "" else LiveBrowserManager.displayHost(currentUrl)
            val routeBadge = MiloRemoteClient.currentTransportBadge()
            val hint = MiloRemoteClient.currentTransportHint()
            val isSlowLink = hint == "wan" || hint == "low_bw"
            canvasView.scrollEmitIntervalMs = if (isSlowLink) 16L else 8L
            val isUser = controlMode == "USER"
            val isBlank = LiveBrowserManager.isBlankPageUrl(currentUrl)
            canvasView.controlEnabled = isUser
            setVisibilityIfChanged(handBackPill, if (isUser) View.VISIBLE else View.GONE)
            setVisibilityIfChanged(navBar, if (isUser) View.VISIBLE else View.GONE)
            setVisibilityIfChanged(userControlCapsule, if (isUser && !isBlank) View.VISIBLE else View.GONE)
            setVisibilityIfChanged(watchBottomBar, if (isUser) View.GONE else View.VISIBLE)
            if (!isUser) {
                setVisibilityIfChanged(pwdBanner, View.GONE)
                if (selectDragMode) {
                    selectDragMode = false
                    refreshHandModeBtnUI()
                }
            }
            val desiredTitleGravity: Int
            val desiredTextGravity: Int
            val nextTitle: String
            val nextSub: String
            if (isUser) {
                desiredTitleGravity = Gravity.CENTER_VERTICAL or Gravity.START
                desiredTextGravity = Gravity.START
                nextTitle = if (isTakingOver) L("正在接管控制权…", "Taking control…") else L("全由你掌控", "You're in Control")
                nextSub = if (hostDisp.isNotEmpty()) "$hostDisp · $routeBadge" else routeBadge
            } else {
                desiredTitleGravity = Gravity.CENTER
                desiredTextGravity = Gravity.CENTER
                nextTitle = L("应用内浏览器", "In-App Browser")
                nextSub = if (hostDisp.isNotEmpty()) L("准备就绪 · $hostDisp · $routeBadge", "Ready · $hostDisp · $routeBadge") else L("准备就绪 · $routeBadge", "Ready · $routeBadge")
            }
            if (lastTitleGravity != desiredTitleGravity) {
                lastTitleGravity = desiredTitleGravity
                titleCol.gravity = desiredTitleGravity
                headerTitle.gravity = desiredTextGravity
                headerSubtitle.gravity = desiredTextGravity
            }
            if (lastHeaderTitleText != nextTitle) {
                lastHeaderTitleText = nextTitle
                headerTitle.text = nextTitle
            }
            if (lastHeaderSubtitleText != nextSub) {
                lastHeaderSubtitleText = nextSub
                headerSubtitle.text = nextSub
            }
            setVisibilityIfChanged(headerSubtitle, View.VISIBLE)
        }
        refreshHeaderAndControlUI()

        // Wire `交回` (Hand Back to Bot) & `接管` (Takeover) transitions
        handBackPill.setOnClickListener {
            urlInput.clearFocus()
            imeInput.clearFocus()
            hideSoftKeyboard(context, urlInput)
            hideSoftKeyboard(context, imeInput)
            controlMode = "BOT"
            isTakingOver = false
            refreshHeaderAndControlUI()
            LiveBrowserManager.recordRecentSite(context, currentUrl)
            val passConv = if (!handedBackOnce) convId else ""
            val passBubble = if (!handedBackOnce) bubbleId else ""
            handedBackOnce = true
            LiveBrowserManager.setControlMode(sid, "BOT", convId = passConv, bubbleId = passBubble) { _, _ ->
                if (passBubble.isNotBlank()) onResolveTakeover?.invoke()
            }
        }

        takeOverPill.setOnClickListener {
            controlMode = "USER"
            isTakingOver = true
            refreshHeaderAndControlUI()
            LiveBrowserManager.setControlMode(sid, "USER") { _, _ ->
                isTakingOver = false
                refreshHeaderAndControlUI()
            }
        }

        // Wire native inertial scroll, pinch-to-zoom, tap, and 👆 select/drag callbacks on canvasView
        canvasView.onBeforeTouchDown = {
            if (urlInput.hasFocus()) {
                urlInput.clearFocus()
                hideSoftKeyboard(context, urlInput)
            }
        }
        canvasView.onWatchOnlyTap = {
            MiloToast.show(context, L("当前由 $displayBot 控制，点下方「接管」即可操作", "Controlled by $displayBot. Tap \"Take Over\" below to interact"))
        }
        canvasView.onZoomChanged = { scale ->
            if (scale > 1.05f) {
                zoomResetPill.text = String.format(java.util.Locale.US, L("%.1f× 还原", "%.1f× Reset"), scale)
                zoomResetPill.visibility = View.VISIBLE
            } else {
                zoomResetPill.visibility = View.GONE
            }
        }
        fun handlePostTapFocusState(st: LiveBrowserManager.LiveBrowserFrame?) {
            if (st == null) return
            val fk = st.focusedInputKind.trim()
            if (fk.equals("iframe", ignoreCase = true)) {
                // Cross-origin iframe focus: keep an already-open keyboard alive instead of force-closing it.
                lastFocusedKind = "iframe"
                return
            }
            if (fk.isNotBlank()) {
                val pwdFlip = fk.equals("password", ignoreCase = true) != lastFocusedKind.equals("password", ignoreCase = true)
                lastFocusedKind = fk
                openWebKeyboard(fk, resetBuffer = !isSoftKeyboardVisible || pwdFlip)
            } else {
                lastFocusedKind = ""
                imeInput.clearFocus()
                hideSoftKeyboard(context, imeInput)
            }
        }
        canvasView.onTapAt = { nx, ny ->
            resetImeBufferSilently()
            LiveBrowserManager.sendInput(sid, "tap", x = nx, y = ny) { st ->
                handlePostTapFocusState(st)
            }
        }
        canvasView.onScrollDelta = { nx, ny, dxCss, dyCss ->
            LiveBrowserManager.sendInput(sid, "scroll", x = nx, y = ny, deltaX = dxCss, deltaY = dyCss)
        }
        canvasView.onTouchDragStream = { action, nx, ny ->
            LiveBrowserManager.sendInput(sid, action, x = nx, y = ny)
        }
        canvasView.onMouseDragStream = { action, nx, ny, wasTap ->
            if (action == "mouseUp" && wasTap) {
                resetImeBufferSilently()
                LiveBrowserManager.sendInput(sid, "mouseUp", x = nx, y = ny) { st ->
                    handlePostTapFocusState(st)
                }
            } else {
                LiveBrowserManager.sendInput(sid, action, x = nx, y = ny)
            }
        }

        // === Muse `停止任务` Confirmation Modal ===
        fun showStopTaskConfirmDialog() {
            val stopDialog = ComponentDialog(context, android.R.style.Theme_Translucent_NoTitleBar)
            stopDialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            stopDialog.setCanceledOnTouchOutside(true)

            val backdrop = FrameLayout(context).apply {
                setBackgroundColor(Color.argb(156, 0, 0, 0))
                setOnClickListener { stopDialog.dismiss() }
            }
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(context.dp(22f), context.dp(24f), context.dp(22f), context.dp(20f))
                background = roundedBg(if (p.isDark) Color.parseColor("#282828") else p.bgSurface, context.dpF(24f), context.dp(0.5f).coerceAtLeast(1), borderTint)
                isClickable = true
            }
            card.addView(
                TextView(context).apply {
                    text = L("停止这项任务？", "Stop this task?")
                    textSize = 18.5f
                    typeface = fontSemibold
                    setTextColor(p.textPrimary)
                    gravity = Gravity.CENTER
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(8f) },
            )
            card.addView(
                TextView(context).apply {
                    text = L("${displayBot}会停在原地。其他不会有任何更改。", "$displayBot will stop here. Nothing else will be changed.")
                    textSize = 13.5f
                    typeface = fontRegular
                    setTextColor(p.textSecondary)
                    gravity = Gravity.CENTER
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(22f) },
            )
            val confirmStopBtn = TextView(context).apply {
                text = L("停止任务", "Stop Task")
                textSize = 15f
                typeface = fontSemibold
                gravity = Gravity.CENTER
                setTextColor(p.onDanger)
                minimumHeight = context.dp(48f)
                background = roundedBg(dangerColor, context.dpF(24f))
                setOnClickListener {
                    stopDialog.dismiss()
                    LiveBrowserManager.detach(subToken)
                    subToken = null
                    LiveBrowserManager.stopTask(sid, convId = convId, bubbleId = bubbleId)
                    dismissSmoothly {
                        onStopTask?.invoke()
                    }
                }
            }
            val cancelStopBtn = TextView(context).apply {
                text = L("取消", "Cancel")
                textSize = 15f
                typeface = fontMedium
                gravity = Gravity.CENTER
                setTextColor(p.textPrimary)
                minimumHeight = context.dp(48f)
                background = roundedBg(surfacePillBg, context.dpF(24f))
                setOnClickListener { stopDialog.dismiss() }
            }
            card.addView(confirmStopBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(48f)).apply { bottomMargin = context.dp(10f) })
            card.addView(cancelStopBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(48f)))

            backdrop.addView(
                card,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                    marginStart = context.dp(32f)
                    marginEnd = context.dp(32f)
                },
            )
            stopDialog.setContentView(backdrop)
            stopDialog.window?.let { w ->
                WindowCompat.setDecorFitsSystemWindows(w, false)
                w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                DisplayRefreshRateHelper.applyPeakRefreshRate(w, context, backdrop)
            }
            com.nexusai.app.core.registerManagedDialog(context = context, dialog = stopDialog)
            stopDialog.show()
        }

        // === Muse `•••` Overflow Popover Menu ===
        val menuScrim = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(60, 0, 0, 0))
            visibility = View.GONE
            setOnClickListener { visibility = View.GONE }
        }
        val menuCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(6f), context.dp(6f), context.dp(6f), context.dp(6f))
            background = roundedBg(if (p.isDark) Color.parseColor("#2F2F2F") else p.bgSurface, context.dpF(16f), context.dp(0.5f).coerceAtLeast(1), borderTint)
            elevation = context.dpF(12f)
            isClickable = true
        }
        val modeMenuItemLabel = TextView(context)

        fun addMenuRow(icon: AppIcon, label: String, isDanger: Boolean = false, labelViewOut: TextView? = null, onTap: () -> Unit) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.dp(44f)
                setPadding(context.dp(14f), context.dp(10f), context.dp(18f), context.dp(10f))
                setOnClickListener {
                    menuScrim.visibility = View.GONE
                    onTap()
                }
            }
            val tint = if (isDanger) dangerColor else p.textPrimary
            row.addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(icon, tint, context.dpF(1.85f)))
                },
                LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)).apply { marginEnd = context.dp(12f) },
            )
            val tv = (labelViewOut ?: TextView(context)).apply {
                text = label
                textSize = 14.5f
                typeface = fontMedium
                setTextColor(tint)
            }
            row.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            menuCard.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        fun pasteTokenAndHandBack() {
            val clip = readFromClipboard(context).trim()
            if (clip.isEmpty()) {
                MiloToast.show(context, L("剪贴板为空，请先复制密钥或回调链接", "Clipboard is empty; copy key or callback link first"))
                return
            }
            urlInput.clearFocus()
            imeInput.clearFocus()
            hideSoftKeyboard(context, urlInput)
            hideSoftKeyboard(context, imeInput)
            localHandoffBanner.visibility = View.GONE
            controlMode = "BOT"
            isTakingOver = false
            refreshHeaderAndControlUI()
            val passConv = if (!handedBackOnce) convId else ""
            val passBubble = if (!handedBackOnce) bubbleId else ""
            handedBackOnce = true
            if (passBubble.isNotBlank()) {
                LiveBrowserManager.setControlMode(sid, "BOT", convId = passConv, bubbleId = passBubble, handoffValue = clip) { _, _ ->
                    onResolveTakeover?.invoke()
                    MiloToast.show(context, L("已加密回传凭证并交回给助手", "Sent token via E2EE & handed back"))
                    dialog.dismiss()
                }
            } else if (convId.isNotBlank() && bubbleId.isNotBlank()) {
                AppStore.resolveBotTakeover(convId, bubbleId, handoffValue = clip)
                MiloToast.show(context, L("已加密回传凭证并交回给助手", "Sent token via E2EE & handed back"))
                dialog.dismiss()
            }
        }
        localHandoffPasteBtn.setOnClickListener { pasteTokenAndHandBack() }

        addMenuRow(AppIcon.GLOBE, L("本机浏览器打开", "Open in Local Browser")) {
            val urlToOpen = currentUrl.trim()
            if (LiveBrowserManager.isBlankPageUrl(urlToOpen)) {
                MiloToast.show(context, L("当前还没有打开网页", "No webpage open yet"))
            } else {
                val norm = if (urlToOpen.contains("://")) urlToOpen else "https://$urlToOpen"
                openInLocalCustomTab(context, norm, chromeBg)
                localHandoffBanner.visibility = View.VISIBLE
            }
        }
        addMenuRow(AppIcon.KEY, L("粘贴凭证并交回", "Paste Token & Hand Back")) {
            pasteTokenAndHandBack()
        }
        addMenuRow(AppIcon.SHARE, L("分享链接", "Share Link")) {
            val urlToShare = currentUrl.trim()
            if (LiveBrowserManager.isBlankPageUrl(urlToShare)) {
                MiloToast.show(context, L("当前还没有打开网页", "No webpage open yet"))
            } else {
                copyToClipboard(context, urlToShare)
                runCatching {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, urlToShare)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, L("分享链接", "Share Link")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure {
                    MiloToast.show(context, L("已复制链接", "Link copied"))
                }
            }
        }
        addMenuRow(AppIcon.LOCK, L("私密填密码", "Private Autofill")) {
            showPrivateCredentialDialog(context, sid, currentUrl)
        }
        addMenuRow(AppIcon.IMAGE, L("存二维码到相册", "Save QR to Gallery")) {
            MiloToast.show(context, L("正在抓取高清画面…", "Capturing HD snapshot…"))
            LiveBrowserManager.snapshotPng(sid) { bmp, _, err ->
                if (bmp == null) {
                    MiloToast.show(context, err ?: L("暂未获取到页面画面", "No page frame available yet"))
                    return@snapshotPng
                }
                thread(name = "milo-save-qr", isDaemon = true) {
                    val savedOk = saveBitmapToGallery(context, bmp)
                    val qrDecoded = runCatching { QrCodeDecoder.decodeBitmap(bmp) }.getOrNull()
                    root.post {
                        if (qrDecoded != null) {
                            detectedQrText = qrDecoded
                            val hostText = LiveBrowserManager.displayHost(qrDecoded)
                            qrBannerText.text = L("已存相册 · 识别二维码：$hostText", "Saved · QR: $hostText")
                            qrBanner.visibility = View.VISIBLE
                            MiloToast.show(context, L("已保存到相册并识别到二维码链接", "Saved to gallery and detected QR link"))
                        } else if (savedOk) {
                            MiloToast.show(context, L("已存相册 Pictures/Milo，可用微信扫相册", "Saved to Pictures/Milo"))
                        } else {
                            MiloToast.show(context, L("保存相册失败", "Failed to save to gallery"))
                        }
                    }
                }
            }
        }
        addMenuRow(AppIcon.DEVICES, L("切换为电脑版", "Desktop Site"), labelViewOut = modeMenuItemLabel) {
            progressBar.pulseStart()
            canvasView.resetZoomAnimated()
            if (currentViewportMode == "MOBILE") {
                currentViewportMode = "DESKTOP"
                modeMenuItemLabel.text = L("切换为手机版", "Mobile Site")
                LiveBrowserManager.resize(sid, "DESKTOP", 1280, 840) { progressBar.setLoading(false) }
            } else {
                currentViewportMode = "MOBILE"
                modeMenuItemLabel.text = L("切换为电脑版", "Desktop Site")
                val cw = canvasView.width
                val ch = canvasView.height
                val cssH = if (cw > 120 && ch > 160) ((390f * ch / cw).roundToInt().coerceIn(420, 980)) else 760
                LiveBrowserManager.resize(sid, "MOBILE", 390, cssH) { progressBar.setLoading(false) }
            }
        }
        menuCard.addView(
            View(context).apply { setBackgroundColor(borderTint) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(0.6f).coerceAtLeast(1)).apply {
                topMargin = context.dp(4f)
                bottomMargin = context.dp(4f)
                marginStart = context.dp(10f)
                marginEnd = context.dp(10f)
            },
        )
        addMenuRow(AppIcon.CLOSE_CIRCLE, L("停止任务", "Stop Task"), isDanger = true) {
            showStopTaskConfirmDialog()
        }

        val menuCardLp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            marginEnd = context.dp(12f)
            topMargin = context.dp(58f)
        }
        menuScrim.addView(menuCard, menuCardLp)
        root.addView(menuScrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        moreBtn.setOnClickListener {
            modeMenuItemLabel.text = if (currentViewportMode == "DESKTOP") L("切换为手机版", "Mobile Site") else L("切换为电脑版", "Desktop Site")
            menuCardLp.topMargin = topBar.bottom + context.dp(4f)
            menuCard.layoutParams = menuCardLp
            menuScrim.visibility = if (menuScrim.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        val listener = object : LiveBrowserManager.Listener {
            override fun onFrameUpdated(frame: LiveBrowserManager.LiveBrowserFrame) {
                val wasTakingOver = isTakingOver
                if (frame.seq > 0L) {
                    isTakingOver = false
                }
                var urlChanged = false
                if (frame.pageUrl.isNotBlank() && frame.pageUrl != currentUrl) {
                    currentUrl = frame.pageUrl
                    urlChanged = true
                    LiveBrowserManager.recordRecentSite(context, currentUrl)
                    if (!urlInput.hasFocus() && !LiveBrowserManager.isBlankPageUrl(currentUrl)) {
                        urlInput.setText(currentUrl)
                    }
                }
                currentViewportMode = frame.viewportMode.ifBlank { currentViewportMode }
                if (lastIsLoading != frame.isLoading) {
                    lastIsLoading = frame.isLoading
                    progressBar.setLoading(frame.isLoading)
                }
                if (lastCanGoBack != frame.canGoBack) {
                    lastCanGoBack = frame.canGoBack
                    backBtn.alpha = if (frame.canGoBack) 1f else 0.32f
                }
                if (lastCanGoForward != frame.canGoForward) {
                    lastCanGoForward = frame.canGoForward
                    forwardBtn.alpha = if (frame.canGoForward) 1f else 0.32f
                }
                canvasView.updateFrame(frame.bitmap, frame.viewportWidth, frame.viewportHeight)
                val showStart = LiveBrowserManager.isBlankPageUrl(currentUrl) && !frame.isLoading && !isTakingOver
                setVisibilityIfChanged(startScreenOverlay, if (showStart) View.VISIBLE else View.GONE)
                val isPwdFocus = frame.focusedInputKind.equals("password", ignoreCase = true)
                val showPwdProtect = controlMode == "USER" && !showStart && (frame.hasPasswordField || isPwdFocus)
                setVisibilityIfChanged(pwdBanner, if (showPwdProtect) View.VISIBLE else View.GONE)
                if (appliedFlagSecure != showPwdProtect) {
                    appliedFlagSecure = showPwdProtect
                    dialog.window?.let { win ->
                        if (showPwdProtect) {
                            win.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        } else {
                            win.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        }
                    }
                }
                if (wasTakingOver != isTakingOver || urlChanged) {
                    refreshHeaderAndControlUI()
                } else {
                    refreshHeaderAndControlUI()
                }

                if (controlMode == "USER" && !urlInput.hasFocus()) {
                    val fk = frame.focusedInputKind.trim()
                    if (fk.equals("iframe", ignoreCase = true)) {
                        lastFocusedKind = "iframe"
                    } else if (fk.isNotBlank() && fk != lastFocusedKind) {
                        val pwdFlip = fk.equals("password", ignoreCase = true) != lastFocusedKind.equals("password", ignoreCase = true)
                        lastFocusedKind = fk
                        // Never wipe active Pinyin composition if the keyboard is already focused & open
                        // unless input type is switching to/from password!
                        if (!isSoftKeyboardVisible || !imeInput.hasFocus() || pwdFlip) {
                            openWebKeyboard(fk, resetBuffer = !isSoftKeyboardVisible || pwdFlip)
                        }
                    } else if (fk.isBlank() && lastFocusedKind.isNotBlank()) {
                        lastFocusedKind = ""
                    }
                }
            }

            override fun onError(message: String) {
                isTakingOver = false
                progressBar.setLoading(false)
                refreshHeaderAndControlUI()
                MiloToast.show(context, message)
            }
        }

        // Paint cached frame immediately at 0ms!
        LiveBrowserManager.latestFrame(sid)?.let { cached ->
            listener.onFrameUpdated(cached)
        }

        // Dynamic viewport synchronization (coalesces first layout + WindowInsets pass so opening sends 1 clean attach!)
        var pendingAttachRunnable: Runnable? = null
        var pendingResizeRunnable: Runnable? = null
        var insetsAppliedOnce = false
        fun performInitialAttach(cw: Int, ch: Int) {
            if (hasAttached || isDismissing || cw <= 120 || ch <= 160) return
            hasAttached = true
            val targetH = (390f * ch.toFloat() / cw.toFloat()).roundToInt().coerceIn(380, 980)
            lastSyncedCanvasW = cw
            lastSyncedCanvasH = ch
            subToken = LiveBrowserManager.attach(
                sessionId = sid,
                mode = "fullscreen",
                url = initialUrl,
                viewportMode = "MOBILE",
                width = 390,
                height = targetH,
                controlMode = controlMode,
                listener = listener,
            )
            isTakingOver = false
            refreshHeaderAndControlUI()
            if (initialFocusedInputKind.isNotBlank() && !initialFocusedInputKind.equals("iframe", ignoreCase = true)) {
                lastFocusedKind = initialFocusedInputKind
                canvasView.postDelayed({
                    if (!isDismissing) openWebKeyboard(initialFocusedInputKind, resetBuffer = true)
                }, 80L)
            }
        }
        fun syncViewportToCanvas(cw: Int, ch: Int) {
            if (cw <= 120 || ch <= 160) return
            val targetH = (390f * ch.toFloat() / cw.toFloat()).roundToInt().coerceIn(380, 980)
            if (!hasAttached) {
                pendingAttachRunnable?.let { canvasView.removeCallbacks(it) }
                if (insetsAppliedOnce) {
                    performInitialAttach(cw, ch)
                } else {
                    val r = Runnable { performInitialAttach(canvasView.width.takeIf { it > 120 } ?: cw, canvasView.height.takeIf { it > 160 } ?: ch) }
                    pendingAttachRunnable = r
                    canvasView.postDelayed(r, 24L)
                }
                return
            }
            if (currentViewportMode != "MOBILE") return
            if (abs(cw - lastSyncedCanvasW) < 16 && abs(ch - lastSyncedCanvasH) < 28) return
            pendingResizeRunnable?.let { canvasView.removeCallbacks(it) }
            val r = Runnable {
                lastSyncedCanvasW = cw
                lastSyncedCanvasH = ch
                LiveBrowserManager.resize(sid, "MOBILE", 390, targetH)
            }
            pendingResizeRunnable = r
            canvasView.postDelayed(r, 110L)
        }

        canvasView.onCanvasSizeChanged = { cw, ch ->
            syncViewportToCanvas(cw, ch)
        }
        root.postDelayed({
            if (!hasAttached && !isDismissing) {
                val dm = context.resources.displayMetrics
                val fallbackW = canvasView.width.takeIf { it > 120 } ?: dm.widthPixels.coerceAtLeast(360)
                val fallbackH = canvasView.height.takeIf { it > 160 } ?: (dm.heightPixels - context.dp(136f)).coerceAtLeast(520)
                performInitialAttach(fallbackW, fallbackH)
            }
        }, 120L)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            insetsAppliedOnce = true
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topBar.setPadding(context.dp(12f), sysBars.top + context.dp(6f), context.dp(12f), context.dp(6f))
            // Keep the webpage canvas 100% fixed when the soft keyboard opens/closes (Muse behavior):
            // never shrink mainColumn or trigger a remote browser viewport resize on IME toggle.
            mainColumn.setPadding(0, 0, 0, sysBars.bottom)
            val imeShift = -maxOf(0, ime.bottom - sysBars.bottom).toFloat()
            pwdBanner.translationY = imeShift
            noticeCard.translationY = imeShift
            userControlCapsule.translationY = imeShift
            watchBottomBar.translationY = imeShift
            val nowImeVisible = ime.bottom > sysBars.bottom + context.dp(48f)
            if (nowImeVisible != isSoftKeyboardVisible) {
                isSoftKeyboardVisible = nowImeVisible
                refreshKeyboardToggleUI()
            }
            insets
        }

        dialog.setContentView(root)
        dialog.window?.let { w ->
            WindowCompat.setDecorFitsSystemWindows(w, false)
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            DisplayRefreshRateHelper.applyPeakRefreshRate(w, context, root)
        }
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (menuScrim.visibility == View.VISIBLE) {
                        menuScrim.visibility = View.GONE
                    } else {
                        dismissSmoothly()
                    }
                }
            },
        )
        fun cleanupFullscreenSession() {
            pendingAttachRunnable?.let { canvasView.removeCallbacks(it) }
            pendingResizeRunnable?.let { canvasView.removeCallbacks(it) }
            noticeHideRunnable?.let { noticeCard.removeCallbacks(it) }
            LiveBrowserManager.detach(subToken)
            subToken = null
            LiveBrowserManager.markFullscreenActive(sid, false)
        }
        root.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    cleanupFullscreenSession()
                }
            },
        )
        com.nexusai.app.core.registerManagedDialog(
            context = context,
            dialog = dialog,
            onDismiss = {
                cleanupFullscreenSession()
                hideSoftKeyboard(context, imeInput)
                hideSoftKeyboard(context, urlInput)
                if (bubbleId.isNotBlank()) LiveBrowserManager.touchBubbleInteraction(bubbleId)
                onSheetDismissed?.invoke()
            },
        )

        if (!isReduceMotionEnabled(context)) {
            root.alpha = 0f
            root.scaleX = 0.96f
            root.scaleY = 0.96f
            root.translationY = context.dpF(18f)
            root.post {
                root.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setDuration(MiloMotion.STANDARD_MS)
                    .setInterpolator(MiloMotion.EASE_OUT)
                    .start()
            }
        }
        dialog.show()
    }

    /**
     * Sleek URL & Quick-Login Site Picker sheet showing MRU sanitized login sites for 1-tap launch.
     */
    fun showQuickOpenUrlSheet(
        context: Context,
        title: String = L("打开浏览器", "Open Browser"),
        initialUrl: String = "",
        confirmLabel: String = L("打开", "Open"),
        onConfirm: (String) -> Unit,
    ) {
        val p = AppStore.palette
        val dialog = ComponentDialog(context, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)

        val backdrop = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(128, 0, 0, 0))
            setOnClickListener { dialog.dismiss() }
        }
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18f), context.dp(18f), context.dp(18f), context.dp(18f))
            background = roundedBg(
                fillColor = p.bgSurface,
                radiusPx = context.dpF(MiloRadius.DIALOG),
                strokeWidthPx = context.dp(0.8f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            isClickable = true
        }
        applySoftShadow(sheet, 20f)

        sheet.addView(
            TextView(context).apply {
                text = title
                textSize = MiloTypography.TITLE
                typeface = fontSemibold
                setTextColor(p.textPrimary)
            },
        )
        sheet.addView(
            TextView(context).apply {
                text = L("输入网址或选择常用站点", "Enter a URL or pick a recent site")
                textSize = 12f
                typeface = fontRegular
                setTextColor(p.textSecondary)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(4f)
                bottomMargin = context.dp(12f)
            },
        )

        val urlInput = EditText(context).apply {
            setText(initialUrl)
            hint = L("例如 github.com/login", "e.g. github.com/login")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = fontRegular
            setTextColor(p.textPrimary)
            setHintTextColor(p.textMuted)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            minimumHeight = context.dp(46f)
            setPadding(context.dp(13f), context.dp(10f), context.dp(13f), context.dp(10f))
            background = roundedBg(p.bgElevated, context.dpF(12f), context.dp(0.5f).coerceAtLeast(1), p.borderStrong)
            disableHandwritingPopup(this)
        }
        sheet.addView(urlInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(10f) })

        val recentSites = LiveBrowserManager.getRecentSites(context)
        if (recentSites.isNotEmpty()) {
            sheet.addView(
                TextView(context).apply {
                    text = L("常用站点（一键直达）", "Recent Sites")
                    textSize = 11.5f
                    typeface = fontMedium
                    setTextColor(p.textMuted)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(6f) },
            )
            val chipScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
            }
            val chipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (site in recentSites) {
                val chip = TextView(context).apply {
                    text = site.host
                    textSize = 12.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    gravity = Gravity.CENTER
                    minimumHeight = context.dp(38f)
                    setPadding(context.dp(12f), context.dp(7f), context.dp(12f), context.dp(7f))
                    background = roundedBg(p.bgElevated, context.dpF(11f), context.dp(0.5f).coerceAtLeast(1), p.borderStrong)
                    contentDescription = L("打开 ${site.host}", "Open ${site.host}")
                    setOnClickListener {
                        LiveBrowserManager.recordRecentSite(context, site.url)
                        dialog.dismiss()
                        onConfirm(site.url)
                    }
                }
                chipRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = context.dp(7f) })
            }
            chipScroll.addView(chipRow)
            sheet.addView(chipScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(14f) })
        }

        fun submitUrl() {
            val raw = urlInput.text?.toString()?.trim().orEmpty()
            val normalized = LiveBrowserManager.normalizeAddressBarInput(raw)
            if (normalized.isNotEmpty()) {
                LiveBrowserManager.recordRecentSite(context, normalized)
            }
            dialog.dismiss()
            onConfirm(normalized)
        }
        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                submitUrl()
                true
            } else {
                false
            }
        }

        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cancelBtn = TextView(context).apply {
            text = L("取消", "Cancel")
            textSize = 14f
            typeface = fontMedium
            gravity = Gravity.CENTER
            setTextColor(p.textSecondary)
            minimumHeight = context.dp(46f)
            background = roundedBg(p.bgElevated, context.dpF(12f))
            setOnClickListener { dialog.dismiss() }
        }
        val goBtn = TextView(context).apply {
            text = confirmLabel
            textSize = 14f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(p.onAccent)
            minimumHeight = context.dp(46f)
            background = roundedBg(p.accent, context.dpF(12f))
            setOnClickListener {
                submitUrl()
            }
        }
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8f) })
        btnRow.addView(goBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        sheet.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val maxCardW = minOf(
            context.resources.displayMetrics.widthPixels - context.dp(32f),
            context.dp(368f),
        )
        val modalLp = FrameLayout.LayoutParams(maxCardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        backdrop.addView(sheet, modalLp)
        ViewCompat.setOnApplyWindowInsetsListener(backdrop) { _, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            modalLp.topMargin = top + context.dp(16f)
            modalLp.bottomMargin = maxOf(nav, ime) + context.dp(16f)
            sheet.layoutParams = modalLp
            insets
        }
        dialog.setContentView(backdrop)
        dialog.window?.let { w ->
            WindowCompat.setDecorFitsSystemWindows(w, false)
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            @Suppress("DEPRECATION")
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            DisplayRefreshRateHelper.applyPeakRefreshRate(w, context, backdrop)
        }
        com.nexusai.app.core.registerManagedDialog(context = context, dialog = dialog)
        if (!isReduceMotionEnabled(context)) {
            sheet.alpha = 0f
            sheet.scaleX = 0.96f
            sheet.scaleY = 0.96f
            sheet.post {
                sheet.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(MiloMotion.QUICK_MS)
                    .setInterpolator(MiloMotion.EASE_OUT)
                    .start()
            }
        }
        dialog.show()
    }

    /**
     * Zero-LLM Secure Form dialog supporting Android System Autofill (Google Password Manager,
     * 1Password, Bitwarden, device keychain). Credentials go E2EE directly into host browser DOM.
     */
    fun showPrivateCredentialDialog(
        context: Context,
        sessionId: String,
        pageUrl: String,
    ) {
        val p = AppStore.palette
        val dialog = ComponentDialog(context, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)

        val backdrop = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(128, 0, 0, 0))
            setOnClickListener { dialog.dismiss() }
        }
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18f), context.dp(18f), context.dp(18f), context.dp(18f))
            background = roundedBg(
                fillColor = p.bgSurface,
                radiusPx = context.dpF(MiloRadius.DIALOG),
                strokeWidthPx = context.dp(0.8f).coerceAtLeast(1),
                strokeColor = p.borderStrong,
            )
            isClickable = true
        }
        applySoftShadow(sheet, 20f)

        sheet.addView(
            TextView(context).apply {
                val hostDisp = LiveBrowserManager.displayHost(pageUrl)
                text = L("私密填充 · $hostDisp", "Private Autofill · $hostDisp")
                textSize = MiloTypography.TITLE
                typeface = fontSemibold
                setTextColor(p.textPrimary)
            },
        )
        sheet.addView(
            TextView(context).apply {
                text = L(
                    "端到端加密直填网页，AI 不可见且不落盘。",
                    "End-to-end encrypted directly into the webpage. Never seen by AI or saved.",
                )
                textSize = 12f
                typeface = fontRegular
                setTextColor(p.textSecondary)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(4f)
                bottomMargin = context.dp(12f)
            },
        )

        fun makeField(hint: String, inputType: Int, autofillHint: String?): EditText =
            EditText(context).apply {
                this.hint = hint
                this.inputType = inputType
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = fontRegular
                setTextColor(p.textPrimary)
                setHintTextColor(p.textMuted)
                setSingleLine(true)
                minimumHeight = context.dp(46f)
                setPadding(context.dp(13f), context.dp(10f), context.dp(13f), context.dp(10f))
                background = roundedBg(p.bgElevated, context.dpF(12f), context.dp(0.5f).coerceAtLeast(1), p.borderStrong)
                disableHandwritingPopup(this)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && autofillHint != null) {
                    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
                    setAutofillHints(autofillHint)
                }
            }

        val userField = makeField(
            hint = L("账号 / 邮箱 / 手机号（可选）", "Username / Email / Phone (optional)"),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            autofillHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) View.AUTOFILL_HINT_USERNAME else null,
        )
        val pwdField = makeField(
            hint = L("密码（支持系统密码自动填充）", "Password (supports system autofill)"),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            autofillHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) View.AUTOFILL_HINT_PASSWORD else null,
        )
        val otpField = makeField(
            hint = L("短信 / 动态验证码（可选）", "SMS / 2FA code (optional)"),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            autofillHint = null,
        )

        sheet.addView(userField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(9f) })
        sheet.addView(pwdField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(9f) })
        sheet.addView(otpField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(10f) })

        var autoSubmit = true
        val autoSubmitChip = TextView(context).apply {
            text = L("✓ 填入后自动点击登录按钮", "✓ Auto-submit after filling")
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            setPadding(context.dp(10f), context.dp(8f), context.dp(10f), context.dp(8f))
            background = roundedBg(p.bgElevated, context.dpF(10f), context.dp(0.5f).coerceAtLeast(1), p.borderStrong)
            setOnClickListener {
                autoSubmit = !autoSubmit
                text = if (autoSubmit) L("✓ 填入后自动点击登录按钮", "✓ Auto-submit after filling") else L("○ 仅填入不自动提交", "○ Fill only, don't auto-submit")
            }
        }
        sheet.addView(autoSubmitChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = context.dp(14f) })

        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cancelBtn = TextView(context).apply {
            text = L("取消", "Cancel")
            textSize = 14f
            typeface = fontMedium
            gravity = Gravity.CENTER
            setTextColor(p.textSecondary)
            minimumHeight = context.dp(46f)
            background = roundedBg(p.bgElevated, context.dpF(12f))
            setOnClickListener { dialog.dismiss() }
        }
        val fillBtn = TextView(context).apply {
            text = L("加密填入网页", "Fill Encrypted")
            textSize = 14f
            typeface = fontSemibold
            gravity = Gravity.CENTER
            setTextColor(p.onAccent)
            minimumHeight = context.dp(46f)
            background = roundedBg(p.accent, context.dpF(12f))
        }
        fillBtn.setOnClickListener {
            val u = userField.text?.toString().orEmpty()
            val pw = pwdField.text?.toString().orEmpty()
            val otp = otpField.text?.toString().orEmpty()
            if (u.isEmpty() && pw.isEmpty() && otp.isEmpty()) {
                MiloToast.show(context, L("请至少填写账号、密码或验证码之一", "Enter at least a username, password, or code"))
                return@setOnClickListener
            }
            fillBtn.isEnabled = false
            fillBtn.text = L("正在加密填入…", "Filling securely…")
            LiveBrowserManager.fillCredentials(sessionId, u, pw, otp, autoSubmit) { ok, summary ->
                userField.setText("")
                pwdField.setText("")
                otpField.setText("")
                MiloToast.show(context, summary)
                if (ok) {
                    dialog.dismiss()
                } else {
                    fillBtn.isEnabled = true
                    fillBtn.text = L("加密填入网页", "Fill Encrypted")
                }
            }
        }
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8f) })
        btnRow.addView(fillBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        sheet.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val maxCardW = minOf(
            context.resources.displayMetrics.widthPixels - context.dp(32f),
            context.dp(368f),
        )
        val modalLp = FrameLayout.LayoutParams(maxCardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        backdrop.addView(sheet, modalLp)
        ViewCompat.setOnApplyWindowInsetsListener(backdrop) { _, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            modalLp.topMargin = top + context.dp(16f)
            modalLp.bottomMargin = maxOf(nav, ime) + context.dp(16f)
            sheet.layoutParams = modalLp
            insets
        }
        dialog.setContentView(backdrop)
        dialog.window?.let { w ->
            WindowCompat.setDecorFitsSystemWindows(w, false)
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            @Suppress("DEPRECATION")
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            DisplayRefreshRateHelper.applyPeakRefreshRate(w, context, backdrop)
        }
        com.nexusai.app.core.registerManagedDialog(context = context, dialog = dialog)
        if (!isReduceMotionEnabled(context)) {
            sheet.alpha = 0f
            sheet.scaleX = 0.96f
            sheet.scaleY = 0.96f
            sheet.post {
                sheet.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(MiloMotion.QUICK_MS)
                    .setInterpolator(MiloMotion.EASE_OUT)
                    .start()
            }
        }
        dialog.show()
    }

    private fun disableHandwritingPopup(editText: EditText) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { editText.isAutoHandwritingEnabled = false }
        }
    }

    private fun openInLocalCustomTab(context: Context, url: String, toolbarColor: Int) {
        val uri = com.nexusai.app.core.parseSafeExternalHttpUri(url) ?: return
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                val extras = android.os.Bundle().apply {
                    putBinder("android.support.customtabs.extra.SESSION", null)
                    putInt("android.support.customtabs.extra.TOOLBAR_COLOR", toolbarColor)
                    putInt("android.support.customtabs.extra.SHARE_STATE", 1)
                }
                putExtras(extras)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                copyToClipboard(context, url)
                MiloToast.show(context, L("已复制网页链接", "Copied webpage link"))
            }
        }
    }

    private fun showSoftKeyboard(context: Context, view: View) {
        view.post {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideSoftKeyboard(context: Context, view: View) {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun copyToClipboard(context: Context, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("milo_browser", value))
    }

    private fun readFromClipboard(context: Context): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
        val clip = cm.primaryClip ?: return ""
        if (clip.itemCount <= 0) return ""
        return clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    }

    private fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Boolean = runCatching {
        val name = "Milo_Browser_${System.currentTimeMillis()}.png"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Milo")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Milo").apply { mkdirs() }
            FileOutputStream(File(dir, name)).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            true
        }
    }.getOrDefault(false)
}
