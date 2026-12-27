package com.nexusai.app.core

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils

/**
 * Unified 6-step mobile corner radius scale (dp) — Milo Design System v2.0.
 */
object MiloRadius {
    const val XS = 6f
    const val SM = 10f
    const val SEGMENTED_TRACK = 12f
    const val MD = 14f
    const val LG = 18f
    const val DIALOG = 24f
    const val SHEET = 26f
    const val PILL = 999f

    const val TOP_BAR_BTN_DP = 40f
    const val TOP_BAR_BTN_RADIUS_DP = 20f
    const val TOP_BAR_BTN_ELEVATION_DP = 6f
    const val TOP_BAR_BTN_SIZE = TOP_BAR_BTN_DP
    const val TOP_BAR_BTN_RADIUS = TOP_BAR_BTN_RADIUS_DP
    const val TOP_BAR_BTN_ELEVATION = TOP_BAR_BTN_ELEVATION_DP
}

/**
 * Unified mobile typography scale (sp) with hard floor >= 11sp — Milo Design System v2.0.
 */
object MiloTypography {
    const val BADGE = 11f
    const val META = 12f
    const val SUB = 13f
    const val BODY_UI = 14f
    const val CHAT_BODY = 16f
    const val TITLE = 17f
    const val HERO = 20f
}

/**
 * Unified motion & physics single source of truth — Milo Design System v2.0.
 * Calm, crisp, critically damped: exact cubic-bezier(0.22, 1, 0.36, 1) match with macOS & Linux.
 */
object MiloMotion {
    val EASE_OUT: Interpolator by lazy {
        try {
            PathInterpolator(0.22f, 1f, 0.36f, 1f).also { it.getInterpolation(0.5f) }
        } catch (_: Throwable) {
            // Pure cubic ease-out fallback for JVM unit tests where Android framework stubs throw
            Interpolator { x ->
                val t = x.coerceIn(0f, 1f)
                val inv = 1f - t
                1f - inv * inv * inv
            }
        }
    }

    const val PRESS_DOWN_MS = 80L
    const val PRESS_UP_MS = 140L
    const val QUICK_MS = 160L
    const val STANDARD_MS = 180L
    const val SHEET_EXIT_MS = 180L
    const val GREETING_MS = 240L
    const val AMBIENT_BREATH_MS = 2400L

    const val SPRING_SNAPPY_STIFFNESS = 500f
    const val SPRING_SNAPPY_DAMPING = 0.88f

    const val SPRING_SHEET_STIFFNESS = 460f
    const val SPRING_SHEET_DAMPING = 0.94f

    /** Critically-calm disclosure spring matching iOS `response: 0.34, dampingFraction: 0.98` (zero bounce). */
    const val SPRING_ACCORDION_STIFFNESS = 360f
    const val SPRING_ACCORDION_DAMPING = 0.98f

    const val SPRING_NAV_STIFFNESS = 460f
    const val SPRING_NAV_DAMPING = 0.98f

    /**
     * Scale normalized [0..1] or tab-index [0..N] spring domains by 1000f so C++20's
     * 0.05 position settle threshold equals 0.005% instead of a visible 5% end-snap.
     */
    const val SPRING_NORM_SCALE = 1000f

    const val PRESS_SCALE = 0.96f

    /**
     * Pure-neutral monochrome ripple & persistent selection veil tint tokens (`R == G == B`, zero blue/slate cast).
     * Android `RippleDrawable` splits alpha across its state-layer veil and expanding ripple wave,
     * so 0x2B / 0x34 yields crisp native depth while `PRESS_SELECTION_*` (`14%` light / `16%` dark)
     * matches Apple iOS Settings cell selection during navigation push & pop-back transitions.
     */
    const val PRESS_RIPPLE_LIGHT: Int = 0x2B0D0D0D
    const val PRESS_RIPPLE_DARK: Int = 0x34FFFFFF
    const val PRESS_SELECTION_LIGHT: Int = 0x240D0D0D
    const val PRESS_SELECTION_DARK: Int = 0x29FFFFFF
    const val SELECTION_POP_HOLD_MS: Long = 55L
    const val SELECTION_FADE_OUT_MS: Long = 225L
    const val SELECTION_INTERACTIVE_FADE_OUT_MS: Long = 170L
    const val SELECTION_FALLBACK_FADE_OUT_MS: Long = 140L

