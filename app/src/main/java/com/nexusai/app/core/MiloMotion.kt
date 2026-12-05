package com.nexusai.app.core

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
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

    const val SPRING_NAV_STIFFNESS = 460f
    const val SPRING_NAV_DAMPING = 0.98f

    /**
     * Scale normalized [0..1] or tab-index [0..N] spring domains by 1000f so C++20's
     * 0.05 position settle threshold equals 0.005% instead of a visible 5% end-snap.
     */
    const val SPRING_NORM_SCALE = 1000f

    const val PRESS_SCALE = 0.96f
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
