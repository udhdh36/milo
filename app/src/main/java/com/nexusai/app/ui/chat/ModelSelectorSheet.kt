package com.nexusai.app.ui.chat

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.ThemePalette
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ModelOption
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.SessionModelConfig
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.MiloToast
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Computes each slot's width inside the provider bar so 1..4 providers fill the bar
 * evenly and >4 providers align cleanly to 4 visible columns per viewport width.
 */
internal fun computeProviderSlotWidthPx(
    innerTrackWidthPx: Int,
    providerCount: Int,
    maxVisibleSlots: Int = 4,
): Int {
    if (innerTrackWidthPx <= 0 || providerCount <= 0) return 0
    val visibleCols = providerCount.coerceIn(1, maxVisibleSlots.coerceAtLeast(1))
    return innerTrackWidthPx / visibleCols
}

/**
 * Computes the clamped target height of the framed model-list card so switching between
 * providers with differing model counts springs smoothly to the exact visible height.
 */
internal fun computeModelCardTargetHeightPx(
    naturalContentHeightPx: Int,
    maxAllowedHeightPx: Int,
    scrollable: Boolean,
): Int {
    val safeNatural = naturalContentHeightPx.coerceAtLeast(0)
    if (!scrollable || maxAllowedHeightPx <= 0 || maxAllowedHeightPx == Int.MAX_VALUE) {
        return safeNatural
    }
    return safeNatural.coerceAtMost(maxAllowedHeightPx)
}

private fun popoverTrackBg(context: Context, p: ThemePalette) = if (p.isDark) {
    roundedBg(
        fillColor = p.bgChat,
        radiusPx = context.dpF(MiloRadius.SEGMENTED_TRACK),
        strokeWidthPx = context.dp(0.75f).coerceAtLeast(1),
        strokeColor = p.border,
    )
} else {
    roundedBg(p.segmentedTrackBg, context.dpF(MiloRadius.SEGMENTED_TRACK))
}

private fun modelCardBg(context: Context, p: ThemePalette) = if (p.isDark) {
    roundedBg(
        fillColor = p.bgElevated,
        radiusPx = context.dpF(MiloRadius.MD),
        strokeWidthPx = context.dp(0.75f).coerceAtLeast(1),
        strokeColor = p.border,
    )
} else {
    roundedBg(p.bgElevated, context.dpF(MiloRadius.MD))
}

/**
 * Persistent horizontal segmented track with a 120Hz C++20 spring-gliding active pill
 * (scaled by [MiloMotion.SPRING_NORM_SCALE] to eliminate end-settle snapping).
 */
private class SlidingSegmentedBar(
    context: Context,
    private val palette: ThemePalette,
    drawTrackChrome: Boolean = true,
) : LinearLayout(context) {

    private var selectedIndex = 0
    private var springIndex = 0f
    private var initializedSelection = false

    private val pillRadiusPx = dpF(MiloRadius.SM)
    private val pillRect = RectF()
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = palette.segmentedActiveBg
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x12000000
    }
    private val shadowOffsetY = dpF(1f)

    private val pillSpring = ChoreographerSpringAnimator(
        stiffness = MiloMotion.SPRING_SNAPPY_STIFFNESS,
        dampingRatio = MiloMotion.SPRING_SNAPPY_DAMPING,
        onUpdate = { scaled ->
            springIndex = scaled / MiloMotion.SPRING_NORM_SCALE
            invalidate()
        },
    )

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
        if (drawTrackChrome) {
            val pad = dp(3f)
            setPadding(pad, pad, pad, pad)
            background = popoverTrackBg(context, palette)
        }
    }

    fun setSelectedIndex(index: Int, animate: Boolean) {
        val clamped = index.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        val targetScaled = clamped * MiloMotion.SPRING_NORM_SCALE
        val shouldAnimate = animate && initializedSelection && ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow && childCount > 1
        selectedIndex = clamped
        initializedSelection = true
        if (shouldAnimate && abs(springIndex - clamped) > 0.001f) {
            pillSpring.animateTo(springIndex * MiloMotion.SPRING_NORM_SCALE, targetScaled)
        } else {
            pillSpring.snapTo(targetScaled)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = childCount
        if (count <= 0) return
        val clampedPos = springIndex.coerceIn(0f, (count - 1).toFloat())
        val leftIdx = floor(clampedPos.toDouble()).toInt().coerceIn(0, count - 1)
        val rightIdx = (leftIdx + 1).coerceIn(0, count - 1)
        val frac = (clampedPos - leftIdx).coerceIn(0f, 1f)

        val c0 = getChildAt(leftIdx)
        val c1 = getChildAt(rightIdx)
        if (c0.width <= 0) return

        val l = c0.left + (c1.left - c0.left) * frac
        val r = c0.right + (c1.right - c0.right) * frac
        val t = c0.top + (c1.top - c0.top) * frac
        val b = c0.bottom + (c1.bottom - c0.bottom) * frac

        if (!palette.isDark) {
            pillRect.set(l, t + shadowOffsetY, r, b + shadowOffsetY)
            canvas.drawRoundRect(pillRect, pillRadiusPx, pillRadiusPx, shadowPaint)
        }
        pillRect.set(l, t, r, b)
        canvas.drawRoundRect(pillRect, pillRadiusPx, pillRadiusPx, pillPaint)
    }

    override fun onDetachedFromWindow() {
        pillSpring.stop()
        super.onDetachedFromWindow()
    }
}

/**
 * Root vertical container for the floating model popover that pins the top control tracks
 * (Permission, Effort/Fast, Providers) and grants the remaining available viewport height
 * (capped cleanly) to the framed [AnimatedModelListCard] without LinearLayout weight ambiguity.
 */