    /**
     * Maps live detail cover fraction (`1f` fully covered -> `0f` fully revealed) to row/card selection
     * veil alpha (`1f` -> `0f`), matching iOS `MiloPopScrubMath.selectionAlpha` 1:1 (Apple iOS 18.7 Settings
     * empirical linear curve: `1 - min(1, popProgress / 0.98)`, clean `0f` right before settle).
     */
    fun selectionAlphaForCoverFraction(coverFraction: Float): Float {
        val popProgress = 1f - coverFraction.coerceIn(0f, 1f)
        val normalized = (popProgress / 0.98f).coerceIn(0f, 1f)
        return (1f - normalized).coerceIn(0f, 1f)
    }

    /**
     * Continuous optical alpha curve for accordion disclosure reveals (zero binary jump at `fraction -> 0`):
     * - Expanding: blooms smoothly to full opacity over `[0..0.58]` so newly revealed rows are immediately legible.
     * - Collapsing: stays gently legible through early shrink and dissolves cleanly to `0f` as the drawer closes.
     */
    fun accordionContentAlpha(fraction: Float, expanding: Boolean): Float {
        val p = fraction.coerceIn(0f, 1f)
        if (p <= 0.0005f) return 0f
        if (p >= 0.9995f) return 1f
        val t = if (expanding) (p / 0.58f).coerceIn(0f, 1f) else (p / 0.78f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Gentle quadratic top-anchored unfurl glide (`-maxTravelPx -> 0f`) with zero slope at rest.
     */
    fun accordionContentTranslationY(fraction: Float, maxTravelPx: Float): Float {
        val p = fraction.coerceIn(0f, 1f)
        if (p <= 0.0005f || p >= 0.9995f) return 0f
        val inv = 1f - p
        return -maxTravelPx * inv * inv
    }
}

/**
 * Pure-neutral monochrome pressed shading color for light/dark surfaces.
 */
fun miloPressRippleColor(isDark: Boolean, onDarkSurface: Boolean = false): Int =
    if (isDark || onDarkSurface) MiloMotion.PRESS_RIPPLE_DARK else MiloMotion.PRESS_RIPPLE_LIGHT

/**
 * Pure-neutral monochrome persistent selection veil color for pushed navigation rows/cards.
 */
fun miloPressSelectionColor(isDark: Boolean, onDarkSurface: Boolean = false): Int =
    if (isDark || onDarkSurface) MiloMotion.PRESS_SELECTION_DARK else MiloMotion.PRESS_SELECTION_LIGHT

/**
 * Tagged hardware-accelerated bounded `RippleDrawable` with built-in iOS-Settings-style
 * persistent navigation selection veil and silky ease-out deselection animator.
 * Re-calling on RecyclerView rebinds and theme passes is O(1), allocation-free, and zero-conflict with `View.tag`.
 */
class MiloPressRippleDrawable(
    val rippleColorKey: Int,
    val selectionColorKey: Int,
    val cornerRadiusPxKey: Float,
    val isCircleKey: Boolean,
    mask: GradientDrawable,
) : RippleDrawable(ColorStateList.valueOf(rippleColorKey), null, mask) {

    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = selectionColorKey
    }
    private val selectionRect = RectF()
    private val selectionBaseAlpha: Int = (selectionColorKey ushr 24) and 0xFF
    private var selectionVeilFraction: Float = 0f
    private var fadeAnimator: ValueAnimator? = null

    val isSelectionActive: Boolean
        get() = selectionVeilFraction > 0.004f

    fun matches(rippleColor: Int, selectionColor: Int, cornerRadiusPx: Float, isCircle: Boolean): Boolean =
        rippleColorKey == rippleColor &&
            selectionColorKey == selectionColor &&
            isCircleKey == isCircle &&
            kotlin.math.abs(cornerRadiusPxKey - cornerRadiusPx) < 0.25f

    /**
     * Immediately latches the solid neutral selection veil (`0ms` onset) so the tapped row/card stays
     * visibly highlighted throughout the entire navigation push and swipe-back transition.
     */
    fun latchSelection() {
        fadeAnimator?.cancel()
        fadeAnimator = null
        if (selectionVeilFraction != 1f) {
            selectionVeilFraction = 1f
            invalidateSelf()
        }
    }

    /**
     * Smoothly dissolves the latched selection veil in lockstep with the pop-back transition
     * (`startDelayMs` anchors spatial identity briefly before easing out so zero grey lingers after landing).
     */
    fun fadeOutSelection(
        durationMs: Long = MiloMotion.SELECTION_FADE_OUT_MS,
        startDelayMs: Long = 0L,
    ) {
        fadeAnimator?.cancel()
        fadeAnimator = null
        val start = selectionVeilFraction
        if (start <= 0.004f) {
            selectionVeilFraction = 0f
            return
        }
        if (!ValueAnimator.areAnimatorsEnabled() || durationMs <= 0L) {
            selectionVeilFraction = 0f
            invalidateSelf()
            return
        }
        fadeAnimator = ValueAnimator.ofFloat(start, 0f).apply {
            startDelay = startDelayMs.coerceAtLeast(0L)
            duration = durationMs
            interpolator = MiloMotion.EASE_OUT
            addUpdateListener { anim ->
                selectionVeilFraction = (anim.animatedValue as Float).coerceIn(0f, 1f)
                invalidateSelf()
            }
            start()
        }
    }

    /**
     * Directly scrubs the selection veil opacity 1:1 with live pop / predictive-back transition progress
     * (`fraction = 1f` fully covered -> `0f` fully revealed) at 120Hz using the perceptual Settings curve.
     */
    fun setSelectionFraction(fraction: Float) {
        fadeAnimator?.cancel()
        fadeAnimator = null
        val curved = MiloMotion.selectionAlphaForCoverFraction(fraction)
        if (kotlin.math.abs(selectionVeilFraction - curved) > 0.002f || ((curved == 0f || curved == 1f) && selectionVeilFraction != curved)) {
            selectionVeilFraction = curved
            invalidateSelf()
        }
    }

    fun clearSelectionImmediate() {
        fadeAnimator?.cancel()
        fadeAnimator = null
        if (selectionVeilFraction != 0f) {
            selectionVeilFraction = 0f
            invalidateSelf()
        }
    }

    override fun draw(canvas: Canvas) {
        if (selectionVeilFraction > 0.004f) {
            val b = bounds
            if (!b.isEmpty) {
                selectionPaint.alpha = (selectionBaseAlpha * selectionVeilFraction).toInt().coerceIn(0, 255)
                selectionRect.set(b)
                when {
                    isCircleKey -> {
                        val r = kotlin.math.min(selectionRect.width(), selectionRect.height()) * 0.5f
                        canvas.drawCircle(selectionRect.centerX(), selectionRect.centerY(), r, selectionPaint)
                    }
                    cornerRadiusPxKey > 0.25f -> {
                        canvas.drawRoundRect(selectionRect, cornerRadiusPxKey, cornerRadiusPxKey, selectionPaint)
                    }
                    else -> {
                        canvas.drawRect(selectionRect, selectionPaint)
                    }
                }
            }
        }
        super.draw(canvas)
    }
}

fun createPressRippleDrawable(
    isDark: Boolean,
    cornerRadiusPx: Float = 0f,
    onDarkSurface: Boolean = false,
    isCircle: Boolean = false,
): MiloPressRippleDrawable {
    val rippleColor = miloPressRippleColor(isDark = isDark, onDarkSurface = onDarkSurface)
    val selectionColor = miloPressSelectionColor(isDark = isDark, onDarkSurface = onDarkSurface)
    val mask = GradientDrawable().apply {
        setColor(0xFFFFFFFF.toInt())
        if (isCircle) {
            shape = GradientDrawable.OVAL
        } else {
            shape = GradientDrawable.RECTANGLE
            if (cornerRadiusPx > 0f) {
                cornerRadius = cornerRadiusPx
            }
        }
    }
    return MiloPressRippleDrawable(
        rippleColorKey = rippleColor,
        selectionColorKey = selectionColor,
        cornerRadiusPxKey = if (isCircle) 0f else cornerRadiusPx.coerceAtLeast(0f),
        isCircleKey = isCircle,
        mask = mask,
    )
}

/**
 * Installs a hardware-accelerated bounded monochrome pressed-shading ripple on `View.foreground`
 * (supported on all views since `minSdk = 26`). Preserves existing view backgrounds, borders, and
 * `View.tag`. Re-calling on theme change or RecyclerView rebind is O(1) and allocation-free when unchanged.
 */
fun View.applyPressFeedbackPx(
    isDark: Boolean,
    cornerRadiusPx: Float = 0f,
    onDarkSurface: Boolean = false,
    isCircle: Boolean = false,
) {
    val rippleColor = miloPressRippleColor(isDark = isDark, onDarkSurface = onDarkSurface)
    val selectionColor = miloPressSelectionColor(isDark = isDark, onDarkSurface = onDarkSurface)
    val effectiveRadius = if (isCircle) 0f else cornerRadiusPx.coerceAtLeast(0f)
    val existing = foreground as? MiloPressRippleDrawable
    if (existing != null && existing.matches(rippleColor, selectionColor, effectiveRadius, isCircle)) {
        return
    }
    val wasSelected = existing?.isSelectionActive == true
    foreground = createPressRippleDrawable(
        isDark = isDark,
        cornerRadiusPx = effectiveRadius,
        onDarkSurface = onDarkSurface,
        isCircle = isCircle,
    ).also { created ->
        if (wasSelected) {
            created.latchSelection()
        }
    }
}

fun View.latchPressSelection() {
    (foreground as? MiloPressRippleDrawable)?.latchSelection()
}

fun View.fadeOutPressSelection(
    durationMs: Long = MiloMotion.SELECTION_FADE_OUT_MS,
    startDelayMs: Long = 0L,
) {
    (foreground as? MiloPressRippleDrawable)?.fadeOutSelection(durationMs, startDelayMs)
}

fun View.setPressSelectionFraction(fraction: Float) {
    (foreground as? MiloPressRippleDrawable)?.setSelectionFraction(fraction)
}

fun View.clearPressSelectionImmediate() {
    (foreground as? MiloPressRippleDrawable)?.clearSelectionImmediate()
}

fun View.applyPressFeedback(
    isDark: Boolean,
    cornerRadiusDp: Float = 0f,
    onDarkSurface: Boolean = false,
    isCircle: Boolean = false,
) {
    applyPressFeedbackPx(
        isDark = isDark,
        cornerRadiusPx = if (cornerRadiusDp > 0f) dpF(cornerRadiusDp) else 0f,
        onDarkSurface = onDarkSurface,
        isCircle = isCircle,
    )
}

fun View.applyPressFeedback(
    palette: ThemePalette,
    cornerRadiusDp: Float = 0f,
    onDarkSurface: Boolean = false,
    isCircle: Boolean = false,
) {
    applyPressFeedback(
        isDark = palette.isDark,
        cornerRadiusDp = cornerRadiusDp,
        onDarkSurface = onDarkSurface,
        isCircle = isCircle,
    )
}

/** Driven by native pressed state, including drag-out, cancellation and keyboard input.
 * Does not consume touch or cancel the composer's independent position/alpha animations. */
internal fun View.installComposerPressFeedback() {
    fun scale(target: Float, durationMs: Long) = ObjectAnimator.ofPropertyValuesHolder(
        this,
        PropertyValuesHolder.ofFloat(View.SCALE_X, target),
        PropertyValuesHolder.ofFloat(View.SCALE_Y, target),
    ).apply {
        duration = durationMs
        interpolator = MiloMotion.EASE_OUT
    }
    stateListAnimator = StateListAnimator().apply {
        addState(
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed),
            scale(MiloMotion.PRESS_SCALE, MiloMotion.PRESS_DOWN_MS),
        )
        addState(intArrayOf(), scale(1f, MiloMotion.PRESS_UP_MS))
    }
}

