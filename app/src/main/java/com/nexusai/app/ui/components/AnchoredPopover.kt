package com.nexusai.app.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.PopupWindow
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.state.AppStore
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * In-window anchored spring popover overlay hosted in a focusable INPUT_METHOD_NOT_NEEDED
 * PopupWindow so Android system Back gestures/buttons dismiss popovers BEFORE hiding the IME,
 * while tracking anchor views or long-press touch points at 120Hz via C++20 physics.
 */
object AnchoredPopover {

    interface Handle {
        fun dismiss()
    }

    private class PopoverEntry(
        val anchorView: View,
        val isPointAnchored: Boolean,
        val offsetXInAnchor: Float,
        val offsetYInAnchor: Float,
        val overlay: FrameLayout,
        val scrimView: View,
        val slot: PopoverCardSlot,
        val cardWidthPx: Int,
        val openUpward: Boolean,
        val isDark: Boolean,
        val safeTopScreen: Int,
        val gapPx: Int,
        val sideMarginPx: Int,
        val spring: ChoreographerSpringAnimator,
        var closeAnimator: ValueAnimator? = null,
        var currentPivotX: Float = 0f,
        var anchorFollowDx: Float = 0f,
        var anchorFollowDy: Float = 0f,
        var progress: Float = 0f,
        var dismissing: Boolean = false,
        val onProgress: ((Float) -> Unit)?,
        val onDismiss: (() -> Unit)?,
    )

    private val activeStack = mutableListOf<PopoverEntry>()
    private var sharedPopup: SpringPopupWindow? = null
    private var popupStageRef: java.lang.ref.WeakReference<FrameLayout>? = null
    private var observedDecorRef: java.lang.ref.WeakReference<View>? = null
    private val popupStage: FrameLayout? get() = popupStageRef?.get()
    private val observedDecor: View? get() = observedDecorRef?.get()
    private var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var stagePreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private val tmpStageLoc = IntArray(2)
    private val tmpAnchorLoc = IntArray(2)
    private val tmpDecorLoc = IntArray(2)

    fun isAnyOpen(): Boolean = activeStack.any { !it.dismissing }

    fun dismissTop(): Boolean {
        val top = activeStack.lastOrNull { !it.dismissing } ?: return false
        dismissEntry(top)
        return true
    }

    fun dismissAll() {
        activeStack.toList().asReversed().forEach { dismissEntry(it) }
    }

    fun dismissAllImmediate() {
        val entries = activeStack.toList()
        activeStack.clear()
        entries.forEach { entry ->
            entry.spring.stop()
            entry.closeAnimator?.cancel()
            entry.closeAnimator = null
            popupStage?.removeView(entry.overlay)
            entry.onProgress?.invoke(0f)
            entry.onDismiss?.invoke()
        }
        teardownPopupIfEmpty()
    }

    private fun handleSystemBackDismiss(): Boolean {
        val topActive = activeStack.lastOrNull { !it.dismissing }
        if (topActive != null) {
            dismissEntry(topActive)
            return true
        }
        dismissAllImmediate()
        return false
    }

