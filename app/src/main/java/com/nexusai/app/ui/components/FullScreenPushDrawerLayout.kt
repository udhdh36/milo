package com.nexusai.app.ui.components

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.state.AppStore
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-screen anywhere-swipe 1:1 push-slide sidebar powered by C++20 NDK spring physics
 * and GPU hardware layers (zero requestLayout during swipe/fling).
 */
class FullScreenPushDrawerLayout(context: Context) : FrameLayout(context) {

    var isSwipeEnabled: Boolean = true
    var onBeginOpenDrag: (() -> Unit)? = null
    var onOpenStateChanged: ((Boolean) -> Unit)? = null

    val drawerWidthPx: Int = (context.resources.displayMetrics.widthPixels * 0.80f)
        .roundToInt()
        .coerceAtMost(dp(328f))

    private val drawerWrapper = FrameLayout(context).apply {
        visibility = View.INVISIBLE
    }
    private val drawerRightSeam = View(context)
    private val mainHost = FrameLayout(context)
    private val mainScrimView = View(context).apply {
        setBackgroundColor(0xFF000000.toInt())
        alpha = 0f
        visibility = View.GONE
    }

    private enum class DragAxis { NONE, HORIZONTAL, VERTICAL }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocityTracker: VelocityTracker? = null
    private val tmpLoc = IntArray(2)

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var dragAxis = DragAxis.NONE
    private var downX = 0f
    private var downY = 0f
    private var dragAnchorX = 0f
    private var startOpenPx = 0f
    private var currentOpenPx = 0f
    private var layersActive = false

    var isOpen: Boolean = false
        private set

    private val springAnimator = ChoreographerSpringAnimator(
        stiffness = 520f,
        dampingRatio = 1.0f,
        onUpdate = { pos -> applyOpenPx(pos) },
        onSettle = {
            releaseHardwareLayers()
            if (currentOpenPx <= 0.5f) {
                applyOpenPx(0f)
                isOpen = false
                drawerWrapper.visibility = View.INVISIBLE
                mainScrimView.visibility = View.GONE
                onOpenStateChanged?.invoke(false)
            } else {
                applyOpenPx(drawerWidthPx.toFloat())
                isOpen = true
                onOpenStateChanged?.invoke(true)
            }
        },
    )