/**
 * Standardized tactile press scale feedback using MiloMotion.EASE_OUT.
 */
fun View.applyPressScaleFeedback(pressed: Boolean, scaleDown: Float = MiloMotion.PRESS_SCALE) {
    animate().cancel()
    val target = if (pressed) scaleDown else 1f
    if (!ValueAnimator.areAnimatorsEnabled()) {
        scaleX = target
        scaleY = target
        return
    }
    animate()
        .scaleX(target)
        .scaleY(target)
        .setDuration(if (pressed) MiloMotion.PRESS_DOWN_MS else MiloMotion.PRESS_UP_MS)
        .setInterpolator(MiloMotion.EASE_OUT)
        .start()
}

/**
 * Unified Quiet-Luxury 44x26dp tactile switch (replaces SwitchCompat and ad-hoc toggles).
 * Driven by 120Hz critically damped spring physics in 0..1000f space with smooth track/thumb color blend.
 */
class MiloSwitchView(context: Context) : View(context) {

    var isChecked: Boolean = false
        private set

    var onCheckedChange: ((Boolean) -> Unit)? = null

    private var palette: ThemePalette = AppTheme.Light
    private var progress: Float = 0f

    private val trackWidthPx = dpF(44f)
    private val trackHeightPx = dpF(26f)
    private val thumbInsetPx = dpF(3f)
    private val strokePx = dpF(1f)