private class ModelPopoverRootLayout(
    context: Context,
    private val maxModelCardCapPx: Int,
) : LinearLayout(context) {

    var modelCardChild: View? = null

    init {
        orientation = VERTICAL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val targetCard = modelCardChild
        if (heightMode != MeasureSpec.AT_MOST || targetCard == null || targetCard.parent !== this) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }

        val maxTotalH = MeasureSpec.getSize(heightMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val innerW = (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)

        var usedTopH = paddingTop
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child === targetCard || child.visibility == View.GONE) continue
            val lp = child.layoutParams as MarginLayoutParams
            val childWSpec = MeasureSpec.makeMeasureSpec(
                (innerW - lp.leftMargin - lp.rightMargin).coerceAtLeast(0),
                if (widthMode == MeasureSpec.UNSPECIFIED) MeasureSpec.UNSPECIFIED else MeasureSpec.EXACTLY,
            )
            val availH = (maxTotalH - usedTopH - paddingBottom - lp.topMargin - lp.bottomMargin).coerceAtLeast(0)
            child.measure(childWSpec, MeasureSpec.makeMeasureSpec(availH, MeasureSpec.AT_MOST))
            usedTopH += lp.topMargin + child.measuredHeight + lp.bottomMargin
        }

        val cardLp = targetCard.layoutParams as MarginLayoutParams
        val remainingH = (maxTotalH - usedTopH - paddingBottom - cardLp.topMargin - cardLp.bottomMargin)
            .coerceAtLeast(dp(56f))
        val clampedCardMaxH = remainingH.coerceAtMost(maxModelCardCapPx.coerceAtLeast(dp(56f)))
        val cardWSpec = MeasureSpec.makeMeasureSpec(
            (innerW - cardLp.leftMargin - cardLp.rightMargin).coerceAtLeast(0),
            if (widthMode == MeasureSpec.UNSPECIFIED) MeasureSpec.UNSPECIFIED else MeasureSpec.EXACTLY,
        )
        targetCard.measure(cardWSpec, MeasureSpec.makeMeasureSpec(clampedCardMaxH, MeasureSpec.AT_MOST))

        val finalH = (usedTopH + cardLp.topMargin + targetCard.measuredHeight + cardLp.bottomMargin + paddingBottom)
            .coerceAtMost(maxTotalH)
        setMeasuredDimension(widthSize, finalH)
    }
}

/**
 * Framed `bgElevated` rounded model list container that smoothly morphs height at 120Hz via
 * a critically damped C++20 spring (`MiloMotion.SPRING_SHEET_*`, zero bounce) while crossfading
 * and subtly sliding provider model lists inside clipped rounded corners.
 */