    fun show(
        context: Context,
        anchorView: View,
        preferredWidthDp: Float = 296f,
        onProgress: ((Float) -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        contentBuilder: (dismiss: () -> Unit) -> View,
    ): Handle? = showInternal(
        context = context,
        anchorView = anchorView,
        isPointAnchored = false,
        screenX = 0f,
        screenY = 0f,
        preferredWidthDp = preferredWidthDp,
        onProgress = onProgress,
        onDismiss = onDismiss,
        contentBuilder = contentBuilder,
    )

    fun showAtPoint(
        context: Context,
        anchorView: View,
        screenX: Float,
        screenY: Float,
        preferredWidthDp: Float = 236f,
        onProgress: ((Float) -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        contentBuilder: (dismiss: () -> Unit) -> View,
    ): Handle? = showInternal(
        context = context,
        anchorView = anchorView,
        isPointAnchored = true,
        screenX = screenX,
        screenY = screenY,
        preferredWidthDp = preferredWidthDp,
        onProgress = onProgress,
        onDismiss = onDismiss,
        contentBuilder = contentBuilder,
    )

    private fun showInternal(
        context: Context,
        anchorView: View,
        isPointAnchored: Boolean,
        screenX: Float,
        screenY: Float,
        preferredWidthDp: Float,
        onProgress: ((Float) -> Unit)?,
        onDismiss: (() -> Unit)?,
        contentBuilder: (dismiss: () -> Unit) -> View,
    ): Handle? {
        val activity = context.findActivity() ?: return null
        val decorView = activity.window?.decorView ?: return null
        if (decorView.windowToken == null || decorView.width <= 0 || decorView.height <= 0) return null

        val stage = ensureSharedPopup(context, decorView) ?: return null

        val containerRef: View = if (stage.width > 0 && stage.height > 0) stage else decorView
        containerRef.getLocationOnScreen(tmpStageLoc)
        anchorView.getLocationOnScreen(tmpAnchorLoc)

        val stageW = containerRef.width
        val stageH = containerRef.height
        val offsetXInAnchor = if (isPointAnchored) screenX - tmpAnchorLoc[0] else 0f
        val offsetYInAnchor = if (isPointAnchored) screenY - tmpAnchorLoc[1] else 0f

        val halo = decorView.dp(10f)
        val anchorLeft = tmpAnchorLoc[0] - tmpStageLoc[0]
        val anchorTop = if (isPointAnchored) {
            (screenY - tmpStageLoc[1]).roundToInt() - halo
        } else {
            tmpAnchorLoc[1] - tmpStageLoc[1]
        }
        val anchorWidth = anchorView.width.coerceAtLeast(decorView.dp(24f))
        val anchorHeight = anchorView.height.coerceAtLeast(decorView.dp(24f))
        val anchorBottom = if (isPointAnchored) {
            (screenY - tmpStageLoc[1]).roundToInt() + halo
        } else {
            anchorTop + anchorHeight
        }
        val anchorCenterX = if (isPointAnchored) {
            screenX - tmpStageLoc[0]
        } else {
            anchorLeft + anchorWidth * 0.5f
        }

        val insets = ViewCompat.getRootWindowInsets(decorView)
        val topBarInset = insets
            ?.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            ?.top ?: 0
        val imeBottom = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val navBottom = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0

        val gap = decorView.dp(8f)
        val topBreath = if (imeBottom > navBottom + decorView.dp(60f)) decorView.dp(18f) else gap
        val decorLoc = IntArray(2)
        decorView.getLocationOnScreen(decorLoc)
        val safeTopScreen = decorLoc[1] + topBarInset + topBreath
        val safeBottomScreen = decorLoc[1] + decorView.height - max(imeBottom, navBottom) - gap

        val safeTopInRef = (safeTopScreen - tmpStageLoc[1]).coerceAtLeast(gap)
        val safeBottomInRef = (safeBottomScreen - tmpStageLoc[1]).coerceAtMost(stageH - gap)

        val spaceAbove = (anchorTop - gap - safeTopInRef).coerceAtLeast(0)
        val spaceBelow = (safeBottomInRef - (anchorBottom + gap)).coerceAtLeast(0)

        val sideMargin = decorView.dp(12f)
        val cardWidthPx = decorView.dp(preferredWidthDp)
            .coerceAtMost((stageW - sideMargin * 2).coerceAtLeast(decorView.dp(180f)))

        val isDark = AppStore.palette.isDark
        val overlay = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val scrimView = View(context).apply {
            setBackgroundColor(0xFF000000.toInt())
            alpha = 0f
        }
        overlay.addView(
            scrimView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )

        val provisionalMaxH = max(spaceAbove, spaceBelow).coerceAtLeast(decorView.dp(150f))
        val slot = PopoverCardSlot(context, cardWidthPx, provisionalMaxH)
        var entryRef: PopoverEntry? = null
        var dismissedDuringBuild = false
        val dismissSelf: () -> Unit = {
            val active = entryRef
            if (active != null) {
                dismissEntry(active)
            } else {
                dismissedDuringBuild = true
            }
        }

        val cardView = contentBuilder(dismissSelf).apply {
            isClickable = true
            isFocusable = true
        }
        if (dismissedDuringBuild) {
            teardownPopupIfEmpty()
            return null
        }
        slot.addView(
            cardView,
            FrameLayout.LayoutParams(cardWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT),
        )

        slot.measure(
            View.MeasureSpec.makeMeasureSpec(cardWidthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(provisionalMaxH, View.MeasureSpec.AT_MOST),
        )
        val measuredH = slot.measuredHeight.coerceAtLeast(decorView.dp(48f))

        val openUpward = if (isPointAnchored) {
            spaceBelow < measuredH && spaceAbove > spaceBelow
        } else {
            spaceAbove >= spaceBelow || spaceBelow < decorView.dp(180f)
        }
        val finalMaxH = (if (openUpward) spaceAbove else spaceBelow).coerceAtLeast(decorView.dp(150f))
        if (finalMaxH != provisionalMaxH) {
            slot.updateMaxHeight(finalMaxH)
            slot.measure(
                View.MeasureSpec.makeMeasureSpec(cardWidthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(finalMaxH, View.MeasureSpec.AT_MOST),
            )
        }

        val initialHeight = slot.measuredHeight.coerceAtLeast(decorView.dp(48f))
        val cardLeft = (anchorCenterX - cardWidthPx * 0.5f)
            .roundToInt()
            .coerceIn(sideMargin, (stageW - sideMargin - cardWidthPx).coerceAtLeast(sideMargin))
        val initialTop = if (openUpward) {
            (anchorTop - gap - initialHeight).coerceAtLeast(safeTopInRef)
        } else {
            (anchorBottom + gap).coerceAtMost((safeBottomInRef - initialHeight).coerceAtLeast(safeTopInRef))
        }

        val slotParams = FrameLayout.LayoutParams(cardWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = cardLeft
            topMargin = initialTop
        }
        overlay.addView(slot, slotParams)

        val pivotX = (anchorCenterX - cardLeft)
            .coerceIn(decorView.dpF(18f), (cardWidthPx - decorView.dpF(18f)).coerceAtLeast(decorView.dpF(18f)))
        slot.pivotX = pivotX
        slot.pivotY = if (openUpward) initialHeight.toFloat() else 0f

        val spring = ChoreographerSpringAnimator(
            stiffness = MiloMotion.SPRING_SNAPPY_STIFFNESS,
            dampingRatio = MiloMotion.SPRING_SNAPPY_DAMPING,
            onUpdate = { pos ->
                entryRef?.let { applyFrame(it, (pos / MiloMotion.SPRING_NORM_SCALE).coerceIn(0f, 1.05f)) }
            },
            onSettle = {
                entryRef?.let {
                    if (it.dismissing) {
                        finalizeRemoval(it)
                    } else {
                        applyFrame(it, 1f)
                    }
                }
            },
        )

        val entry = PopoverEntry(
            anchorView = anchorView,
            isPointAnchored = isPointAnchored,
            offsetXInAnchor = offsetXInAnchor,
            offsetYInAnchor = offsetYInAnchor,
            overlay = overlay,
            scrimView = scrimView,
            slot = slot,
            cardWidthPx = cardWidthPx,
            openUpward = openUpward,
            isDark = isDark,
            safeTopScreen = safeTopScreen,
            gapPx = gap,
            sideMarginPx = sideMargin,
            spring = spring,
            currentPivotX = pivotX,
            onProgress = onProgress,
            onDismiss = onDismiss,
        )
        entryRef = entry

        slot.addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            v.pivotX = entry.currentPivotX
            v.pivotY = if (openUpward) v.height.toFloat() else 0f
            if ((bottom - top) != (oldBottom - oldTop) || (right - left) != (oldRight - oldLeft)) {
                syncAllAnchors()
            }
        }

        scrimView.setOnClickListener { dismissEntry(entry) }
        activeStack.add(entry)
        stage.addView(
            overlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )

        if (ValueAnimator.areAnimatorsEnabled()) {
            applyFrame(entry, 0f)
            spring.animateTo(0f, MiloMotion.SPRING_NORM_SCALE)
        } else {
            applyFrame(entry, 1f)
        }

        return object : Handle {
            override fun dismiss() = dismissEntry(entry)
        }
    }

    private fun ensureSharedPopup(context: Context, decorView: View): FrameLayout? {
        val existingStage = popupStage
        val existingPopup = sharedPopup
        if (existingStage != null && existingPopup != null && existingPopup.isShowing) {
            return existingStage
        }
        val stage = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val popup = SpringPopupWindow(
            contentView = stage,
            width = ViewGroup.LayoutParams.MATCH_PARENT,
            height = ViewGroup.LayoutParams.MATCH_PARENT,
        ).apply {
            onInterceptDismiss = { handleSystemBackDismiss() }
        }
        try {
            popup.showAtLocation(decorView, Gravity.NO_GRAVITY, 0, 0)
            DisplayRefreshRateHelper.applyPeakRefreshRate(popup, context, stage)
        } catch (_: Throwable) {
            return null
        }

        popupStageRef = java.lang.ref.WeakReference(stage)
        sharedPopup = popup

        if (preDrawListener == null) {
            val listener = ViewTreeObserver.OnPreDrawListener {
                syncAllAnchors()
                true
            }
            preDrawListener = listener
            observedDecorRef = java.lang.ref.WeakReference(decorView)
            decorView.viewTreeObserver.addOnPreDrawListener(listener)
        }
        if (stagePreDrawListener == null) {
            val stageListener = ViewTreeObserver.OnPreDrawListener {
                syncAllAnchors()
                true
            }
            stagePreDrawListener = stageListener
            stage.viewTreeObserver.addOnPreDrawListener(stageListener)
        }
        return stage
    }

    private fun syncAllAnchors() {
        val stage = popupStage ?: return
        if (stage.width <= 0 || stage.height <= 0 || activeStack.isEmpty()) return

        stage.getLocationOnScreen(tmpStageLoc)
        val stageScreenX = tmpStageLoc[0]
        val stageScreenY = tmpStageLoc[1]
        val stageW = stage.width
        val stageH = stage.height
        val halo = stage.dp(10f)

        val decor = observedDecor
        val dynamicSafeBottomScreen: Int? = if (decor != null && decor.height > 0) {
            decor.getLocationOnScreen(tmpDecorLoc)
            val insets = ViewCompat.getRootWindowInsets(decor)
            val imeBottom = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            val navBottom = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            tmpDecorLoc[1] + decor.height - max(imeBottom, navBottom)
        } else {
            null
        }

        for (entry in activeStack.toList()) {
            if (entry.dismissing) continue
            val anchor = entry.anchorView
            if (!anchor.isAttachedToWindow) {
                dismissEntry(entry)
                continue
            }
            if (entry.slot.height <= 0) continue

            anchor.getLocationOnScreen(tmpAnchorLoc)
            val anchorTopInStage: Int
            val anchorBottomInStage: Int
            val anchorCenterXInStage: Float
            if (entry.isPointAnchored) {
                val py = (tmpAnchorLoc[1] - stageScreenY) + entry.offsetYInAnchor
                anchorTopInStage = py.roundToInt() - halo
                anchorBottomInStage = py.roundToInt() + halo
                anchorCenterXInStage = (tmpAnchorLoc[0] - stageScreenX) + entry.offsetXInAnchor
            } else {
                anchorTopInStage = tmpAnchorLoc[1] - stageScreenY
                anchorBottomInStage = anchorTopInStage + anchor.height
                anchorCenterXInStage = (tmpAnchorLoc[0] - stageScreenX) + anchor.width * 0.5f
            }

            val desiredLeft = (anchorCenterXInStage - entry.cardWidthPx * 0.5f)
                .roundToInt()
                .coerceIn(entry.sideMarginPx, (stageW - entry.sideMarginPx - entry.cardWidthPx).coerceAtLeast(entry.sideMarginPx))
            val newDx = (desiredLeft - entry.slot.left).toFloat()

            val safeTopInStage = (entry.safeTopScreen - stageScreenY).coerceAtLeast(entry.gapPx)
            val safeBottomInStage = if (dynamicSafeBottomScreen != null) {
                (dynamicSafeBottomScreen - entry.gapPx - stageScreenY).coerceAtMost(stageH - entry.gapPx)
            } else {
                stageH - entry.gapPx
            }
            val desiredTop = if (entry.openUpward) {
                (anchorTopInStage - entry.gapPx - entry.slot.height).coerceAtLeast(safeTopInStage)
            } else {
                (anchorBottomInStage + entry.gapPx)
                    .coerceAtMost((safeBottomInStage - entry.slot.height).coerceAtLeast(safeTopInStage))
                    .coerceAtLeast(safeTopInStage)
            }
            val newDy = (desiredTop - entry.slot.top).toFloat()

            val pivotX = (anchorCenterXInStage - desiredLeft)
                .coerceIn(stage.dpF(18f), (entry.cardWidthPx - stage.dpF(18f)).coerceAtLeast(stage.dpF(18f)))
            entry.currentPivotX = pivotX
            entry.slot.pivotX = pivotX

            if (abs(newDx - entry.anchorFollowDx) > 0.25f || abs(newDy - entry.anchorFollowDy) > 0.25f) {
                entry.anchorFollowDx = newDx
                entry.anchorFollowDy = newDy
                applyFrame(entry, entry.progress)
            }
        }
    }

    private fun applyFrame(entry: PopoverEntry, t: Float) {
        entry.progress = t
        val maxScrimAlpha = if (entry.isDark) 0.34f else 0.10f
        if (entry.dismissing) {
            val norm = t.coerceIn(0f, 1f)
            val scale = 0.90f + 0.10f * norm
            val shift = entry.overlay.dpF(6f) * (1f - norm)

            entry.slot.scaleX = scale
            entry.slot.scaleY = scale
            entry.slot.alpha = norm
            entry.slot.translationX = entry.anchorFollowDx
            entry.slot.translationY = entry.anchorFollowDy + (if (entry.openUpward) shift else -shift)
            entry.scrimView.alpha = maxScrimAlpha * norm
            entry.onProgress?.invoke(norm)
        } else {
            val clamped = t.coerceIn(0f, 1.04f)
            val norm = t.coerceIn(0f, 1f)
            val scale = 0.88f + 0.12f * clamped
            val alpha = (t * 1.3f).coerceIn(0f, 1f)
            val shift = entry.overlay.dpF(6f) * (1f - norm)

            entry.slot.scaleX = scale
            entry.slot.scaleY = scale
            entry.slot.alpha = alpha
            entry.slot.translationX = entry.anchorFollowDx
            entry.slot.translationY = entry.anchorFollowDy + (if (entry.openUpward) shift else -shift)
            entry.scrimView.alpha = maxScrimAlpha * norm
            entry.onProgress?.invoke(alpha)
        }
    }

    private fun dismissEntry(entry: PopoverEntry) {
        if (entry.dismissing) return
        entry.dismissing = true
        entry.scrimView.isClickable = false
        entry.spring.stop()
        val startT = entry.progress.coerceIn(0f, 1f)
        if (startT <= 0.001f || !ValueAnimator.areAnimatorsEnabled()) {
            finalizeRemoval(entry)
            return
        }
        val anim = ValueAnimator.ofFloat(startT, 0f).apply {
            duration = MiloMotion.QUICK_MS
            interpolator = MiloMotion.EASE_OUT
            addUpdateListener { va ->
                applyFrame(entry, va.animatedValue as Float)
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        finalizeRemoval(entry)
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        finalizeRemoval(entry)
                    }
                },
            )
        }
        entry.closeAnimator = anim
        anim.start()
    }

    private fun finalizeRemoval(entry: PopoverEntry) {
        entry.spring.stop()
        entry.closeAnimator?.removeAllListeners()
        entry.closeAnimator = null
        val stage = popupStage
        if (stage != null && entry.overlay.parent === stage) {
            stage.removeView(entry.overlay)
        }
        val removed = activeStack.remove(entry)
        if (removed) {
            entry.onProgress?.invoke(0f)
            entry.onDismiss?.invoke()
        }
        teardownPopupIfEmpty()
    }

    private fun teardownPopupIfEmpty() {
        if (activeStack.isNotEmpty()) return
        preDrawListener?.let { listener ->
            observedDecor?.viewTreeObserver?.let { vto ->
                if (vto.isAlive) {
                    vto.removeOnPreDrawListener(listener)
                }
            }
        }
        preDrawListener = null
        stagePreDrawListener?.let { listener ->
            popupStage?.viewTreeObserver?.let { vto ->
                if (vto.isAlive) {
                    vto.removeOnPreDrawListener(listener)
                }
            }
        }
        stagePreDrawListener = null
        observedDecorRef = null
        sharedPopup?.performRealDismiss()
        sharedPopup = null
        popupStageRef = null
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext?.findActivity()
        else -> null
    }

    private class SpringPopupWindow(
        contentView: View,
        width: Int,
        height: Int,
    ) : PopupWindow(contentView, width, height, true) {

        var onInterceptDismiss: (() -> Boolean)? = null
        private var allowRealDismiss = false

        init {
            inputMethodMode = INPUT_METHOD_NOT_NEEDED
            isClippingEnabled = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            animationStyle = 0
        }

        override fun dismiss() {
            if (allowRealDismiss) {
                super.dismiss()
                return
            }
            if (onInterceptDismiss?.invoke() != true) {
                performRealDismiss()
            }
        }

        fun performRealDismiss() {
            allowRealDismiss = true
            try {
                if (isShowing) {
                    super.dismiss()
                }
            } catch (_: Throwable) {
                // Window already detached during Activity tear-down
            }
        }
    }

    private class PopoverCardSlot(
        context: Context,
        private val maxWidthPx: Int,
        private var maxHeightPx: Int,
    ) : FrameLayout(context) {
        init {
            clipChildren = false
            clipToPadding = false
        }

        fun updateMaxHeight(newMaxHeightPx: Int) {
            maxHeightPx = newMaxHeightPx
            requestLayout()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(maxWidthPx, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST),
            )
        }
    }
}