    private val trackRect = RectF()
    private val trackFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val trackStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }
    private val thumbShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val thumbSpring = ChoreographerSpringAnimator(
        stiffness = MiloMotion.SPRING_SNAPPY_STIFFNESS,
        dampingRatio = MiloMotion.SPRING_SNAPPY_DAMPING,
        onUpdate = { scaled ->
            progress = (scaled / MiloMotion.SPRING_NORM_SCALE).coerceIn(0f, 1f)
            invalidate()
        },
    )

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener {
            if (!isEnabled) return@setOnClickListener
            HapticsEngine.gestureDetent(this)
            setCheckedInternal(!isChecked, animate = true, notify = true)
        }
    }

    fun applyPalette(palette: ThemePalette) {
        if (this.palette != palette) {
            this.palette = palette
            invalidate()
        }
    }

    fun setChecked(checked: Boolean, animate: Boolean = false) {
        setCheckedInternal(checked, animate = animate, notify = false)
    }

    fun bind(checked: Boolean, palette: ThemePalette, animate: Boolean = false) {
        this.palette = palette
        setCheckedInternal(checked, animate = animate, notify = false)
        invalidate()
    }

    fun setCheckedAnimated(checked: Boolean, notify: Boolean = false) {
        setCheckedInternal(checked, animate = true, notify = notify)
    }

    private fun setCheckedInternal(checked: Boolean, animate: Boolean, notify: Boolean) {
        val changed = isChecked != checked
        isChecked = checked
        isSelected = checked
        val targetScaled = if (checked) MiloMotion.SPRING_NORM_SCALE else 0f
        if (animate && ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow) {
            thumbSpring.animateTo(progress * MiloMotion.SPRING_NORM_SCALE, targetScaled)
        } else {
            thumbSpring.snapTo(targetScaled)
        }
        if (notify && changed) {
            onCheckedChange?.invoke(checked)
        }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.45f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isEnabled) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> applyPressScaleFeedback(true, 0.94f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> applyPressScaleFeedback(false)
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredW = (trackWidthPx + paddingLeft + paddingRight).toInt()
        val desiredH = (trackHeightPx + paddingTop + paddingBottom).toInt()
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = paddingLeft + (width - paddingLeft - paddingRight) * 0.5f
        val cy = paddingTop + (height - paddingTop - paddingBottom) * 0.5f
        val left = cx - trackWidthPx * 0.5f
        val top = cy - trackHeightPx * 0.5f
        val right = left + trackWidthPx
        val bottom = top + trackHeightPx
        val radius = trackHeightPx * 0.5f

        val t = progress.coerceIn(0f, 1f)
        val p = palette

        trackFillPaint.color = ColorUtils.blendARGB(p.segmentedTrackBg, p.accent, t)
        trackRect.set(left, top, right, bottom)
        canvas.drawRoundRect(trackRect, radius, radius, trackFillPaint)

        // Hairline border fades out smoothly when ON
        val offStrokeAlpha = ((p.borderStrong ushr 24) and 0xFF)
        val strokeAlpha = (offStrokeAlpha * (1f - t)).toInt().coerceIn(0, 255)
        if (strokeAlpha > 0) {
            trackStrokePaint.color = (p.borderStrong and 0x00FFFFFF) or (strokeAlpha shl 24)
            val halfStroke = strokePx * 0.5f
            trackRect.set(left + halfStroke, top + halfStroke, right - halfStroke, bottom - halfStroke)
            canvas.drawRoundRect(trackRect, radius - halfStroke, radius - halfStroke, trackStrokePaint)
        }

        val thumbDiameter = trackHeightPx - thumbInsetPx * 2f
        val thumbRadius = thumbDiameter * 0.5f
        val travel = (trackWidthPx - thumbInsetPx * 2f - thumbDiameter).coerceAtLeast(0f)
        val thumbCx = left + thumbInsetPx + thumbRadius + travel * t

        // Soft grounding shadow under thumb in Light mode
        if (!p.isDark) {
            thumbShadowPaint.color = 0x16000000
            canvas.drawCircle(thumbCx, cy + dpF(0.8f), thumbRadius, thumbShadowPaint)
        }

        val offThumbColor = if (p.isDark) 0xFFECECEC.toInt() else 0xFFFFFFFF.toInt()
        thumbPaint.color = ColorUtils.blendARGB(offThumbColor, p.onAccent, t)
        canvas.drawCircle(thumbCx, cy, thumbRadius, thumbPaint)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = isChecked
    }

    override fun onDetachedFromWindow() {
        thumbSpring.stop()
        animate().cancel()
        super.onDetachedFromWindow()
    }
}