private class AnimatedModelListCard(
    context: Context,
    private val palette: ThemePalette,
    private val scrollable: Boolean,
) : FrameLayout(context) {

    private var activePage: View? = null
    private var activeScrollView: ScrollView? = null
    private var activeRowsView: View? = null
    private var outgoingPage: View? = null

    private var lastMeasuredWidthPx = 0
    private var lastMeasuredMaxHeightPx = Int.MAX_VALUE
    private var currentAnimatedHeightPx = 0f
    private var isHeightAnimating = false
    private var settledHeightPx = 0

    private val scrollBarTrack: FrameLayout?
    private val scrollBarThumb: View?

    private val heightSpring = ChoreographerSpringAnimator(
        stiffness = MiloMotion.SPRING_SHEET_STIFFNESS,
        dampingRatio = MiloMotion.SPRING_SHEET_DAMPING,
        onUpdate = { pos ->
            currentAnimatedHeightPx = pos.coerceAtLeast(1f)
            requestLayout()
        },
        onSettle = {
            isHeightAnimating = false
            currentAnimatedHeightPx = settledHeightPx.toFloat()
            requestLayout()
            post { updateScrollIndicator() }
        },
    )

    init {
        background = modelCardBg(context, palette)
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        clipChildren = true
        clipToPadding = true

        if (scrollable) {
            val track = FrameLayout(context).apply {
                background = roundedBg(
                    if (palette.isDark) palette.bgChat else palette.segmentedTrackBg,
                    context.dpF(2f),
                )
                visibility = View.INVISIBLE
            }
            val thumb = View(context).apply {
                background = roundedBg(
                    ColorUtils.setAlphaComponent(palette.textSecondary, if (palette.isDark) 175 else 135),
                    context.dpF(2f),
                )
            }
            track.addView(thumb, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(24f)))
            addView(
                track,
                LayoutParams(
                    context.dp(3f),
                    LayoutParams.MATCH_PARENT,
                    Gravity.END,
                ).apply {
                    marginEnd = context.dp(3.5f)
                    topMargin = context.dp(6f)
                    bottomMargin = context.dp(6f)
                },
            )
            scrollBarTrack = track
            scrollBarThumb = thumb
        } else {
            scrollBarTrack = null
            scrollBarThumb = null
        }
    }

    fun setContentRows(
        rowsView: View,
        direction: Int,
        animate: Boolean,
        preserveScrollY: Boolean,
    ) {
        val prevScrollY = if (preserveScrollY) (activeScrollView?.scrollY ?: 0) else 0
        val prevPage = activePage
        val startH = when {
            isHeightAnimating && currentAnimatedHeightPx > 0f -> currentAnimatedHeightPx
            height > 0 -> height.toFloat()
            measuredHeight > 0 -> measuredHeight.toFloat()
            else -> 0f
        }

        val newScroll: ScrollView?
        val newPage: View
        if (scrollable) {
            val sv = ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = false
            }
            sv.addView(
                rowsView,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
            sv.setOnScrollChangeListener { _, _, _, _, _ -> updateScrollIndicator() }
            newScroll = sv
            newPage = sv
        } else {
            newScroll = null
            newPage = rowsView
        }

        // Clean up any in-flight outgoing page from rapid clicks
        outgoingPage?.let { old ->
            old.animate().cancel()
            removeView(old)
            outgoingPage = null
        }

        val shouldAnimate = animate && prevPage != null && startH > 0f && ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow

        if (shouldAnimate && prevPage != null) {
            outgoingPage = prevPage
            prevPage.animate().cancel()
            val shiftPx = dpF(10f) * (if (direction == 0) 0 else direction)
            prevPage.animate()
                .alpha(0f)
                .translationX(-shiftPx)
                .setDuration(110L)
                .setInterpolator(MiloMotion.EASE_OUT)
                .withEndAction {
                    if (outgoingPage === prevPage) {
                        outgoingPage = null
                    }
                    removeView(prevPage)
                }
                .start()

            addView(newPage, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            scrollBarTrack?.bringToFront()
            newPage.alpha = 0f
            newPage.translationX = shiftPx
            newPage.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(MiloMotion.STANDARD_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .start()
        } else {
            if (prevPage != null) {
                prevPage.animate().cancel()
                removeView(prevPage)
            }
            addView(newPage, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            scrollBarTrack?.bringToFront()
        }

        activePage = newPage
        activeScrollView = newScroll
        activeRowsView = rowsView

        val measureW = when {
            width > 0 -> width
            lastMeasuredWidthPx > 0 -> lastMeasuredWidthPx
            else -> dp(292f)
        }
        rowsView.measure(
            MeasureSpec.makeMeasureSpec(measureW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val naturalH = rowsView.measuredHeight.coerceAtLeast(dp(52f))
        val targetH = computeModelCardTargetHeightPx(naturalH, lastMeasuredMaxHeightPx, scrollable)
        settledHeightPx = targetH

        if (shouldAnimate && abs(startH - targetH) >= 1f) {
            isHeightAnimating = true
            currentAnimatedHeightPx = startH
            heightSpring.animateTo(startH, targetH.toFloat())
        } else {
            heightSpring.stop()
            isHeightAnimating = false
            currentAnimatedHeightPx = targetH.toFloat()
            requestLayout()
        }

        if (newScroll != null) {
            newScroll.post {
                if (prevScrollY > 0) {
                    newScroll.scrollTo(0, prevScrollY)
                }
                updateScrollIndicator()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (w > 0) lastMeasuredWidthPx = w
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val maxH = if (hMode == MeasureSpec.AT_MOST || hMode == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            Int.MAX_VALUE
        }
        lastMeasuredMaxHeightPx = maxH

        val rows = activeRowsView
        val naturalH = if (rows != null && w > 0) {
            rows.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            rows.measuredHeight.coerceAtLeast(dp(52f))
        } else {
            dp(52f)
        }
        val clampedNaturalH = computeModelCardTargetHeightPx(naturalH, maxH, scrollable)
        settledHeightPx = clampedNaturalH

        val finalH = if (isHeightAnimating) {
            val animH = currentAnimatedHeightPx.roundToInt().coerceAtLeast(dp(44f))
            if (maxH != Int.MAX_VALUE) animH.coerceAtMost(maxH) else animH
        } else {
            clampedNaturalH
        }

        val childWSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val childHSpec = if (scrollable) {
            MeasureSpec.makeMeasureSpec(finalH, MeasureSpec.EXACTLY)
        } else {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        }
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child === scrollBarTrack) {
                val lp = child.layoutParams as MarginLayoutParams
                val trackH = (finalH - lp.topMargin - lp.bottomMargin).coerceAtLeast(0)
                child.measure(
                    MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(trackH, MeasureSpec.EXACTLY),
                )
            } else {
                child.measure(childWSpec, childHSpec)
            }
        }
        setMeasuredDimension(w, finalH)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateScrollIndicator()
    }

    private fun updateScrollIndicator() {
        val scroll = activeScrollView ?: return
        val rows = activeRowsView ?: return
        val track = scrollBarTrack ?: return
        val thumb = scrollBarThumb ?: return
        val viewportH = scroll.height
        val contentH = rows.height
        val scrollRange = contentH - viewportH
        if (viewportH <= 0 || scrollRange <= dp(2f)) {
            track.visibility = View.INVISIBLE
            return
        }
        track.visibility = View.VISIBLE
        val trackH = track.height.let { if (it > 0) it else viewportH }
        val thumbH = ((viewportH.toFloat() / contentH.toFloat()) * trackH)
            .roundToInt()
            .coerceIn(dp(22f), (trackH - dp(8f)).coerceAtLeast(dp(16f)))
        val lp = thumb.layoutParams
        if (lp.height != thumbH) {
            lp.height = thumbH
            thumb.layoutParams = lp
        }
        val fraction = (scroll.scrollY.toFloat() / scrollRange.toFloat()).coerceIn(0f, 1f)
        thumb.translationY = fraction * (trackH - thumbH).coerceAtLeast(0)
    }

    override fun onDetachedFromWindow() {
        heightSpring.stop()
        activePage?.animate()?.cancel()
        outgoingPage?.animate()?.cancel()
        super.onDetachedFromWindow()
    }
}

/**
 * Anchored spring popover & reusable embedded selector card for choosing Model Provider,
 * Model, Reasoning Effort, Fast mode, and Permission.
 */
object ModelSelectorSheet {

    fun show(
        context: Context,
        anchorView: View,
        targetSessionId: String? = null,
        onDismiss: (() -> Unit)? = null,
    ) {
        val initCfg = AppStore.currentSessionModelConfig(targetSessionId)
        AnchoredPopover.show(
            context = context,
            anchorView = anchorView,
            preferredWidthDp = 316f,
            onDismiss = onDismiss,
        ) { _ ->
            buildCardInternal(
                context = context,
                initialConfig = initCfg,
                scrollable = true,
            ) { prov, mdl, eff, perm, fast ->
                AppStore.setActiveSessionModelConfig(
                    providerName = prov,
                    modelName = mdl,
                    effort = eff,
                    permission = perm,
                    fastMode = fast,
                    targetSessionId = targetSessionId,
                )
                AppStore.currentSessionModelConfig(targetSessionId)
            }
        }
    }

    fun showForConfig(
        context: Context,
        anchorView: View,
        initialConfig: SessionModelConfig,
        onDismiss: (() -> Unit)? = null,
        onConfigSelected: (
            providerName: String,
            modelName: String,
            effort: ReasoningEffort,
            permission: ModelPermission,
            fastMode: Boolean,
        ) -> SessionModelConfig,
    ) {
        AnchoredPopover.show(
            context = context,
            anchorView = anchorView,
            preferredWidthDp = 316f,
            onDismiss = onDismiss,
        ) { _ ->
            buildCardInternal(
                context = context,
                initialConfig = initialConfig,
                scrollable = true,
                onConfigSelected = onConfigSelected,
            )
        }
    }

    fun buildEmbeddedCard(
        context: Context,
        initialConfig: SessionModelConfig,
        onConfigSelected: (
            providerName: String,
            modelName: String,
            effort: ReasoningEffort,
            permission: ModelPermission,
            fastMode: Boolean,
        ) -> SessionModelConfig,
    ): View = buildCardInternal(
        context = context,
        initialConfig = initialConfig,
        scrollable = false,
        onConfigSelected = onConfigSelected,
    )

    private fun buildModelRowsView(
        context: Context,
        p: ThemePalette,
        models: List<ModelOption>,
        isSelectedPredicate: (ModelOption) -> Boolean,
        compactPadding: Boolean,
        onSelect: (ModelOption) -> Unit,
    ): LinearLayout {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (models.isEmpty()) {
            container.addView(
                TextView(context).apply {
                    text = L("暂无可用模型", "No models available")
                    textSize = 13f
                    gravity = Gravity.CENTER
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                    setPadding(context.dp(12f), context.dp(16f), context.dp(12f), context.dp(16f))
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            return container
        }
        val vPad = context.dp(if (compactPadding) 9.5f else 11.5f)
        models.forEachIndexed { idx, opt ->
            val isSelected = isSelectedPredicate(opt)
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(12f), vPad, context.dp(12f), vPad)
                applyPressFeedback(p)
                setOnClickListener { onSelect(opt) }
            }
            row.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)).apply {
                        marginEnd = context.dp(10f)
                    }
                    setImageDrawable(ProviderLogoDrawable(opt.provider, p.textPrimary))
                },
            )
            val nameCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            nameCol.addView(
                TextView(context).apply {
                    text = opt.name
                    textSize = if (compactPadding) 14f else 15f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = if (isSelected) fontSemibold else fontMedium
                    setTextColor(p.textPrimary)
                },
            )
            nameCol.addView(
                TextView(context).apply {
                    val tagStr = MiloL10n.localize(opt.tag)
                    val ctxStr = AppStore.formatTokenCount(opt.contextWindowTokens)
                    text = if (tagStr.isBlank()) ctxStr else "$tagStr · $ctxStr"
                    textSize = 11f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(1.5f) },
            )
            row.addView(
                nameCol,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            if (isSelected) {
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(16f), context.dp(16f))
                        setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.textPrimary, context.dpF(2.1f)))
                    },
                )
            }
            container.addView(row)
            if (idx < models.lastIndex) {
                container.addView(makeDivider(context, p.border, startMarginDp = 12f))
            }
        }
        return container
    }

    /**
     * Session-style embedded card for selecting a Bot's background Scout model,
     * reasoning effort, execution permission, and Fast lane:
     * Permission segmented bar + Reasoning Effort & Fast row + Auto Fast toggle card
     * + Provider segmented bar (with 120Hz sliding pill) + Animated elevated model list card.
     */
    fun buildEmbeddedScoutCard(
        context: Context,
        currentScoutProvider: String,
        currentScoutModel: String,
        currentScoutEffort: ReasoningEffort,
        currentScoutPermission: ModelPermission,
        currentScoutFastMode: Boolean,
        fallbackProvider: String = "",
        onScoutConfigChanged: (
            providerName: String,
            modelName: String,
            effort: ReasoningEffort,
            permission: ModelPermission,
            fastMode: Boolean,
        ) -> Unit,
    ): View {
        val p = AppStore.palette
        val activeProviders = AppStore.configuredProvidersForSelector()
        var isAuto = currentScoutModel.isBlank()
        var chosenProvider = currentScoutProvider.trim()
        var chosenModel = currentScoutModel.trim()
        var chosenEffort = currentScoutEffort
        var chosenPermission = currentScoutPermission
        var chosenFastMode = currentScoutFastMode
        var activeTabProvider = when {
            chosenProvider.isNotEmpty() && chosenProvider in activeProviders -> chosenProvider
            chosenModel.isNotEmpty() -> AppStore.modelCatalog
                .firstOrNull { it.name == chosenModel }
                ?.provider
                ?.takeIf { it in activeProviders }
                ?: fallbackProvider.takeIf { it in activeProviders }
                ?: activeProviders.firstOrNull().orEmpty()
            fallbackProvider in activeProviders -> fallbackProvider
            else -> activeProviders.firstOrNull().orEmpty()
        }

        val rootCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                p.bgSurface,
                context.dpF(MiloRadius.LG),
                context.dp(0.5f).coerceAtLeast(1),
                p.borderStrong,
            )
            setPadding(context.dp(12f), context.dp(12f), context.dp(12f), context.dp(12f))
        }
        applySoftShadow(rootCard, 2f)

        fun emitChange() {
            onScoutConfigChanged(
                if (isAuto) "" else chosenProvider,
                if (isAuto) "" else chosenModel,
                chosenEffort,
                chosenPermission,
                chosenFastMode,
            )
        }

        // 1. Execution Permission Segmented Bar (persistent, 120Hz sliding pill)
        val permTrack = SlidingSegmentedBar(context, p)
        val permPills = mutableListOf<TextView>()
        fun syncPermissionVisuals(animate: Boolean) {
            val selIdx = ModelPermission.entries.indexOf(chosenPermission).coerceAtLeast(0)
            ModelPermission.entries.forEachIndexed { idx, _ ->
                val active = idx == selIdx
                permPills[idx].typeface = if (active) fontMedium else fontRegular
                permPills[idx].setTextColor(if (active) p.textPrimary else p.textMuted)
            }
            permTrack.setSelectedIndex(selIdx, animate)
        }
        ModelPermission.entries.forEach { perm ->
            val pill = TextView(context).apply {
                text = perm.label
                textSize = 12.5f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(context.dp(3f), context.dp(7.5f), context.dp(3f), context.dp(7.5f))
                applyPressFeedback(p, cornerRadiusDp = MiloRadius.SM)
                setOnClickListener {
                    if (chosenPermission == perm) return@setOnClickListener
                    chosenPermission = perm
                    emitChange()
                    syncPermissionVisuals(animate = true)
                }
            }
            permPills.add(pill)
            permTrack.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        syncPermissionVisuals(animate = false)
        rootCard.addView(
            permTrack,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = context.dp(10f) },
        )

        // 2. Reasoning Effort & Fast Toggle Row (persistent host, updates smoothly in-place)
        val effortAndFastRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rootCard.addView(
            effortAndFastRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = context.dp(10f) },
        )
        var lastEffortTiers: List<ReasoningEffort> = emptyList()
        var lastEffortProvider = ""
        var lastShowFast: Boolean? = null
        var effortTrackRef: SlidingSegmentedBar? = null
        val effortPills = mutableListOf<TextView>()
        var fastPillRef: LinearLayout? = null
        var fastIconRef: ImageView? = null
        var fastTextRef: TextView? = null

        fun syncEffortAndFast(animate: Boolean) {
            val currentOpt = if (isAuto) null else AppStore.modelOptionFor(chosenProvider, chosenModel)
            val supportedEfforts = if (isAuto) {
                listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH)
            } else {
                currentOpt?.supportedEfforts
                    ?: listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH)
            }
            val showFast = isAuto || currentOpt?.supportsFastMode == true
            val labelProv = if (isAuto) activeTabProvider else chosenProvider

            val structureChanged = supportedEfforts != lastEffortTiers ||
                labelProv != lastEffortProvider ||
                showFast != lastShowFast

            if (structureChanged) {
                lastEffortTiers = supportedEfforts
                lastEffortProvider = labelProv
                lastShowFast = showFast
                effortAndFastRow.removeAllViews()
                effortPills.clear()
                effortTrackRef = null
                fastPillRef = null
                fastIconRef = null
                fastTextRef = null

                if (supportedEfforts.isNotEmpty()) {
                    val track = SlidingSegmentedBar(context, p)
                    supportedEfforts.forEach { effort ->
                        val pill = TextView(context).apply {
                            text = effort.labelForProvider(labelProv)
                            textSize = 12.5f
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                            gravity = Gravity.CENTER
                            setPadding(context.dp(3f), context.dp(7.5f), context.dp(3f), context.dp(7.5f))
                            applyPressFeedback(p, cornerRadiusDp = MiloRadius.SM)
                            setOnClickListener {
                                HapticsEngine.thinkingEffortStep(it, effort)
                                chosenEffort = effort
                                emitChange()
                                syncEffortAndFast(animate = true)
                            }
                        }
                        effortPills.add(pill)
                        track.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    }
                    effortTrackRef = track
                    effortAndFastRow.addView(
                        track,
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                }

                if (showFast) {
                    val fastTrack = FrameLayout(context).apply {
                        setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                        background = popoverTrackBg(context, p)
                    }
                    val icon = ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(13f), context.dp(13f)).apply {
                            marginEnd = context.dp(3.5f)
                        }
                    }
                    val label = TextView(context).apply {
                        text = "Fast"
                        textSize = 12.5f
                        isSingleLine = true
                    }
                    val fastPill = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        setPadding(context.dp(8f), context.dp(7.5f), context.dp(9f), context.dp(7.5f))
                        addView(icon)
                        addView(label)
                    }
                    fastTrack.addView(
                        fastPill,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                    fastTrack.applyPressFeedback(p, cornerRadiusDp = MiloRadius.SEGMENTED_TRACK)
                    fastTrack.setOnClickListener {
                        chosenFastMode = !chosenFastMode
                        emitChange()
                        syncEffortAndFast(animate = true)
                    }
                    fastPillRef = fastPill
                    fastIconRef = icon
                    fastTextRef = label
                    effortAndFastRow.addView(
                        fastTrack,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            if (supportedEfforts.isNotEmpty()) marginStart = context.dp(6f)
                        },
                    )
                }
                effortAndFastRow.visibility = if (effortAndFastRow.childCount > 0) View.VISIBLE else View.GONE
            }

            effortTrackRef?.let { track ->
                val selIdx = supportedEfforts.indexOf(chosenEffort).coerceAtLeast(0)
                effortPills.forEachIndexed { idx, tv ->
                    val active = idx == selIdx
                    tv.typeface = if (active) fontMedium else fontRegular
                    tv.setTextColor(if (active) p.textPrimary else p.textMuted)
                }
                track.setSelectedIndex(selIdx, animate && !structureChanged)
            }
            fastPillRef?.let { fp ->
                fp.background = if (chosenFastMode) {
                    roundedBg(
                        fillColor = p.segmentedActiveBg,
                        radiusPx = context.dpF(MiloRadius.SM),
                        strokeWidthPx = context.dp(1f),
                        strokeColor = ColorUtils.setAlphaComponent(p.accent, 110),
                    )
                } else {
                    null
                }
                fastIconRef?.setImageDrawable(
                    AppIconDrawable(AppIcon.ZAP, if (chosenFastMode) p.accent else p.textMuted, context.dpF(1.85f)),
                )
                fastTextRef?.apply {
                    typeface = if (chosenFastMode) fontSemibold else fontRegular
                    setTextColor(if (chosenFastMode) p.accent else p.textMuted)
                }
            }
        }

        // 3. Auto Fast (Recommended) card row
        val autoIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(17f), context.dp(17f)).apply {
                marginEnd = context.dp(10f)
            }
        }
        val autoTitle = TextView(context).apply {
            text = L("自动轻量（推荐）", "Auto Fast (Recommended)")
            textSize = 14.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(p.textPrimary)
        }
        val autoCheck = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(16f), context.dp(16f)).apply {
                marginStart = context.dp(8f)
            }
            setImageDrawable(AppIconDrawable(AppIcon.CHECK, p.textPrimary, context.dpF(2.1f)))
        }
        val autoRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12f), context.dp(10.5f), context.dp(12f), context.dp(10.5f))
            addView(autoIcon)
            val autoTextCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            autoTextCol.addView(autoTitle)
            autoTextCol.addView(
                TextView(context).apply {
                    text = L("自动优选轻量模型", "Auto-pick fast model")
                    textSize = 11f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    typeface = fontRegular
                    setTextColor(p.textMuted)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(1.5f) },
            )
            addView(autoTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(autoCheck)
        }
        fun syncAutoRowVisuals() {
            autoRow.background = if (isAuto) {
                roundedBg(
                    p.bgElevated,
                    context.dpF(MiloRadius.MD),
                    context.dp(1f).coerceAtLeast(1),
                    p.accent,
                )
            } else {
                modelCardBg(context, p)
            }
            autoIcon.setImageDrawable(
                AppIconDrawable(AppIcon.SPARKLE, if (isAuto) p.accent else p.textMuted, context.dpF(1.8f)),
            )
            autoTitle.typeface = if (isAuto) fontSemibold else fontMedium
            autoCheck.visibility = if (isAuto) View.VISIBLE else View.GONE
        }
        rootCard.addView(
            autoRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = context.dp(10f) },
        )

        // 4. Provider Segmented Bar (persistent, 120Hz sliding pill)
        val scrollableProviders = activeProviders.size > 4
        val providerTrack = SlidingSegmentedBar(context, p, drawTrackChrome = !scrollableProviders)
        val providerIcons = mutableListOf<ImageView>()
        val providerLabels = mutableListOf<TextView>()
        val providerTabs = mutableListOf<LinearLayout>()

        // 5. Animated Model List Card (persistent rounded `bgElevated` container with 120Hz height morph)
        val animatedModelCard = AnimatedModelListCard(context, p, scrollable = false)

        fun renderModels(direction: Int, animate: Boolean) {
            val models = AppStore.modelCatalog.filter { it.provider == activeTabProvider }
            val rowsView = buildModelRowsView(
                context = context,
                p = p,
                models = models,
                isSelectedPredicate = { opt ->
                    !isAuto && opt.name == chosenModel && (chosenProvider.isBlank() || chosenProvider == opt.provider)
                },
                compactPadding = false,
            ) { opt ->
                val prevProv = chosenProvider
                val prevMdl = chosenModel
                isAuto = false
                chosenProvider = opt.provider
                chosenModel = opt.name
                chosenEffort = AppStore.resolveEffortForModelSwitch(
                    providerName = opt.provider,
                    modelName = opt.name,
                    fromProvider = prevProv,
                    fromModel = prevMdl,
                    currentEffort = chosenEffort,
                )
                chosenFastMode = chosenFastMode && opt.supportsFastMode
                emitChange()
                syncAutoRowVisuals()
                syncEffortAndFast(animate = true)
                renderModels(direction = 0, animate = false)
            }
            animatedModelCard.setContentRows(rowsView, direction = direction, animate = animate, preserveScrollY = true)
        }

        autoRow.applyPressFeedback(p, cornerRadiusDp = MiloRadius.MD)
        autoRow.setOnClickListener {
            if (isAuto) return@setOnClickListener
            isAuto = true
            chosenProvider = ""
            chosenModel = ""
            emitChange()
            syncAutoRowVisuals()
            syncEffortAndFast(animate = true)
            renderModels(direction = 0, animate = false)
        }

        fun syncProviderVisuals(animate: Boolean) {
            val selIdx = activeProviders.indexOf(activeTabProvider).coerceAtLeast(0)
            activeProviders.forEachIndexed { idx, prov ->
                val selected = idx == selIdx
                val enabled = AppStore.isProviderEnabled(prov)
                providerTabs[idx].alpha = if (enabled || selected) 1f else 0.48f
                providerIcons[idx].setImageDrawable(
                    ProviderLogoDrawable(prov, if (selected) p.textPrimary else p.textMuted),
                )
                providerLabels[idx].typeface = if (selected) fontMedium else fontRegular
                providerLabels[idx].setTextColor(if (selected) p.textPrimary else p.textMuted)
            }
            providerTrack.setSelectedIndex(selIdx, animate)
        }

        activeProviders.forEach { provider ->
            val iconView = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(context.dp(15f), context.dp(15f)).apply {
                    bottomMargin = context.dp(3f)
                }
            }
            val labelView = TextView(context).apply {
                text = provider
                textSize = 12f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
            }
            val tab = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(context.dp(2f), context.dp(6f), context.dp(2f), context.dp(6f))
                addView(iconView)
                addView(labelView)
                applyPressFeedback(p, cornerRadiusDp = MiloRadius.SM)
                setOnClickListener {
                    if (!AppStore.isProviderEnabled(provider)) {
                        HapticsEngine.destructiveWarning(it)
                        MiloToast.show(
                            context,
                            L("「$provider」通道已停用，可在设置中重新启用", "\"$provider\" is disabled. Re-enable it in Settings"),
                        )
                        return@setOnClickListener
                    }
                    if (provider == activeTabProvider) return@setOnClickListener
                    val oldIdx = activeProviders.indexOf(activeTabProvider).coerceAtLeast(0)
                    val newIdx = activeProviders.indexOf(provider).coerceAtLeast(0)
                    val dir = if (newIdx >= oldIdx) 1 else -1
                    activeTabProvider = provider
                    syncProviderVisuals(animate = true)
                    syncEffortAndFast(animate = true)
                    renderModels(direction = dir, animate = true)
                }
            }
            providerIcons.add(iconView)
            providerLabels.add(labelView)
            providerTabs.add(tab)
            providerTrack.addView(
                tab,
                if (scrollableProviders) {
                    LinearLayout.LayoutParams(context.dp(74f), LinearLayout.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
        }

        if (scrollableProviders) {
            val hScroll = object : HorizontalScrollView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val barWidthPx = MeasureSpec.getSize(widthMeasureSpec)
                    val innerW = (barWidthPx - paddingLeft - paddingRight).coerceAtLeast(0)
                    if (innerW > 0 && providerTrack.childCount > 0) {
                        val slotW = computeProviderSlotWidthPx(innerW, providerTrack.childCount, 4)
                        if (slotW > 0) {
                            for (i in 0 until providerTrack.childCount) {
                                val child = providerTrack.getChildAt(i)
                                val lp = child.layoutParams
                                if (lp.width != slotW) {
                                    lp.width = slotW
                                    child.layoutParams = lp
                                }
                            }
                        }
                    }
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }.apply {
                isHorizontalScrollBarEnabled = false
                isFillViewport = true
                setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                background = popoverTrackBg(context, p)
                addView(
                    providerTrack,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            val selectedIdx = activeProviders.indexOf(activeTabProvider).coerceAtLeast(0)
            if (selectedIdx >= 4) {
                hScroll.post {
                    val child = providerTrack.getChildAt(selectedIdx)
                    if (child != null) {
                        val targetX = (child.right - (hScroll.width - hScroll.paddingLeft - hScroll.paddingRight)).coerceAtLeast(0)
                        hScroll.scrollTo(targetX, 0)
                    }
                }
            }
            rootCard.addView(
                hScroll,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = context.dp(10f) },
            )
        } else if (activeProviders.isNotEmpty()) {
            rootCard.addView(
                providerTrack,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = context.dp(10f) },
            )
        }

        rootCard.addView(
            animatedModelCard,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        syncAutoRowVisuals()
        syncProviderVisuals(animate = false)
        syncEffortAndFast(animate = false)
        renderModels(direction = 0, animate = false)
        return rootCard
    }

    private fun buildCardInternal(
        context: Context,
        initialConfig: SessionModelConfig,
        scrollable: Boolean,
        onConfigSelected: (
            providerName: String,
            modelName: String,
            effort: ReasoningEffort,
            permission: ModelPermission,
            fastMode: Boolean,
        ) -> SessionModelConfig,
    ): View {
        val activeProviders = AppStore.configuredProvidersForSelector().toMutableList()
        var selectedProvider = initialConfig.providerName
        var selectedModel = initialConfig.modelName
        var selectedEffort = initialConfig.reasoningEffort
        var selectedPermission = initialConfig.permission
        var selectedFastMode = initialConfig.fastMode
        if (activeProviders.isNotEmpty() && selectedProvider !in activeProviders) {
            selectedProvider = activeProviders.first()
            val firstOpt = AppStore.modelCatalog.firstOrNull { it.provider == selectedProvider }
            if (firstOpt != null) {
                selectedModel = firstOpt.name
                selectedEffort = AppStore.coerceEffortForModel(selectedProvider, selectedModel, selectedEffort)
                selectedFastMode = selectedFastMode && firstOpt.supportsFastMode
            }
        }

        val p = AppStore.palette
        val hMargin = context.dp(12f)
        val rootCard: LinearLayout = if (scrollable) {
            ModelPopoverRootLayout(context, maxModelCardCapPx = context.dp(320f))
        } else {
            LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        }.apply {
            background = roundedBg(
                p.bgSurface,
                context.dpF(MiloRadius.LG),
                context.dp(0.5f).coerceAtLeast(1),
                p.borderStrong,
            )
            setPadding(0, context.dp(12f), 0, context.dp(12f))
        }
        applySoftShadow(rootCard, if (scrollable) 16f else 2f)

        fun applySelection() {
            val synced = onConfigSelected(
                selectedProvider,
                selectedModel,
                selectedEffort,
                selectedPermission,
                selectedFastMode,
            )
            selectedProvider = synced.providerName
            selectedModel = synced.modelName
            selectedEffort = synced.reasoningEffort
            selectedPermission = synced.permission
            selectedFastMode = synced.fastMode
        }

        // 1. Execution Permission Segmented Bar (persistent, 120Hz sliding pill)
        val topPermissionTrack = SlidingSegmentedBar(context, p)
        val permPills = mutableListOf<TextView>()
        fun syncPermissionVisuals(animate: Boolean) {
            val selIdx = ModelPermission.entries.indexOf(selectedPermission).coerceAtLeast(0)
            ModelPermission.entries.forEachIndexed { idx, _ ->
                val active = idx == selIdx
                permPills[idx].typeface = if (active) fontMedium else fontRegular
                permPills[idx].setTextColor(if (active) p.textPrimary else p.textMuted)
            }
            topPermissionTrack.setSelectedIndex(selIdx, animate)
        }
        ModelPermission.entries.forEach { perm ->
            val pill = TextView(context).apply {
                text = perm.label
                textSize = if (scrollable) 12f else 12.5f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(
                    context.dp(3f),
                    context.dp(if (scrollable) 6.5f else 7.5f),
                    context.dp(3f),
                    context.dp(if (scrollable) 6.5f else 7.5f),
                )
                applyPressFeedback(p, cornerRadiusDp = MiloRadius.SM)
                setOnClickListener {
                    if (selectedPermission == perm) return@setOnClickListener
                    selectedPermission = perm
                    applySelection()
                    syncPermissionVisuals(animate = true)
                }
            }
            permPills.add(pill)
            topPermissionTrack.addView(
                pill,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
        syncPermissionVisuals(animate = false)
        rootCard.addView(
            topPermissionTrack,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = hMargin
                marginEnd = hMargin
                bottomMargin = context.dp(if (scrollable) 8f else 10f)
            },
        )

        // 2. Thinking Effort & Fast Toggle Row (persistent host, smooth pill slide in-place)
        val effortAndFastRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rootCard.addView(
            effortAndFastRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = hMargin
                marginEnd = hMargin
                bottomMargin = context.dp(if (scrollable) 8f else 10f)
            },
        )

        var lastEffortTiers: List<ReasoningEffort> = emptyList()
        var lastEffortProvider = ""
        var lastShowFast: Boolean? = null
        var effortTrackRef: SlidingSegmentedBar? = null
        val effortPills = mutableListOf<TextView>()
        var fastPillRef: LinearLayout? = null
        var fastIconRef: ImageView? = null
        var fastTextRef: TextView? = null

        fun syncEffortAndFast(animate: Boolean) {
            val currentOpt = AppStore.modelOptionFor(selectedProvider, selectedModel)
            val supportedEfforts = currentOpt?.supportedEfforts
                ?: listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH)
            val showFast = currentOpt?.supportsFastMode == true

            val structureChanged = supportedEfforts != lastEffortTiers ||
                selectedProvider != lastEffortProvider ||
                showFast != lastShowFast

            if (structureChanged) {
                lastEffortTiers = supportedEfforts
                lastEffortProvider = selectedProvider
                lastShowFast = showFast
                effortAndFastRow.removeAllViews()
                effortPills.clear()
                effortTrackRef = null
                fastPillRef = null
                fastIconRef = null
                fastTextRef = null

                if (supportedEfforts.isNotEmpty()) {
                    val track = SlidingSegmentedBar(context, p)
                    supportedEfforts.forEach { effort ->
                        val pill = TextView(context).apply {
                            text = effort.labelForProvider(selectedProvider)
                            textSize = if (scrollable) 12f else 12.5f
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                            gravity = Gravity.CENTER
                            setPadding(
                                context.dp(3f),
                                context.dp(if (scrollable) 6.5f else 7.5f),
                                context.dp(3f),
                                context.dp(if (scrollable) 6.5f else 7.5f),
                            )
                            applyPressFeedback(p, cornerRadiusDp = MiloRadius.SM)
                            setOnClickListener {
                                HapticsEngine.thinkingEffortStep(it, effort)
                                selectedEffort = effort
                                applySelection()
                                syncEffortAndFast(animate = true)
                            }
                        }
                        effortPills.add(pill)
                        track.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    }
                    effortTrackRef = track
                    effortAndFastRow.addView(
                        track,
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                }

                if (showFast) {
                    val fastTrack = FrameLayout(context).apply {
                        setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                        background = popoverTrackBg(context, p)
                    }
                    val icon = ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(context.dp(13f), context.dp(13f)).apply {
                            marginEnd = context.dp(3.5f)
                        }
                    }
                    val label = TextView(context).apply {
                        text = "Fast"
                        textSize = if (scrollable) 12f else 12.5f
                        isSingleLine = true
                    }
                    val fastPill = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        setPadding(
                            context.dp(8f),
                            context.dp(if (scrollable) 6.5f else 7.5f),
                            context.dp(9f),
                            context.dp(if (scrollable) 6.5f else 7.5f),
                        )
                        addView(icon)
                        addView(label)
                    }
                    fastTrack.addView(
                        fastPill,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                    fastTrack.applyPressFeedback(p, cornerRadiusDp = MiloRadius.SEGMENTED_TRACK)
                    fastTrack.setOnClickListener {
                        selectedFastMode = !selectedFastMode
                        applySelection()
                        syncEffortAndFast(animate = true)
                    }
                    fastPillRef = fastPill
                    fastIconRef = icon
                    fastTextRef = label
                    effortAndFastRow.addView(
                        fastTrack,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            if (supportedEfforts.isNotEmpty()) marginStart = context.dp(6f)
                        },
                    )
                }
                effortAndFastRow.visibility = if (effortAndFastRow.childCount > 0) View.VISIBLE else View.GONE
            }

            effortTrackRef?.let { track ->
                val selIdx = supportedEfforts.indexOf(selectedEffort).coerceAtLeast(0)
                effortPills.forEachIndexed { idx, tv ->
                    val active = idx == selIdx
                    tv.typeface = if (active) fontMedium else fontRegular
                    tv.setTextColor(if (active) p.textPrimary else p.textMuted)
                }
                track.setSelectedIndex(selIdx, animate && !structureChanged)
            }
            fastPillRef?.let { fp ->
                fp.background = if (selectedFastMode) {
                    roundedBg(
                        fillColor = p.segmentedActiveBg,
                        radiusPx = context.dpF(MiloRadius.SM),
                        strokeWidthPx = context.dp(1f),
                        strokeColor = ColorUtils.setAlphaComponent(p.accent, 110),
                    )
                } else {
                    null
                }
                fastIconRef?.setImageDrawable(
                    AppIconDrawable(AppIcon.ZAP, if (selectedFastMode) p.accent else p.textMuted, context.dpF(1.85f)),
                )
                fastTextRef?.apply {
                    typeface = if (selectedFastMode) fontSemibold else fontRegular
                    setTextColor(if (selectedFastMode) p.accent else p.textMuted)
                }
            }
        }

        // 3. Provider Segmented Bar (persistent, 120Hz sliding pill; 1..4 equal columns, >4 horizontal scroll)
        val scrollableProviders = activeProviders.size > 4
        val providerTrack = SlidingSegmentedBar(context, p, drawTrackChrome = !scrollableProviders)
        val providerIcons = mutableListOf<ImageView>()
        val providerLabels = mutableListOf<TextView>()
        val providerTabs = mutableListOf<LinearLayout>()

        // 4. Framed Model List Card (persistent rounded `bgElevated` container with 120Hz height morph)
        val animatedModelCard = AnimatedModelListCard(context, p, scrollable = scrollable)

        fun renderModels(direction: Int, animate: Boolean) {
            val models = AppStore.modelCatalog.filter { it.provider == selectedProvider }
            val rowsView = buildModelRowsView(
                context = context,
                p = p,
                models = models,
                isSelectedPredicate = { opt -> opt.name == selectedModel },
                compactPadding = scrollable,
            ) { opt ->
                val prevProvider = selectedProvider
                val prevModel = selectedModel
                selectedModel = opt.name
                selectedEffort = AppStore.resolveEffortForModelSwitch(
                    providerName = selectedProvider,
                    modelName = opt.name,
                    fromProvider = prevProvider,
                    fromModel = prevModel,
                    currentEffort = selectedEffort,
                )
                selectedFastMode = selectedFastMode && opt.supportsFastMode
                applySelection()
                syncEffortAndFast(animate = true)
                renderModels(direction = 0, animate = false)
            }
            animatedModelCard.setContentRows(
                rowsView = rowsView,
                direction = direction,
                animate = animate,
                preserveScrollY = direction == 0,
            )
        }

        fun syncProviderVisuals(animate: Boolean) {
            val selIdx = activeProviders.indexOf(selectedProvider).coerceAtLeast(0)
            activeProviders.forEachIndexed { idx, prov ->
                val selected = idx == selIdx
                val enabled = AppStore.isProviderEnabled(prov)
                providerTabs[idx].alpha = if (enabled || selected) 1f else 0.48f
                providerIcons[idx].setImageDrawable(
                    ProviderLogoDrawable(prov, if (selected) p.textPrimary else p.textMuted),
                )
                providerLabels[idx].typeface = if (selected) fontMedium else fontRegular
                providerLabels[idx].setTextColor(if (selected) p.textPrimary else p.textMuted)
            }
            providerTrack.setSelectedIndex(selIdx, animate)
        }

        activeProviders.forEach { provider ->
            val iconView = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(context.dp(15f), context.dp(15f)).apply {
                    bottomMargin = context.dp(3f)
                }
            }
            val labelView = TextView(context).apply {
                text = provider
                textSize = if (scrollable) 11f else 12f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
            }
            val tab = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(context.dp(2f), context.dp(6f), context.dp(2f), context.dp(6f))
                addView(iconView)
                addView(labelView)
                applyPressFeedback(p, cornerRadiusDp = MiloRadius.SM)
                setOnClickListener {
                    if (!AppStore.isProviderEnabled(provider)) {
                        HapticsEngine.destructiveWarning(it)
                        MiloToast.show(
                            context,
                            L("「$provider」通道已停用，可在设置中重新启用", "\"$provider\" is disabled. Re-enable it in Settings"),
                        )
                        return@setOnClickListener
                    }
                    if (provider == selectedProvider) return@setOnClickListener
                    val oldIdx = activeProviders.indexOf(selectedProvider).coerceAtLeast(0)
                    val newIdx = activeProviders.indexOf(provider).coerceAtLeast(0)
                    val dir = if (newIdx >= oldIdx) 1 else -1

                    val prevProvider = selectedProvider
                    val prevModel = selectedModel
                    selectedProvider = provider
                    val firstModel = AppStore.modelCatalog.firstOrNull { opt -> opt.provider == provider }
                    if (firstModel != null && (prevProvider != provider || AppStore.modelCatalog.none { opt -> opt.provider == provider && opt.name == selectedModel })) {
                        selectedModel = firstModel.name
                        selectedEffort = AppStore.resolveEffortForModelSwitch(
                            providerName = provider,
                            modelName = firstModel.name,
                            fromProvider = prevProvider,
                            fromModel = prevModel,
                            currentEffort = selectedEffort,
                        )
                        selectedFastMode = selectedFastMode && firstModel.supportsFastMode
                    }
                    applySelection()
                    syncProviderVisuals(animate = true)
                    syncEffortAndFast(animate = true)
                    renderModels(direction = dir, animate = true)
                }
            }
            providerIcons.add(iconView)
            providerLabels.add(labelView)
            providerTabs.add(tab)
            providerTrack.addView(
                tab,
                if (scrollableProviders) {
                    LinearLayout.LayoutParams(context.dp(74f), LinearLayout.LayoutParams.WRAP_CONTENT)
                } else {
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
        }

        if (scrollableProviders) {
            val hScroll = object : HorizontalScrollView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val barWidthPx = MeasureSpec.getSize(widthMeasureSpec)
                    val innerW = (barWidthPx - paddingLeft - paddingRight).coerceAtLeast(0)
                    if (innerW > 0 && providerTrack.childCount > 0) {
                        val slotW = computeProviderSlotWidthPx(innerW, providerTrack.childCount, 4)
                        if (slotW > 0) {
                            for (i in 0 until providerTrack.childCount) {
                                val child = providerTrack.getChildAt(i)
                                val lp = child.layoutParams
                                if (lp.width != slotW) {
                                    lp.width = slotW
                                    child.layoutParams = lp
                                }
                            }
                        }
                    }
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }.apply {
                isHorizontalScrollBarEnabled = false
                isFillViewport = true
                setPadding(context.dp(3f), context.dp(3f), context.dp(3f), context.dp(3f))
                background = popoverTrackBg(context, p)
                addView(
                    providerTrack,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            val selectedIdx = activeProviders.indexOf(selectedProvider).coerceAtLeast(0)
            if (selectedIdx >= 4) {
                hScroll.post {
                    val child = providerTrack.getChildAt(selectedIdx)
                    if (child != null) {
                        val targetX = (child.right - (hScroll.width - hScroll.paddingLeft - hScroll.paddingRight)).coerceAtLeast(0)
                        hScroll.scrollTo(targetX, 0)
                    }
                }
            }
            rootCard.addView(
                hScroll,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginStart = hMargin
                    marginEnd = hMargin
                    bottomMargin = context.dp(10f)
                },
            )
        } else if (activeProviders.isNotEmpty()) {
            rootCard.addView(
                providerTrack,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginStart = hMargin
                    marginEnd = hMargin
                    bottomMargin = context.dp(10f)
                },
            )
        }

        if (rootCard is ModelPopoverRootLayout) {
            rootCard.modelCardChild = animatedModelCard
        }
        rootCard.addView(
            animatedModelCard,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = hMargin
                marginEnd = hMargin
            },
        )

        syncProviderVisuals(animate = false)
        syncEffortAndFast(animate = false)
        renderModels(direction = 0, animate = false)
        return rootCard
    }
}