    init {
        drawerWrapper.addView(
            drawerRightSeam,
            LayoutParams(dp(0.75f).coerceAtLeast(1), LayoutParams.MATCH_PARENT, Gravity.END),
        )

        mainScrimView.setOnClickListener {
            if (isOpen) {
                closeDrawer(animate = true)
            }
        }

        addView(drawerWrapper, LayoutParams(drawerWidthPx, LayoutParams.MATCH_PARENT, Gravity.START))
        addView(mainHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(mainScrimView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        applyOpenPx(0f)
        applyTheme()
    }

    fun setDrawerContent(view: View) {
        while (drawerWrapper.childCount > 1) {
            drawerWrapper.removeViewAt(0)
        }
        drawerWrapper.addView(view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        drawerRightSeam.bringToFront()
    }

    fun setMainContent(view: View) {
        mainHost.removeAllViews()
        mainHost.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun applyTheme() {
        val p = AppStore.palette
        drawerRightSeam.setBackgroundColor(p.border)
    }

    fun openDrawer(animate: Boolean = true) {
        if (currentOpenPx <= 0.5f) {
            onBeginOpenDrag?.invoke()
        }
        drawerWrapper.visibility = View.VISIBLE
        mainScrimView.visibility = View.VISIBLE
        isOpen = true
        onOpenStateChanged?.invoke(true)
        if (animate) {
            enableHardwareLayers()
            springAnimator.animateTo(currentOpenPx, drawerWidthPx.toFloat())
        } else {
            springAnimator.snapTo(drawerWidthPx.toFloat())
            releaseHardwareLayers()
        }
    }

    fun closeDrawer(animate: Boolean = true) {
        if (!isOpen && currentOpenPx <= 0.5f) return
        isOpen = false
        onOpenStateChanged?.invoke(false)
        if (animate) {
            enableHardwareLayers()
            springAnimator.animateTo(currentOpenPx, 0f)
        } else {
            springAnimator.snapTo(0f)
            drawerWrapper.visibility = View.INVISIBLE
            mainScrimView.visibility = View.GONE
            releaseHardwareLayers()
        }
    }

    fun onPredictiveBackStarted() {
        springAnimator.stop()
        drawerWrapper.visibility = View.VISIBLE
        mainScrimView.visibility = View.VISIBLE
        enableHardwareLayers()
    }

    fun onPredictiveBackProgressed(progress: Float) {
        val targetOpen = drawerWidthPx * (1f - progress * 0.48f)
        applyOpenPx(targetOpen)
    }

    fun onPredictiveBackCancelled() {
        drawerWrapper.visibility = View.VISIBLE
        mainScrimView.visibility = View.VISIBLE
        isOpen = true
        enableHardwareLayers()
        springAnimator.animateTo(currentOpenPx, drawerWidthPx.toFloat())
    }

    private fun applyOpenPx(openPx: Float) {
        val clamped = openPx.coerceIn(0f, drawerWidthPx.toFloat())
        currentOpenPx = clamped
        val fraction = (clamped / drawerWidthPx.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)

        mainHost.translationX = clamped
        mainScrimView.translationX = clamped
        mainScrimView.alpha = fraction * 0.32f
        drawerWrapper.translationX = -drawerWidthPx.toFloat() + clamped
    }

    private fun enableHardwareLayers() {
        if (!layersActive) {
            layersActive = true
            drawerWrapper.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            mainHost.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun releaseHardwareLayers() {
        if (layersActive) {
            layersActive = false
            drawerWrapper.setLayerType(View.LAYER_TYPE_NONE, null)
            mainHost.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun ensureVelocityTracker(): VelocityTracker =
        velocityTracker ?: VelocityTracker.obtain().also { velocityTracker = it }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun handleSecondaryPointerUp(ev: MotionEvent, updateDragAnchor: Boolean) {
        val actionIndex = ev.actionIndex
        val pointerId = ev.getPointerId(actionIndex)
        if (pointerId == activePointerId) {
            val newIndex = if (actionIndex == 0) 1 else 0
            if (newIndex < ev.pointerCount) {
                activePointerId = ev.getPointerId(newIndex)
                val nx = ev.getX(newIndex)
                val ny = ev.getY(newIndex)
                downX = nx
                downY = ny
                if (updateDragAnchor) {
                    dragAnchorX = nx
                    startOpenPx = currentOpenPx
                }
            } else {
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isSwipeEnabled && !isOpen && currentOpenPx <= 0.5f) {
            return false
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                recycleVelocityTracker()
                ensureVelocityTracker().addMovement(ev)
                downX = ev.x
                downY = ev.y
                dragAnchorX = ev.x
                startOpenPx = currentOpenPx
                dragAxis = DragAxis.NONE

                if ((isSwipeEnabled || isOpen) &&
                    springAnimator.isRunning &&
                    currentOpenPx > dpF(2f) &&
                    currentOpenPx < drawerWidthPx - dpF(2f)
                ) {
                    springAnimator.stop()
                    dragAxis = DragAxis.HORIZONTAL
                    enableHardwareLayers()
                    return true
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                handleSecondaryPointerUp(ev, dragAxis == DragAxis.HORIZONTAL)
            }

            MotionEvent.ACTION_MOVE -> {
                ensureVelocityTracker().addMovement(ev)
                if (dragAxis == DragAxis.VERTICAL) return false
                val pIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) ev.findPointerIndex(activePointerId) else 0
                if (pIdx < 0) return false

                val curX = ev.getX(pIdx)
                val curY = ev.getY(pIdx)
                val dx = curX - downX
                val dy = curY - downY
                if (dragAxis == DragAxis.NONE) {
                    if (abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.05f) {
                        dragAxis = DragAxis.VERTICAL
                        return false
                    }
                    val wantOpen = isSwipeEnabled && !isOpen && dx > touchSlop * 1.25f && abs(dx) > abs(dy) * 1.6f
                    val wantClose = isOpen && dx < -touchSlop && abs(dx) > abs(dy) * 1.35f
                    if (wantOpen && canChildScrollHorizontallyAt(mainHost, -1, ev.rawX, ev.rawY)) {
                        dragAxis = DragAxis.VERTICAL
                        return false
                    }
                    if (wantOpen || wantClose) {
                        dragAxis = DragAxis.HORIZONTAL
                        dragAnchorX = curX
                        startOpenPx = currentOpenPx
                        if (wantOpen) {
                            onBeginOpenDrag?.invoke()
                        }
                        drawerWrapper.visibility = View.VISIBLE
                        mainScrimView.visibility = View.VISIBLE
                        enableHardwareLayers()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragAxis = DragAxis.NONE
                activePointerId = MotionEvent.INVALID_POINTER_ID
                recycleVelocityTracker()
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val tracker = ensureVelocityTracker()
        tracker.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_UP -> {
                handleSecondaryPointerUp(event, dragAxis == DragAxis.HORIZONTAL)
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragAxis == DragAxis.HORIZONTAL) {
                    val pIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) event.findPointerIndex(activePointerId) else 0
                    if (pIdx < 0) return true
                    val deltaX = event.getX(pIdx) - dragAnchorX
                    applyOpenPx(startOpenPx + deltaX)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragAxis == DragAxis.HORIZONTAL) {
                    val isCancel = event.actionMasked == MotionEvent.ACTION_CANCEL
                    dragAxis = DragAxis.NONE
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    val vx = if (isCancel) {
                        0f
                    } else {
                        tracker.computeCurrentVelocity(1000)
                        tracker.xVelocity.coerceIn(-6500f, 6500f)
                    }
                    recycleVelocityTracker()
                    val flingThreshold = dpF(360f)

                    val wasOpen = isOpen
                    val targetOpen = when {
                        isCancel -> wasOpen
                        vx > flingThreshold -> true
                        vx < -flingThreshold -> false
                        else -> currentOpenPx > drawerWidthPx * 0.36f
                    }
                    if (targetOpen != wasOpen) {
                        HapticsEngine.selectionTick(this)
                    }

                    isOpen = targetOpen
                    if (targetOpen) {
                        drawerWrapper.visibility = View.VISIBLE
                        mainScrimView.visibility = View.VISIBLE
                    }
                    onOpenStateChanged?.invoke(targetOpen)

                    val targetPx = if (targetOpen) drawerWidthPx.toFloat() else 0f
                    enableHardwareLayers()
                    springAnimator.animateTo(currentOpenPx, targetPx, initialVelocity = vx)
                    return true
                }
                activePointerId = MotionEvent.INVALID_POINTER_ID
                recycleVelocityTracker()
            }
        }
        return super.onTouchEvent(event)
    }

    private fun canChildScrollHorizontallyAt(
        view: View,
        direction: Int,
        rawX: Float,
        rawY: Float,
    ): Boolean {
        if (!view.isShown || view.width <= 0 || view.height <= 0) return false
        view.getLocationOnScreen(tmpLoc)
        val left = tmpLoc[0].toFloat()
        val top = tmpLoc[1].toFloat()
        if (rawX < left || rawX > left + view.width || rawY < top || rawY > top + view.height) {
            return false
        }
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                if (canChildScrollHorizontallyAt(child, direction, rawX, rawY)) {
                    return true
                }
            }
        }
        return view !== mainHost && (
            view.canScrollHorizontally(direction) ||
                (view is android.widget.TextView && view.hasSelection())
            )
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        springAnimator.stop()
        recycleVelocityTracker()
        releaseHardwareLayers()
    }
}
