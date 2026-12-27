package com.nexusai.app.core

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreaker
import android.os.Build
import android.os.SystemClock
import android.text.Layout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import com.nexusai.app.model.ActivityIndicatorState
import com.nexusai.app.model.HostOsKind
import java.util.EnumMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

fun Context.dp(value: Float): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).roundToInt()

fun Context.dpF(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

fun View.dp(value: Float): Int = context.dp(value)
fun View.dpF(value: Float): Float = context.dpF(value)

val fontRegular: Typeface by lazy { Typeface.create("sans-serif", Typeface.NORMAL) }
val fontMedium: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
val fontSemibold: Typeface by lazy {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Typeface.create(Typeface.DEFAULT, 600, false)
    } else {
        Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
}
val fontBold: Typeface by lazy {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Typeface.create(Typeface.DEFAULT, 700, false)
    } else {
        Typeface.create("sans-serif", Typeface.BOLD)
    }
}

fun TextView.applyReadableBodyStyle(letterSpacingEm: Float = 0.006f) {
    includeFontPadding = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        isFallbackLineSpacing = true
    }
    letterSpacing = letterSpacingEm
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        breakStrategy = LineBreaker.BREAK_STRATEGY_HIGH_QUALITY
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    }
}

internal fun computeAutoFitTextSizeSp(
    text: String,
    availableWidthPx: Float,
    maxSp: Float = 12.5f,
    minSp: Float = 11.0f,
    measureAtSp: (Float) -> Float,
): Float {
    val safeMax = maxOf(maxSp, minSp)
    val safeMin = minOf(maxSp, minSp)
    if (text.isEmpty() || availableWidthPx <= 0f) return safeMax
    if (measureAtSp(safeMax) <= availableWidthPx + 0.5f) return safeMax
    if (measureAtSp(safeMin) >= availableWidthPx) return safeMin
    var lo = safeMin
    var hi = safeMax
    repeat(8) {
        val mid = (lo + hi) * 0.5f
        if (measureAtSp(mid) <= availableWidthPx) {
            lo = mid
        } else {
            hi = mid
        }
    }
    return lo
}

internal fun smootherStep01(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * t * (t * (t * 6f - 15f) + 10f)
}

internal fun buildSmoothEdgeFadeStops(
    baseColor: Int,
    maxAlpha: Float,
    power: Float = 1.25f,
    invertDirection: Boolean = false,
    steps: Int = 16,
): Pair<IntArray, FloatArray> {
    val count = steps.coerceAtLeast(2)
    val rgb = baseColor and 0x00FFFFFF
    val clampedMax = maxAlpha.coerceIn(0f, 1f)
    val colors = IntArray(count)
    val positions = FloatArray(count)
    for (i in 0 until count) {
        val pos = i.toFloat() / (count - 1).toFloat()
        positions[i] = pos
        val progress = if (invertDirection) pos else (1f - pos)
        val shaped = smootherStep01(progress).pow(power)
        val a = (clampedMax * shaped * 255f).roundToInt().coerceIn(0, 255)
        colors[i] = rgb or (a shl 24)
    }
    return colors to positions
}

/**
 * C-infinity zero-plateau atmospheric top fade curve:
 * alpha(t) = maxAlpha * sin((1 - t) * PI / 2)^exponent.
 * Leaves zero flat interior knee/wall while vanishing smoothly (f(1)=f'(1)=f''(1)=0).
 */
internal fun computeTopAtmosphericAlpha(
    normalizedY: Float,
    maxAlpha: Float = 1f,
    exponent: Float = 2.35f,
): Float {
    val t = normalizedY.coerceIn(0f, 1f)
    val u = 1f - t
    val s = sin((u * Math.PI * 0.5).toFloat()).coerceAtLeast(0f)
    return (maxAlpha.coerceIn(0f, 1f) * s.pow(exponent)).coerceIn(0f, 1f)
}

internal fun buildTopAtmosphericGradientStops(
    baseColor: Int,
    maxAlpha: Float = 1f,
    topSolidFraction: Float = 0f,
    steps: Int = 64,
): Pair<IntArray, FloatArray> {
    val count = steps.coerceAtLeast(16)
    val solid = topSolidFraction.coerceIn(0f, 0.45f)
    val rgb = baseColor and 0x00FFFFFF
    val clampedMax = maxAlpha.coerceIn(0f, 1f)
    val colors = IntArray(count)
    val positions = FloatArray(count)
    val tailSpan = (1f - solid).coerceAtLeast(1e-4f)
    for (i in 0 until count) {
        val pos = i.toFloat() / (count - 1).toFloat()
        positions[i] = pos
        val t = if (pos <= solid) 0f else ((pos - solid) / tailSpan).coerceIn(0f, 1f)
        val a = (computeTopAtmosphericAlpha(t, clampedMax) * 255f).roundToInt().coerceIn(0, 255)
        colors[i] = rgb or (a shl 24)
    }
    colors[count - 1] = rgb
    return colors to positions
}

class AutoFitSingleLineTextView(
    context: Context,
    var maxTextSizeSp: Float = 12.5f,
    var minTextSizeSp: Float = 11.0f,
) : androidx.appcompat.widget.AppCompatTextView(context) {
    private val scratchPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var memoText: String? = null
    private var memoAvailW: Float = Float.NaN
    private var memoMaxSp: Float = Float.NaN
    private var memoMinSp: Float = Float.NaN
    private var memoTypeface: Typeface? = null
    private var memoLetterSpacing: Float = Float.NaN
    private var memoScaledDensity: Float = Float.NaN
    private var memoOptimalSp: Float = Float.NaN
    private var lastAppliedSp: Float = Float.NaN

    init {
        maxLines = 1
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            isFallbackLineSpacing = true
        }
        super.setTextSize(TypedValue.COMPLEX_UNIT_SP, maxTextSizeSp)
        lastAppliedSp = maxTextSizeSp
    }

    override fun setTextSize(unit: Int, size: Float) {
        if (unit == TypedValue.COMPLEX_UNIT_SP) {
            maxTextSizeSp = size
            lastAppliedSp = size
        } else {
            lastAppliedSp = Float.NaN
        }
        memoText = null
        super.setTextSize(unit, size)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val contentStr = text?.toString().orEmpty()
        val targetSp = if ((mode == MeasureSpec.AT_MOST || mode == MeasureSpec.EXACTLY) && contentStr.isNotEmpty()) {
            val availW = (MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight)
                .toFloat()
                .coerceAtLeast(0f)
            val dm = resources.displayMetrics
            @Suppress("DEPRECATION")
            val scaleFactor = dm.scaledDensity
            val tf = typeface
            val ls = letterSpacing
            if (memoText == contentStr &&
                memoAvailW == availW &&
                memoMaxSp == maxTextSizeSp &&
                memoMinSp == minTextSizeSp &&
                memoTypeface == tf &&
                memoLetterSpacing == ls &&
                memoScaledDensity == scaleFactor &&
                !memoOptimalSp.isNaN()
            ) {
                memoOptimalSp
            } else {
                scratchPaint.set(paint)
                scratchPaint.typeface = tf
                scratchPaint.letterSpacing = ls
                val computed = computeAutoFitTextSizeSp(
                    text = contentStr,
                    availableWidthPx = availW,
                    maxSp = maxTextSizeSp,
                    minSp = minTextSizeSp,
                ) { candidateSp ->
                    scratchPaint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, candidateSp, dm)
                    scratchPaint.measureText(contentStr)
                }
                memoText = contentStr
                memoAvailW = availW
                memoMaxSp = maxTextSizeSp
                memoMinSp = minTextSizeSp
                memoTypeface = tf
                memoLetterSpacing = ls
                memoScaledDensity = scaleFactor
                memoOptimalSp = computed
                computed
            }
        } else {
            maxTextSizeSp
        }
        if (lastAppliedSp != targetSp) {
            lastAppliedSp = targetSp
            super.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetSp)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

internal inline fun fittingModelLabel(full: String, compact: String, fits: (String) -> Boolean): String = when {
    fits(full) -> full
    fits(compact) -> compact
    else -> compact.substringAfterLast(' ').takeIf { it.isNotBlank() && fits(it) }.orEmpty()
}

/**
 * Keep the full model name accessible when only a short label or the logo fits.
 */
class ModelTriggerCapsuleLayout(context: Context) : ViewGroup(context) {
    val logoView = ImageView(context)
    val labelView = AutoFitSingleLineTextView(context, maxTextSizeSp = 12.5f, minTextSizeSp = 11.0f).apply {
        typeface = fontMedium
    }
    val chevronView = ImageView(context)

    private val logoSizePx = dp(15f)
    private val logoGapPx = dp(6f)
    private val chevronGapPx = dp(4f)
    private val chevronSizePx = dp(12f)

    init {
        setPadding(dp(10f), dp(5f), dp(8f), dp(5f))
        addView(logoView)
        addView(labelView)
        addView(chevronView)
    }

    private var fullLabel = ""
    private var compactLabel = ""

    fun setModelLabel(label: String, provider: String, model: String) {
        val compact = model.removePrefix("$provider ").ifBlank { model }
        val description = L("选择模型，$label", "Choose model, $label")
        if (fullLabel == label && compactLabel == compact && contentDescription == description) return
        fullLabel = label
        compactLabel = compact
        contentDescription = description
        tooltipText = label
        labelView.text = label
        requestLayout()
    }

    fun setCapsuleColor(color: Int) {
        background = android.graphics.drawable.InsetDrawable(roundedBg(color, dpF(14f)), 0, dp(6f), 0, dp(6f))
        // InsetDrawable supplies its own padding. Restore the horizontal space around the logo and chevron.
        setPadding(dp(10f), dp(6f), dp(8f), dp(6f))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val maxTotalW = if (wMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(widthMeasureSpec)
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val maxTotalH = if (hMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(heightMeasureSpec)

        val fixedW = paddingLeft + paddingRight + logoSizePx + logoGapPx + chevronGapPx + chevronSizePx
        val availH = if (maxTotalH == Int.MAX_VALUE) {
            Int.MAX_VALUE
        } else {
            (maxTotalH - paddingTop - paddingBottom).coerceAtLeast(0)
        }

        logoView.measure(
            MeasureSpec.makeMeasureSpec(logoSizePx, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(logoSizePx, MeasureSpec.EXACTLY),
        )
        chevronView.measure(
            MeasureSpec.makeMeasureSpec(chevronSizePx, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(chevronSizePx, MeasureSpec.EXACTLY),
        )

        val maxLabelW = if (maxTotalW == Int.MAX_VALUE) Int.MAX_VALUE else (maxTotalW - fixedW).coerceAtLeast(0)
        if (fullLabel.isNotEmpty()) {
            val minPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, labelView.minTextSizeSp, resources.displayMetrics)
            fun fits(value: String) = labelView.paint.measureText(value) * minPx / labelView.textSize <= maxLabelW
            val display = fittingModelLabel(fullLabel, compactLabel, ::fits)
            if (labelView.text != display) labelView.text = display
        }
        val labelWSpec = if (maxLabelW == Int.MAX_VALUE) {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        } else {
            MeasureSpec.makeMeasureSpec(maxLabelW, MeasureSpec.AT_MOST)
        }
        val labelHSpec = if (availH == Int.MAX_VALUE) {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        } else {
            MeasureSpec.makeMeasureSpec(availH, MeasureSpec.AT_MOST)
        }
        labelView.measure(labelWSpec, labelHSpec)

        val iconOnly = labelView.text.isEmpty()
        val desiredW = if (iconOnly) dp(44f) else fixedW + labelView.measuredWidth
        val finalW = when (wMode) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthMeasureSpec)
            MeasureSpec.AT_MOST -> desiredW.coerceAtMost(maxTotalW)
            else -> desiredW
        }
        val contentH = maxOf(logoSizePx, labelView.measuredHeight, chevronSizePx)
        val desiredH = paddingTop + paddingBottom + contentH
        val finalH = resolveSize(desiredH, heightMeasureSpec)
        setMeasuredDimension(finalW, finalH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val innerTop = paddingTop
        val innerBottom = (b - t) - paddingBottom
        val centerY = (innerTop + innerBottom) / 2
        var x = paddingLeft

        val logoTop = centerY - logoSizePx / 2
        if (labelView.text.isEmpty()) {
            val left = ((r - l) - logoSizePx) / 2
            logoView.layout(left, logoTop, left + logoSizePx, logoTop + logoSizePx)
            labelView.layout(0, 0, 0, 0)
            chevronView.layout(0, 0, 0, 0)
            return
        }
        logoView.layout(x, logoTop, x + logoSizePx, logoTop + logoSizePx)
        x += logoSizePx + logoGapPx

        val lw = labelView.measuredWidth
        val lh = labelView.measuredHeight
        val labelTop = centerY - lh / 2
        val maxLabelRight = (r - l) - paddingRight - chevronGapPx - chevronSizePx
        val labelRight = (x + lw).coerceAtMost(maxLabelRight.coerceAtLeast(x))
        labelView.layout(x, labelTop, labelRight, labelTop + lh)
        x = labelRight + chevronGapPx

        val chevTop = centerY - chevronSizePx / 2
        chevronView.layout(x, chevTop, x + chevronSizePx, chevTop + chevronSizePx)
    }
}

/**
 * Flexible middle slot inside a composer bottom action row that caps its primary pill width
 * to the exact remaining width between left/right fixed buttons and optional trailing trigger.
 */
class ComposerMiddleTriggerHost(context: Context) : ViewGroup(context) {
    var trailingView: View? = null
    private val gapPx = dp(4f)

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalW = MeasureSpec.getSize(widthMeasureSpec)
        val innerW = (totalW - paddingLeft - paddingRight).coerceAtLeast(0)
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val totalH = MeasureSpec.getSize(heightMeasureSpec)
        val availH = if (hMode == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            (totalH - paddingTop - paddingBottom).coerceAtLeast(0)
        }

        var trailReserve = 0
        var maxChildH = 0
        val trail = trailingView
        if (trail != null && trail.visibility != View.GONE) {
            val lp = trail.layoutParams
            val twSpec = when {
                lp != null && lp.width > 0 -> MeasureSpec.makeMeasureSpec(lp.width.coerceAtMost(innerW), MeasureSpec.EXACTLY)
                else -> MeasureSpec.makeMeasureSpec(innerW, MeasureSpec.AT_MOST)
            }
            val thSpec = when {
                lp != null && lp.height > 0 -> MeasureSpec.makeMeasureSpec(
                    if (availH == Int.MAX_VALUE) lp.height else lp.height.coerceAtMost(availH),
                    MeasureSpec.EXACTLY,
                )
                availH == Int.MAX_VALUE -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                else -> MeasureSpec.makeMeasureSpec(availH, MeasureSpec.AT_MOST)
            }
            trail.measure(twSpec, thSpec)
            // On very small displays keep the model picker tappable even with all send controls visible.
            if (innerW < trail.measuredWidth + gapPx + dp(44f)) {
                trail.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), thSpec)
            } else {
                trailReserve = trail.measuredWidth + gapPx
            }
            maxChildH = maxOf(maxChildH, trail.measuredHeight)
        }

        val maxPrimaryW = (innerW - trailReserve).coerceAtLeast(0)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child === trail || child.visibility == View.GONE) continue
            val lp = child.layoutParams
            val pwSpec = when {
                lp != null && lp.width == LayoutParams.MATCH_PARENT -> MeasureSpec.makeMeasureSpec(maxPrimaryW, MeasureSpec.EXACTLY)
                lp != null && lp.width > 0 -> MeasureSpec.makeMeasureSpec(lp.width.coerceAtMost(maxPrimaryW), MeasureSpec.EXACTLY)
                else -> MeasureSpec.makeMeasureSpec(maxPrimaryW, MeasureSpec.AT_MOST)
            }
            val phSpec = when {
                lp != null && lp.height > 0 -> MeasureSpec.makeMeasureSpec(
                    if (availH == Int.MAX_VALUE) lp.height else lp.height.coerceAtMost(availH),
                    MeasureSpec.EXACTLY,
                )
                availH == Int.MAX_VALUE -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                else -> MeasureSpec.makeMeasureSpec(availH, MeasureSpec.AT_MOST)
            }
            child.measure(pwSpec, phSpec)
            maxChildH = maxOf(maxChildH, child.measuredHeight)
        }

        val resolvedH = if (hMode == MeasureSpec.EXACTLY) {
            totalH
        } else {
            resolveSize(paddingTop + paddingBottom + maxChildH, heightMeasureSpec)
        }
        setMeasuredDimension(totalW, resolvedH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val innerTop = paddingTop
        val innerBottom = (b - t) - paddingBottom
        val centerY = (innerTop + innerBottom) / 2
        var x = paddingLeft
        val trail = trailingView

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child === trail || child.visibility == View.GONE) continue
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            val top = centerY - ch / 2
            child.layout(x, top, x + cw, top + ch)
            x += cw
            break
        }

        if (trail != null && trail.visibility != View.GONE) {
            val left = if (x > paddingLeft) x + gapPx else paddingLeft
            val tw = trail.measuredWidth
            val th = trail.measuredHeight
            val top = centerY - th / 2
            trail.layout(left, top, left + tw, top + th)
        }
    }
}

fun roundedBg(
    fillColor: Int,
    radiusPx: Float,
    strokeWidthPx: Int = 0,
    strokeColor: Int = 0,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = radiusPx
    setColor(fillColor)
    if (strokeWidthPx > 0) {
        setStroke(strokeWidthPx, strokeColor)
    }
}

fun circleBg(
    fillColor: Int,
    strokeWidthPx: Int = 0,
    strokeColor: Int = 0,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(fillColor)
    if (strokeWidthPx > 0) {
        setStroke(strokeWidthPx, strokeColor)
    }
}

fun topRoundedBg(
    fillColor: Int,
    topRadiusPx: Float,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadii = floatArrayOf(
        topRadiusPx, topRadiusPx,
        topRadiusPx, topRadiusPx,
        0f, 0f,
        0f, 0f,
    )
    setColor(fillColor)
}

fun applySoftShadow(view: View, elevationDp: Float, isDark: Boolean? = null) {
    val dark = isDark ?: ((view.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES)
    view.elevation = view.dpF(if (dark) elevationDp else elevationDp * 0.85f)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        view.outlineAmbientShadowColor = if (dark) 0x38000000 else 0x0D000000
        view.outlineSpotShadowColor = if (dark) 0x48000000 else 0x14000000
    }
}

fun makeDivider(context: Context, color: Int, startMarginDp: Float = 0f): View =
    View(context).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            context.dp(0.5f).coerceAtLeast(1),
        ).apply {
            if (startMarginDp > 0f) {
                marginStart = context.dp(startMarginDp)
            }
        }
        setBackgroundColor(color)
    }

enum class AppIcon {
    CHAT,
    BOT,
    PANEL,
    SIDEBAR,
    NEW_CHAT,
    SEND_UP,
    PLUS,
    SEARCH,
    VOICE,
    MIC,
    FOLDER,
    SPARKLE,
    DRAWING,
    CODE,
    GLOBE,
    PIN,
    UNPIN,
    MINI_PROGRAM,
    PLUGIN,
    BACK,
    ARROW_LEFT,
    MORE_DOTS,
    MORE_VERTICAL,
    CLOSE_CIRCLE,
    CLEAR_CIRCLE,
    THEME_TOGGLE,
    CHECK,
    CHEVRON_UP,
    CHEVRON_DOWN,
    CHEVRON_RIGHT,
    UNLINK,
    USERS,
    COPY,
    FORK,
    EDIT,
    FOLDER_INPUT,
    FOLDER_OUTPUT,
    ARCHIVE,
    LOCK,
    TRASH,
    SHARE,
    REPLY,
    FORWARD,
    MULTI_SELECT,
    SELECT_TEXT,
    STOP,
    ZAP,
    CLOCK,
    PLAY,
    PAUSE,
    SETTINGS,
    USAGE,
    DEVICES,
    IMAGE,
    FILE,
    VIDEO,
    CAMERA,
    PLAN,
    CLOSE,
    REFRESH,
    POINTER_HAND,
    CLIPBOARD_PASTE,
    KEYBOARD,
    USER,
    SLIDERS,
    KEY,
    SWITCH_HORIZONTAL,
    LOG_IN,
}

/**
 * Precision 24x24 Lucide SVG cubic-Bezier vector drawable with cached path & matrix scaling.
 */
class AppIconDrawable(
    icon: AppIcon,
    color: Int,
    strokeWidthPx: Float,
) : Drawable() {

    var icon: AppIcon = icon
        set(value) {
            if (field != value) {
                field = value
                rebuildScaledPath()
                invalidateSelf()
            }
        }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = strokeWidthPx
        this.color = color
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    private val scaledPath = Path()
    private val scaleMatrix = Matrix()

    init {
        rebuildScaledPath()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildScaledPath()
    }

    private fun rebuildScaledPath() {
        val b = bounds
        if (b.isEmpty) return
        val basePath = cachedBasePath(icon)
        scaleMatrix.reset()
        scaleMatrix.setScale(b.width() / 24f, b.height() / 24f)
        scaleMatrix.postTranslate(b.left.toFloat(), b.top.toFloat())
        scaledPath.reset()
        basePath.transform(scaleMatrix, scaledPath)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return

        when (icon) {
            AppIcon.MORE_DOTS -> {
                val cy = b.exactCenterY()
                val r = b.width() * 0.068f
                canvas.drawCircle(b.left + b.width() * 0.25f, cy, r, fillPaint)
                canvas.drawCircle(b.left + b.width() * 0.50f, cy, r, fillPaint)
                canvas.drawCircle(b.left + b.width() * 0.75f, cy, r, fillPaint)
            }
            AppIcon.MORE_VERTICAL -> {
                val cx = b.exactCenterX()
                val r = b.height() * 0.068f
                canvas.drawCircle(cx, b.top + b.height() * 0.24f, r, fillPaint)
                canvas.drawCircle(cx, b.top + b.height() * 0.50f, r, fillPaint)
                canvas.drawCircle(cx, b.top + b.height() * 0.76f, r, fillPaint)
            }
            AppIcon.CLOSE_CIRCLE -> {
                canvas.drawPath(scaledPath, strokePaint)
            }
            AppIcon.STOP -> {
                val r = b.width() * 0.12f
                val rect = RectF(
                    b.left + b.width() * 0.27f,
                    b.top + b.height() * 0.27f,
                    b.left + b.width() * 0.73f,
                    b.top + b.height() * 0.73f,
                )
                canvas.drawRoundRect(rect, r, r, fillPaint)
            }
            else -> {
                canvas.drawPath(scaledPath, strokePaint)
            }
        }
    }

    fun setColor(color: Int) {
        if (strokePaint.color != color || fillPaint.color != color) {
            strokePaint.color = color
            fillPaint.color = color
            invalidateSelf()
        }
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val pathCache = HashMap<AppIcon, Path>(32)

        private fun cachedBasePath(icon: AppIcon): Path {
            return pathCache.getOrPut(icon) {
                PathParser.createPathFromPathData(svgPathData(icon))
            }
        }

        private fun svgPathData(icon: AppIcon): String = when (icon) {
            AppIcon.CHAT ->
                "M 7.9,20 A 9,9 0 1,0 4,16.1 L 2,22 Z"

            AppIcon.BOT ->
                "M 12,8 V 4 H 8 M 6,8 H 18 A 2,2 0 0,1 20,10 V 18 A 2,2 0 0,1 18,20 H 6 A 2,2 0 0,1 4,18 V 10 A 2,2 0 0,1 6,8 Z M 2,14 H 4 M 20,14 H 22 M 15,13 V 15 M 9,13 V 15"

            AppIcon.PANEL ->
                "M 4.5,3 H 8.5 A 1.5,1.5 0 0,1 10,4.5 V 8.5 A 1.5,1.5 0 0,1 8.5,10 H 4.5 A 1.5,1.5 0 0,1 3,8.5 V 4.5 A 1.5,1.5 0 0,1 4.5,3 Z " +
                    "M 15.5,3 H 19.5 A 1.5,1.5 0 0,1 21,4.5 V 8.5 A 1.5,1.5 0 0,1 19.5,10 H 15.5 A 1.5,1.5 0 0,1 14,8.5 V 4.5 A 1.5,1.5 0 0,1 15.5,3 Z " +
                    "M 4.5,14 H 8.5 A 1.5,1.5 0 0,1 10,15.5 V 19.5 A 1.5,1.5 0 0,1 8.5,21 H 4.5 A 1.5,1.5 0 0,1 3,19.5 V 15.5 A 1.5,1.5 0 0,1 4.5,14 Z " +
                    "M 15.5,14 H 19.5 A 1.5,1.5 0 0,1 21,15.5 V 19.5 A 1.5,1.5 0 0,1 19.5,21 H 15.5 A 1.5,1.5 0 0,1 14,19.5 V 15.5 A 1.5,1.5 0 0,1 15.5,14 Z"

            AppIcon.SIDEBAR ->
                "M 4,9.5 H 20 M 4,15.5 H 13.5"

            AppIcon.NEW_CHAT ->
                "M 11.5,3.5 H 5.5 A 2,2 0 0,0 3.5,5.5 V 18.5 A 2,2 0 0,0 5.5,20.5 H 18.5 A 2,2 0 0,0 20.5,18.5 V 12.5 " +
                    "M 17.6,3.2 A 2.2627,2.2627 0 0,1 20.8,6.4 L 12.3,14.9 L 8.0,16.0 L 9.1,11.7 Z"

            AppIcon.SEND_UP ->
                "M 12,19 V 5 M 5,12 L 12,5 L 19,12"

            AppIcon.PLUS ->
                "M 12,5 V 19 M 5,12 H 19"

            AppIcon.SEARCH ->
                "M 4,11 a 7,7 0 1,0 14,0 a 7,7 0 1,0 -14,0 M 21,21 L 16.65,16.65"

            AppIcon.VOICE ->
                "M 2,10 V 13 M 6,6 V 17 M 10,3 V 21 M 14,8 V 15 M 18,5 V 18 M 22,10 V 13"

            AppIcon.MIC ->
                "M 12,2 A 3,3 0 0,0 9,5 V 12 A 3,3 0 0,0 15,12 V 5 A 3,3 0 0,0 12,2 Z M 19,10 V 12 A 7,7 0 0,1 5,12 V 10 M 12,19 V 22"

            AppIcon.FOLDER ->
                "M 20,20 A 2,2 0 0,0 22,18 V 8 A 2,2 0 0,0 20,6 H 12.1 A 2,2 0 0,1 10.4,5.1 L 9.6,3.9 A 2,2 0 0,0 7.9,3 H 4 A 2,2 0 0,0 2,5 V 18 A 2,2 0 0,0 4,20 Z"

            AppIcon.SPARKLE ->
                "M 9.937,15.5 A 2,2 0 0,0 8.5,14.063 L 2.365,12.487 A 0.5,0.5 0 0,1 2.365,11.517 L 8.5,9.94 A 2,2 0 0,0 9.937,8.503 L 11.513,2.368 A 0.5,0.5 0 0,1 12.483,2.368 L 14.06,8.503 A 2,2 0 0,0 15.497,9.94 L 21.632,11.517 A 0.5,0.5 0 0,1 21.632,12.487 L 15.497,14.064 A 2,2 0 0,0 14.06,15.5 L 12.483,21.635 A 0.5,0.5 0 0,1 11.513,21.635 Z"

            AppIcon.DRAWING ->
                "M 21.64,3.64 L 20.36,2.36 A 1.21,1.21 0 0,0 18.64,2.36 L 2.36,18.64 A 1.21,1.21 0 0,0 2.36,20.36 L 3.64,21.64 A 1.21,1.21 0 0,0 5.36,21.64 L 21.64,5.36 A 1.21,1.21 0 0,0 21.64,3.64 Z M 14,7 L 17,10 M 5,6 V 2 M 3,4 H 7 M 19,18 V 14 M 17,16 H 21"

            AppIcon.CODE ->
                "M 18,16 L 22,12 L 18,8 M 6,8 L 2,12 L 6,16 M 14.5,4 L 9.5,20"

            AppIcon.GLOBE ->
                "M 2,12 a 10,10 0 1,0 20,0 a 10,10 0 1,0 -20,0 M 12,2 A 14.5,14.5 0 0,0 12,22 A 14.5,14.5 0 0,0 12,2 M 2,12 H 22"

            AppIcon.PIN ->
                "M 12,17 V 22 M 9,10.76 A 2,2 0 0,1 7.89,12.55 L 7.11,12.94 A 2,2 0 0,0 6,14.73 V 16 A 1,1 0 0,0 7,17 H 17 A 1,1 0 0,0 18,16 V 14.73 A 2,2 0 0,0 16.89,12.94 L 16.11,12.55 A 2,2 0 0,1 15,10.76 V 7 A 1,1 0 0,1 16,6 A 2,2 0 0,0 16,2 H 8 A 2,2 0 0,0 8,6 A 1,1 0 0,1 9,7 Z"

            AppIcon.UNPIN ->
                "M 2,2 L 22,22 M 12,17 V 22 M 9,9 V 10.76 A 2,2 0 0,1 7.89,12.55 L 7.11,12.94 A 2,2 0 0,0 6,14.73 V 16 A 1,1 0 0,0 7,17 H 17 M 15,9.34 V 7 A 1,1 0 0,1 16,6 A 2,2 0 0,0 16,2 H 8.89"

            AppIcon.MINI_PROGRAM ->
                "M 15,7 A 4,4 0 0,1 15,15 H 12 M 9,17 A 4,4 0 0,1 9,9 H 12 M 9,15 L 15,9"

            AppIcon.PLUGIN ->
                "M 12,22 V 17 M 9,8 V 2 M 15,8 V 2 M 18,8 V 13 A 4,4 0 0,1 14,17 H 10 A 4,4 0 0,1 6,13 V 8 Z"

            AppIcon.BACK ->
                "M 15,18 L 9,12 L 15,6"

            AppIcon.ARROW_LEFT ->
                "M 19,12 H 5 M 12,19 L 5,12 L 12,5"

            AppIcon.MORE_DOTS ->
                "M 6,12 H 6.01"

            AppIcon.MORE_VERTICAL ->
                "M 12,6 V 6.01"

            AppIcon.CLOSE_CIRCLE ->
                "M 3,12 a 9,9 0 1,0 18,0 a 9,9 0 1,0 -18,0 M 15,9 L 9,15 M 9,9 L 15,15"

            AppIcon.CLEAR_CIRCLE ->
                "M 3,12 a 9,9 0 1,0 18,0 a 9,9 0 1,0 -18,0 M 15,9 L 9,15 M 9,9 L 15,15"

            AppIcon.THEME_TOGGLE ->
                "M 12,3 A 6,6 0 0,0 21,12 A 9,9 0 1,1 12,3 Z"

            AppIcon.CHECK ->
                "M 20,6 L 9,17 L 4,12"

            AppIcon.CHEVRON_UP ->
                "M 18,15 L 12,9 L 6,15"

            AppIcon.CHEVRON_DOWN ->
                "M 6,9 L 12,15 L 18,9"

            AppIcon.CHEVRON_RIGHT ->
                "M 9,18 L 15,12 L 9,6"

            AppIcon.UNLINK ->
                "M 18.84,12.25 L 20.56,10.53 A 5,5 0 0,0 13.49,3.46 L 11.77,5.18 M 5.16,11.75 L 3.44,13.47 A 5,5 0 0,0 10.51,20.54 L 12.23,18.82 M 8,2 V 5 M 2,8 H 5 M 16,19 V 22 M 19,16 H 22"

            AppIcon.USERS ->
                "M 16,21 V 19 A 4,4 0 0,0 12,15 H 6 A 4,4 0 0,0 2,19 V 21 M 5,7 a 4,4 0 1,0 8,0 a 4,4 0 1,0 -8,0 M 22,21 V 19 A 4,4 0 0,0 19,15.13 M 16,3.13 A 4,4 0 0,1 16,10.87"

            AppIcon.COPY ->
                "M 10,8 H 20 A 2,2 0 0,1 22,10 V 20 A 2,2 0 0,1 20,22 H 10 A 2,2 0 0,1 8,20 V 10 A 2,2 0 0,1 10,8 Z M 4,16 C 2.9,16 2,15.1 2,14 V 4 C 2,2.9 2.9,2 4,2 H 14 C 15.1,2 16,2.9 16,4"

            AppIcon.FORK ->
                "M 6,8 V 16 M 6,16 C 6,11 18,13 18,8 M 3.5,5.5 a 2.5,2.5 0 1,0 5,0 a 2.5,2.5 0 1,0 -5,0 M 15.5,5.5 a 2.5,2.5 0 1,0 5,0 a 2.5,2.5 0 1,0 -5,0 M 3.5,18.5 a 2.5,2.5 0 1,0 5,0 a 2.5,2.5 0 1,0 -5,0"

            AppIcon.EDIT ->
                "M 17,3 A 2.85,2.85 0 1,1 21,7 L 7.5,20.5 L 2,22 L 3.5,16.5 Z M 15,5 L 19,9"

            AppIcon.FOLDER_INPUT ->
                "M 2,9 V 5 A 2,2 0 0,1 4,3 H 7.9 A 2,2 0 0,1 9.6,3.9 L 10.4,5.1 A 2,2 0 0,0 12.1,6 H 20 A 2,2 0 0,1 22,8 V 18 A 2,2 0 0,1 20,20 H 4 A 2,2 0 0,1 2,18 V 15 M 2,12 H 13 M 10,9 L 13,12 L 10,15"

            AppIcon.FOLDER_OUTPUT ->
                "M 2,9 V 5 A 2,2 0 0,1 4,3 H 7.9 A 2,2 0 0,1 9.6,3.9 L 10.4,5.1 A 2,2 0 0,0 12.1,6 H 20 A 2,2 0 0,1 22,8 V 18 A 2,2 0 0,1 20,20 H 4 A 2,2 0 0,1 2,18 V 15 M 13,12 H 2 M 5,9 L 2,12 L 5,15"

            AppIcon.ARCHIVE ->
                "M 3,4 H 21 V 8 H 3 Z M 5,8 V 19 A 2,2 0 0,0 7,21 H 17 A 2,2 0 0,0 19,19 V 8 M 10,12 H 14"

            AppIcon.LOCK ->
                "M 5,11 H 19 A 2,2 0 0,1 21,13 V 20 A 2,2 0 0,1 19,22 H 5 A 2,2 0 0,1 3,20 V 13 A 2,2 0 0,1 5,11 Z M 7,11 V 7 A 5,5 0 0,1 17,7 V 11"

            AppIcon.TRASH ->
                "M 3,6 H 21 M 19,6 V 20 A 2,2 0 0,1 17,22 H 7 A 2,2 0 0,1 5,20 V 6 M 8,6 V 4 A 2,2 0 0,1 10,2 H 14 A 2,2 0 0,1 16,4 V 6 M 10,11 V 17 M 14,11 V 17"

            AppIcon.SHARE ->
                "M 15,5 a 3,3 0 1,0 6,0 a 3,3 0 1,0 -6,0 M 3,12 a 3,3 0 1,0 6,0 a 3,3 0 1,0 -6,0 M 15,19 a 3,3 0 1,0 6,0 a 3,3 0 1,0 -6,0 M 8.59,13.51 L 15.42,17.49 M 15.41,6.51 L 8.59,10.49"

            AppIcon.REPLY ->
                "M 9,14 L 4,9 L 9,4 M 20,20 V 13 A 4,4 0 0,0 16,9 H 4"

            AppIcon.FORWARD ->
                "M 15,14 L 20,9 L 15,4 M 4,20 V 13 A 4,4 0 0,1 8,9 H 20"

            AppIcon.MULTI_SELECT ->
                "M 3,7 L 5,9 L 9,5 M 3,17 L 5,19 L 9,15 M 13,6 H 21 M 13,12 H 21 M 13,18 H 21"

            AppIcon.SELECT_TEXT ->
                "M 8,3 H 16 M 12,3 V 21 M 8,21 H 16 M 6,7 H 3 V 17 H 6 M 18,7 H 21 V 17 H 18"

            AppIcon.STOP ->
                "M 6,6 H 18 V 18 H 6 Z"

            AppIcon.ZAP ->
                "M 4,13.5 A 1,1 0 0,1 3.22,11.87 L 12.82,2.27 A 0.5,0.5 0 0,1 13.68,2.83 L 11.84,9.22 A 1,1 0 0,0 12.8,10.5 H 20 A 1,1 0 0,1 20.78,12.13 L 11.18,21.73 A 0.5,0.5 0 0,1 10.32,21.17 L 12.16,14.78 A 1,1 0 0,0 11.2,13.5 Z"

            AppIcon.CLOCK ->
                "M 3,12 a 9,9 0 1,0 18,0 a 9,9 0 1,0 -18,0 M 12,7 V 12 L 15.5,14"

            AppIcon.PLAY ->
                "M 6,4 L 20,12 L 6,20 Z"

            AppIcon.PAUSE ->
                "M 7,4 H 10 V 20 H 7 Z M 14,4 H 17 V 20 H 14 Z"

            AppIcon.SETTINGS ->
                "M 12.22,2 H 11.78 A 2,2 0 0,0 9.78,4 V 4.18 A 2,2 0 0,1 8.78,5.91 L 8.35,6.16 A 2,2 0 0,1 6.35,6.16 L 6.2,6.07 A 2,2 0 0,0 3.47,6.8 L 3.25,7.18 A 2,2 0 0,0 3.98,9.91 L 4.13,10 A 2,2 0 0,1 5.13,11.73 V 12.27 A 2,2 0 0,1 4.13,14 L 3.98,14.09 A 2,2 0 0,0 3.25,16.82 L 3.47,17.2 A 2,2 0 0,0 6.2,17.93 L 6.35,17.84 A 2,2 0 0,1 8.35,17.84 L 8.78,18.09 A 2,2 0 0,1 9.78,19.82 V 20 A 2,2 0 0,0 11.78,22 H 12.22 A 2,2 0 0,0 14.22,20 V 19.82 A 2,2 0 0,1 15.22,18.09 L 15.65,17.84 A 2,2 0 0,1 17.65,17.84 L 17.8,17.93 A 2,2 0 0,0 20.53,17.2 L 20.75,16.82 A 2,2 0 0,0 20.02,14.09 L 19.87,14 A 2,2 0 0,1 18.87,12.27 V 11.73 A 2,2 0 0,1 19.87,10 L 20.02,9.91 A 2,2 0 0,0 20.75,7.18 L 20.53,6.8 A 2,2 0 0,0 17.8,6.07 L 17.65,6.16 A 2,2 0 0,1 15.65,6.16 L 15.22,5.91 A 2,2 0 0,1 14.22,4.18 V 4 A 2,2 0 0,0 12.22,2 Z M 9,12 a 3,3 0 1,0 6,0 a 3,3 0 1,0 -6,0"

            AppIcon.USAGE ->
                "M 3,3 V 19 A 2,2 0 0,0 5,21 H 21 M 8,17 V 13 M 13,17 V 5 M 18,17 V 9"

            AppIcon.DEVICES ->
                "M 18,8 V 6 A 2,2 0 0,0 16,4 H 4 A 2,2 0 0,0 2,6 V 13 A 2,2 0 0,0 4,15 H 12 M 10,19 V 15 M 7,19 H 12 M 16,12 H 20 A 2,2 0 0,1 22,14 V 19 A 2,2 0 0,1 20,21 H 16 A 2,2 0 0,1 14,19 V 14 A 2,2 0 0,1 16,12 Z M 18,18 H 18.01"

            AppIcon.IMAGE ->
                "M 5,3 H 19 A 2,2 0 0,1 21,5 V 19 A 2,2 0 0,1 19,21 H 5 A 2,2 0 0,1 3,19 V 5 A 2,2 0 0,1 5,3 Z M 7,9 a 2,2 0 1,0 4,0 a 2,2 0 1,0 -4,0 M 21,15 L 17.914,11.914 A 2,2 0 0,0 15.086,11.914 L 6,21"

            AppIcon.FILE ->
                "M 15,2 H 6 A 2,2 0 0,0 4,4 V 20 A 2,2 0 0,0 6,22 H 18 A 2,2 0 0,0 20,20 V 7 Z M 14,2 V 6 A 2,2 0 0,0 16,8 H 20 M 10,9 H 8 M 16,13 H 8 M 16,17 H 8"

            AppIcon.VIDEO ->
                "M 16,13 L 21.223,16.482 A 0.5,0.5 0 0,0 22,16.066 V 7.87 A 0.5,0.5 0 0,0 21.248,7.438 L 16,10.5 M 4,6 H 14 A 2,2 0 0,1 16,8 V 16 A 2,2 0 0,1 14,18 H 4 A 2,2 0 0,1 2,16 V 8 A 2,2 0 0,1 4,6 Z"

            AppIcon.CAMERA ->
                "M 14.5,4 H 9.5 L 7,7 H 4 A 2,2 0 0,0 2,9 V 18 A 2,2 0 0,0 4,20 H 20 A 2,2 0 0,0 22,18 V 9 A 2,2 0 0,0 20,7 H 17 Z M 9,13 a 3,3 0 1,0 6,0 a 3,3 0 1,0 -6,0"

            AppIcon.PLAN ->
                "M 3,6.5 L 4.5,8 L 7.5,5 M 11,6 H 20 M 3,12.5 L 4.5,14 L 7.5,11 M 11,12 H 20 M 3,18.5 L 4.5,20 L 7.5,17 M 11,18 H 20"

            AppIcon.CLOSE ->
                "M 18,6 L 6,18 M 6,6 L 18,18"

            AppIcon.REFRESH ->
                "M 21,12 A 9,9 0 1,1 18.36,5.64 L 21,8 M 21,3 V 8 H 16"

            AppIcon.POINTER_HAND ->
                "M 22,14 A 8,8 0 0,1 6,14 M 18,11 V 6 A 2,2 0 0,0 14,6 M 14,10 V 4 A 2,2 0 0,0 10,4 V 10 M 10,9.5 V 4 A 2,2 0 0,0 6,4 V 14 M 18,11 A 2,2 0 1,1 22,11 V 14"

            AppIcon.CLIPBOARD_PASTE ->
                "M 9,2 H 15 A 1,1 0 0,1 16,3 V 5 A 1,1 0 0,1 15,6 H 9 A 1,1 0 0,1 8,5 V 3 A 1,1 0 0,1 9,2 Z M 16,4 H 18 A 2,2 0 0,1 20,6 V 20 A 2,2 0 0,1 18,22 H 6 A 2,2 0 0,1 4,20 V 6 A 2,2 0 0,1 6,4 H 8 M 9,12 H 15 M 9,16 H 13"

            AppIcon.KEYBOARD ->
                "M 4,6 H 20 A 2,2 0 0,1 22,8 V 16 A 2,2 0 0,1 20,18 H 4 A 2,2 0 0,1 2,16 V 8 A 2,2 0 0,1 4,6 Z M 6,10 H 6.01 M 10,10 H 10.01 M 14,10 H 14.01 M 18,10 H 18.01 M 8,14 H 16"

            AppIcon.USER ->
                "M 20,21 V 19 A 4,4 0 0,0 16,15 H 8 A 4,4 0 0,0 4,19 V 21 M 8,7 a 4,4 0 1,0 8,0 a 4,4 0 1,0 -8,0"

            AppIcon.SLIDERS ->
                "M 4,7 H 10 M 14,7 H 20 M 10,7 a 2,2 0 1,0 4,0 a 2,2 0 1,0 -4,0 M 4,17 H 12 M 16,17 H 20 M 12,17 a 2,2 0 1,0 4,0 a 2,2 0 1,0 -4,0"

            AppIcon.KEY ->
                "M 2.5,15.5 a 5,5 0 1,0 10,0 a 5,5 0 1,0 -10,0 M 11.04,11.96 L 20.5,2.5 M 15.5,7.5 L 18.2,10.2 M 18.2,4.8 L 20.9,7.5"

            AppIcon.SWITCH_HORIZONTAL ->
                "M 16,3 L 20,7 L 16,11 M 20,7 H 4 M 8,21 L 4,17 L 8,13 M 4,17 H 20"

            AppIcon.LOG_IN ->
                "M 15,3 H 19 A 2,2 0 0,1 21,5 V 19 A 2,2 0 0,1 19,21 H 15 M 10,17 L 15,12 L 10,7 M 15,12 H 3"
        }
    }
}

/**
 * Official SVG vector brand mark drawable for each product (Claude, ChatGPT, Antigravity, DeepSeek).
 */
class ProviderLogoDrawable(
    private val provider: String,
    private val monochromeColor: Int,
) : Drawable() {

    private val providerKey: String = when (provider) {
        "Claude", "ChatGPT", "Antigravity", "OpenCode", "DeepSeek", "Ollama", "Custom" -> provider
        else -> "Custom"
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val drawPath = Path()
    private val scaleMatrix = Matrix()
    private var preparedBoundsValid = false

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildForBounds(bounds)
    }

    private fun rebuildForBounds(b: Rect) {
        if (b.isEmpty) {
            preparedBoundsValid = false
            return
        }
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val rawPath = cachedPath(providerKey)
        val rb = cachedBounds(providerKey, rawPath)

        val inset = min(w, h) * 0.04f
        val availW = (w - inset * 2f).coerceAtLeast(1f)
        val availH = (h - inset * 2f).coerceAtLeast(1f)
        val bw = rb.width().coerceAtLeast(1f)
        val bh = rb.height().coerceAtLeast(1f)
        val scale = min(availW / bw, availH / bh)
        val dx = b.left + (w - bw * scale) * 0.5f - rb.left * scale
        val dy = b.top + (h - bh * scale) * 0.5f - rb.top * scale

        scaleMatrix.reset()
        scaleMatrix.setScale(scale, scale)
        scaleMatrix.postTranslate(dx, dy)
        drawPath.reset()
        rawPath.transform(scaleMatrix, drawPath)
        drawPath.fillType = if (providerKey == "OpenCode") Path.FillType.EVEN_ODD else Path.FillType.WINDING

        when (providerKey) {
            "Claude" -> {
                fillPaint.shader = null
                fillPaint.color = 0xFFD97757.toInt()
            }
            "ChatGPT", "OpenCode", "Ollama", "Custom" -> {
                fillPaint.shader = null
                fillPaint.color = monochromeColor
            }
            "Antigravity" -> {
                fillPaint.color = 0xFF4285F4.toInt()
                fillPaint.shader = LinearGradient(
                    b.left.toFloat(),
                    b.bottom.toFloat(),
                    b.right.toFloat(),
                    b.top.toFloat(),
                    intArrayOf(
                        0xFF34A853.toInt(),
                        0xFF4285F4.toInt(),
                        0xFFEA4335.toInt(),
                        0xFFFBBC05.toInt(),
                    ),
                    null,
                    Shader.TileMode.CLAMP,
                )
            }
            else -> {
                fillPaint.shader = null
                fillPaint.color = 0xFF4D6BFE.toInt()
            }
        }
        preparedBoundsValid = true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        if (!preparedBoundsValid) {
            rebuildForBounds(b)
        }
        canvas.drawPath(drawPath, fillPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val rawPathCache = HashMap<String, Path>(4)
        private val rawBoundsCache = HashMap<String, RectF>(4)

        private fun cachedPath(key: String): Path =
            rawPathCache.getOrPut(key) {
                PathParser.createPathFromPathData(svgPathFor(key))
            }

        private fun cachedBounds(key: String, path: Path): RectF =
            rawBoundsCache.getOrPut(key) {
                @Suppress("DEPRECATION")
                RectF().also { path.computeBounds(it, true) }
            }

        private fun svgPathFor(key: String): String = when (key) {
            "Claude" ->
                "m4.7144 15.9555 4.7174-2.6471.079-.2307-.079-.1275h-.2307l-.7893-.0486-2.6956-.0729-2.3375-.0971-2.2646-.1214-.5707-.1215-.5343-.7042.0546-.3522.4797-.3218.686.0608 1.5179.1032 2.2767.1578 1.6514.0972 2.4468.255h.3886l.0546-.1579-.1336-.0971-.1032-.0972L6.973 9.8356l-2.55-1.6879-1.3356-.9714-.7225-.4918-.3643-.4614-.1578-1.0078.6557-.7225.8803.0607.2246.0607.8925.686 1.9064 1.4754 2.4893 1.8336.3643.3035.1457-.1032.0182-.0728-.164-.2733-1.3539-2.4467-1.445-2.4893-.6435-1.032-.17-.6194c-.0607-.255-.1032-.4674-.1032-.7285L6.287.1335 6.6997 0l.9957.1336.419.3642.6192 1.4147 1.0018 2.2282 1.5543 3.0296.4553.8985.2429.8318.091.255h.1579v-.1457l.1275-1.706.2368-2.0947.2307-2.6957.0789-.7589.3764-.9107.7468-.4918.5828.2793.4797.686-.0668.4433-.2853 1.8517-.5586 2.9021-.3643 1.9429h.2125l.2429-.2429.9835-1.3053 1.6514-2.0643.7286-.8196.85-.9046.5464-.4311h1.0321l.759 1.1293-.34 1.1657-1.0625 1.3478-.8804 1.1414-1.2628 1.7-.7893 1.36.0729.1093.1882-.0183 2.8535-.607 1.5421-.2794 1.8396-.3157.8318.3886.091.3946-.3278.8075-1.967.4857-2.3072.4614-3.4364.8136-.0425.0304.0486.0607 1.5482.1457.6618.0364h1.621l3.0175.2247.7892.522.4736.6376-.079.4857-1.2142.6193-1.6393-.3886-3.825-.9107-1.3113-.3279h-.1822v.1093l1.0929 1.0686 2.0035 1.8092 2.5075 2.3314.1275.5768-.3218.4554-.34-.0486-2.2039-1.6575-.85-.7468-1.9246-1.621h-.1275v.17l.4432.6496 2.3436 3.5214.1214 1.0807-.17.3521-.6071.2125-.6679-.1214-1.3721-1.9246L14.38 17.959l-1.1414-1.9428-.1397.079-.674 7.2552-.3156.3703-.7286.2793-.6071-.4614-.3218-.7468.3218-1.4753.3886-1.9246.3157-1.53.2853-1.9004.17-.6314-.0121-.0425-.1397.0182-1.4328 1.9672-2.1796 2.9446-1.7243 1.8456-.4128.164-.7164-.3704.0667-.6618.4008-.5889 2.386-3.0357 1.4389-1.882.929-1.0868-.0062-.1579h-.0546l-6.3385 4.3813Z"

            "ChatGPT" ->
                "M22.2819 9.8211a5.9847 5.9847 0 0 0-.5157-4.9108 6.0462 6.0462 0 0 0-6.5098-2.9A6.0651 6.0651 0 0 0 4.9807 4.1818a5.9847 5.9847 0 0 0-3.9977 2.9 6.0462 6.0462 0 0 0 .7427 7.0966 5.98 5.98 0 0 0 .511 4.9107 6.051 6.051 0 0 0 6.5146 2.9001A5.9847 5.9847 0 0 0 13.2599 24a6.0557 6.0557 0 0 0 5.7718-4.2058 5.9894 5.9894 0 0 0 3.9977-2.9001 6.0557 6.0557 0 0 0-.7475-7.0729zm-9.022 12.6081a4.4755 4.4755 0 0 1-2.8764-1.0408l.1419-.0804 4.7783-2.7582a.7948.7948 0 0 0 .3927-.6813v-6.7369l2.02 1.1686a.071.071 0 0 1 .038.052v5.5826a4.504 4.504 0 0 1-4.4945 4.4944zm-9.6607-4.1254a4.4708 4.4708 0 0 1-.5346-3.0137l.142.0852 4.783 2.7582a.7712.7712 0 0 0 .7806 0l5.8428-3.3685v2.3324a.0804.0804 0 0 1-.0332.0615L9.74 19.9502a4.4992 4.4992 0 0 1-6.1408-1.6464zM2.3408 7.8956a4.485 4.485 0 0 1 2.3655-1.9728V11.6a.7664.7664 0 0 0 .3879.6765l5.8144 3.3543-2.0201 1.1685a.0757.0757 0 0 1-.071 0l-4.8303-2.7865A4.504 4.504 0 0 1 2.3408 7.872zm16.5963 3.8558L13.1038 8.364 15.1192 7.2a.0757.0757 0 0 1 .071 0l4.8303 2.7913a4.4944 4.4944 0 0 1-.6765 8.1042v-5.6772a.79.79 0 0 0-.407-.667zm2.0107-3.0231l-.142-.0852-4.7735-2.7818a.7759.7759 0 0 0-.7854 0L9.409 9.2297V6.8974a.0662.0662 0 0 1 .0284-.0615l4.8303-2.7866a4.4992 4.4992 0 0 1 6.6802 4.66zM8.3065 12.863l-2.02-1.1638a.0804.0804 0 0 1-.038-.0567V6.0742a4.4992 4.4992 0 0 1 7.3757-3.4537l-.142.0805L8.704 5.459a.7948.7948 0 0 0-.3927.6813zm1.0976-2.3654l2.602-1.4998 2.6069 1.4998v2.9994l-2.5974 1.4997-2.6067-1.4997Z"

            "Antigravity" ->
                "M14.0777 13.984C14.945 14.6345 16.2458 14.2008 15.0533 13.0084C11.476 9.53949 12.2349 0 7.79033 0C3.34579 0 4.10461 9.53949 0.527295 13.0084C-0.773543 14.3092 0.635692 14.6345 1.50293 13.984C4.86344 11.7076 4.64663 7.69664 7.79033 7.69664C10.934 7.69664 10.7172 11.7076 14.0777 13.984Z"

            "OpenCode" ->
                "M3 3h18v18H3V3zm3.5 3.5v11h11v-11h-11zm2.7 2.7h5.6v5.6H9.2V9.2z"

            "Ollama" ->
                "M12 2.2c-2.6 0-4.6 1.5-5.4 3.8C5.3 4.4 4.1 3.3 3.2 3.3c-1.1 0-1.6 1.4-1.3 3.2.2 1.2.8 2.4 1.6 3.3-.6 1.2-.9 2.5-.9 4 0 4.5 3.9 8 9.4 8s9.4-3.5 9.4-8c0-1.5-.3-2.8-.9-4 .8-.9 1.4-2.1 1.6-3.3.3-1.8-.2-3.2-1.3-3.2-.9 0-2.1 1.1-3.4 2.7-.8-2.3-2.8-3.8-5.4-3.8zm-3.1 9.5a1.3 1.3 0 1 1 0 2.6 1.3 1.3 0 0 1 0-2.6zm6.2 0a1.3 1.3 0 1 1 0 2.6 1.3 1.3 0 0 1 0-2.6zm-3.1 2.9c1.2 0 2.1.7 2.1 1.5s-.9 1.4-2.1 1.4-2.1-.6-2.1-1.4.9-1.5 2.1-1.5z"

            "Custom" ->
                "M12 2L4.5 6.3v11.4L12 22l7.5-4.3V6.3L12 2zm0 2.3l5.3 3.1v6.2L12 16.7l-5.3-3.1V7.4L12 4.3zm0 2.7L8.8 8.9v3.8L12 14.6l3.2-1.9V8.9L12 7z"

            else ->
                "M23.748 4.482c-.254-.124-.364.113-.512.234-.051.039-.094.09-.137.136-.372.397-.806.657-1.373.626-.829-.046-1.537.214-2.163.848-.133-.782-.575-1.248-1.247-1.548-.352-.156-.708-.311-.955-.65-.172-.241-.219-.51-.305-.774-.055-.16-.11-.323-.293-.35-.2-.031-.278.136-.356.276-.313.572-.434 1.202-.422 1.84.027 1.436.633 2.58 1.838 3.393.137.093.172.187.129.323-.082.28-.18.552-.266.833-.055.179-.137.217-.329.14a5.526 5.526 0 0 1-1.736-1.18c-.857-.828-1.631-1.742-2.597-2.458a11.365 11.365 0 0 0-.689-.471c-.985-.957.13-1.743.388-1.836.27-.098.093-.432-.779-.428-.872.004-1.67.295-2.687.684a3.055 3.055 0 0 1-.465.137 9.597 9.597 0 0 0-2.883-.102c-1.885.21-3.39 1.102-4.497 2.623C.082 8.606-.231 10.684.152 12.85c.403 2.284 1.569 4.175 3.36 5.653 1.858 1.533 3.997 2.284 6.438 2.14 1.482-.085 3.133-.284 4.994-1.86.47.234.962.327 1.78.397.63.059 1.236-.03 1.705-.128.735-.156.684-.837.419-.961-2.155-1.004-1.682-.595-2.113-.926 1.096-1.296 2.746-2.642 3.392-7.003.05-.347.007-.565 0-.845-.004-.17.035-.237.23-.256a4.173 4.173 0 0 0 1.545-.475c1.396-.763 1.96-2.015 2.093-3.517.02-.23-.004-.467-.247-.588zM11.581 18c-2.089-1.642-3.102-2.183-3.52-2.16-.392.024-.321.471-.235.763.09.288.207.486.371.739.114.167.192.416-.113.603-.673.416-1.842-.14-1.897-.167-1.361-.802-2.5-1.86-3.301-3.307-.774-1.393-1.224-2.887-1.298-4.482-.02-.386.093-.522.477-.592a4.696 4.696 0 0 1 1.529-.039c2.132.312 3.946 1.265 5.468 2.774.868.86 1.525 1.887 2.202 2.891.72 1.066 1.494 2.082 2.48 2.914.348.292.625.514.891.677-.802.09-2.14.11-3.054-.614zm1-6.44a.306.306 0 0 1 .415-.287.302.302 0 0 1 .2.288.306.306 0 0 1-.31.307.303.303 0 0 1-.304-.308zm3.11 1.596c-.2.081-.399.151-.59.16a1.245 1.245 0 0 1-.798-.254c-.274-.23-.47-.358-.552-.758a1.73 1.73 0 0 1 .016-.588c.07-.327-.008-.537-.239-.727-.187-.156-.426-.199-.688-.199a.559.559 0 0 1-.254-.078.253.253 0 0 1-.167-.373.252.252 0 0 1 .247-.145c.422.02.793.18 1.077.416.27.227.424.512.355.879-.043.23.031.39.215.543.164.137.36.196.567.195.27-.004.53-.086.778-.204a.255.255 0 0 1 .324.11.253.253 0 0 1-.09.336z"
        }
    }
}

/**
 * Vector OS brand logo drawable (Apple for macOS, Tux for Linux, Windows 4-pane).
 */
class HostOsLogoDrawable(
    private val osKind: HostOsKind,
    tintColor: Int,
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = tintColor
    }

    private val drawPath = Path()
    private val scaleMatrix = Matrix()
    private var preparedBoundsValid = false

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildForBounds(bounds)
    }

    private fun rebuildForBounds(b: Rect) {
        if (b.isEmpty) {
            preparedBoundsValid = false
            return
        }
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val rawPath = cachedPath(osKind)
        val rb = cachedBounds(osKind, rawPath)

        val inset = min(w, h) * 0.05f
        val availW = (w - inset * 2f).coerceAtLeast(1f)
        val availH = (h - inset * 2f).coerceAtLeast(1f)
        val bw = rb.width().coerceAtLeast(1f)
        val bh = rb.height().coerceAtLeast(1f)
        val scale = min(availW / bw, availH / bh)
        val dx = b.left + (w - bw * scale) * 0.5f - rb.left * scale
        val dy = b.top + (h - bh * scale) * 0.5f - rb.top * scale

        scaleMatrix.reset()
        scaleMatrix.setScale(scale, scale)
        scaleMatrix.postTranslate(dx, dy)
        drawPath.reset()
        drawPath.fillType = rawPath.fillType
        rawPath.transform(scaleMatrix, drawPath)
        preparedBoundsValid = true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        if (!preparedBoundsValid) {
            rebuildForBounds(b)
        }
        canvas.drawPath(drawPath, fillPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val rawPathCache = EnumMap<HostOsKind, Path>(HostOsKind::class.java)
        private val rawBoundsCache = EnumMap<HostOsKind, RectF>(HostOsKind::class.java)

        private fun cachedPath(osKind: HostOsKind): Path =
            rawPathCache.getOrPut(osKind) {
                when (osKind) {
                    HostOsKind.MACOS -> PathParser.createPathFromPathData(
                        "M18.71 19.5c-.83 1.24-1.71 2.45-3.05 2.47-1.34.03-1.77-.79-3.29-.79-1.53 0-2 .77-3.27.82-1.31.05-2.3-1.32-3.14-2.53C4.25 17 2.94 12.45 4.7 9.39c.87-1.52 2.43-2.48 4.12-2.51 1.28-.02 2.5.87 3.29.87.78 0 2.26-1.07 3.81-.91.65.03 2.47.26 3.64 1.98-.09.06-2.17 1.28-2.15 3.81.03 3.02 2.65 4.03 2.68 4.04-.03.07-.42 1.44-1.38 2.83M13 3.5c.73-.83 1.94-1.46 2.94-1.5.13 1.17-.34 2.35-1.04 3.19-.69.85-1.83 1.51-2.95 1.42-.15-1.15.41-2.35 1.05-3.11z",
                    ).apply { fillType = Path.FillType.WINDING }
                    HostOsKind.LINUX -> buildLinuxTuxPath()
                    HostOsKind.WINDOWS -> PathParser.createPathFromPathData(
                        "M 2.5,2.5 H 11.2 V 11.2 H 2.5 Z M 12.8,2.5 H 21.5 V 11.2 H 12.8 Z M 2.5,12.8 H 11.2 V 21.5 H 2.5 Z M 12.8,12.8 H 21.5 V 21.5 H 12.8 Z",
                    ).apply { fillType = Path.FillType.WINDING }
                }
            }

        private fun cachedBounds(osKind: HostOsKind, path: Path): RectF =
            rawBoundsCache.getOrPut(osKind) {
                @Suppress("DEPRECATION")
                RectF().also { path.computeBounds(it, true) }
            }

        private fun buildLinuxTuxPath(): Path = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            moveTo(12.0f, 1.8f)
            cubicTo(8.9f, 1.8f, 7.6f, 4.1f, 7.8f, 7.0f)
            cubicTo(6.5f, 9.2f, 4.3f, 12.8f, 4.0f, 15.6f)
            cubicTo(3.8f, 16.9f, 4.7f, 17.5f, 5.7f, 16.7f)
            cubicTo(6.4f, 16.1f, 7.0f, 14.9f, 7.4f, 14.1f)
            cubicTo(7.4f, 16.3f, 7.6f, 18.0f, 7.0f, 19.3f)
            cubicTo(5.7f, 19.7f, 4.9f, 20.6f, 5.2f, 21.5f)
            cubicTo(5.5f, 22.3f, 8.2f, 22.3f, 9.9f, 21.5f)
            cubicTo(10.8f, 21.2f, 13.2f, 21.2f, 14.1f, 21.5f)
            cubicTo(15.8f, 22.3f, 18.5f, 22.3f, 18.8f, 21.5f)
            cubicTo(19.1f, 20.6f, 18.3f, 19.7f, 17.0f, 19.3f)
            cubicTo(16.4f, 18.0f, 16.6f, 16.3f, 16.6f, 14.1f)
            cubicTo(17.0f, 14.9f, 17.6f, 16.1f, 18.3f, 16.7f)
            cubicTo(19.3f, 17.5f, 20.2f, 16.9f, 20.0f, 15.6f)
            cubicTo(19.7f, 12.8f, 17.5f, 9.2f, 16.2f, 7.0f)
            cubicTo(16.4f, 4.1f, 15.1f, 1.8f, 12.0f, 1.8f)
            close()

            addOval(RectF(8.3f, 10.7f, 15.7f, 19.2f), Path.Direction.CW)

            addOval(RectF(9.0f, 4.5f, 11.6f, 7.3f), Path.Direction.CW)
            addOval(RectF(12.4f, 4.5f, 15.0f, 7.3f), Path.Direction.CW)
            addCircle(10.6f, 6.0f, 0.58f, Path.Direction.CW)
            addCircle(13.4f, 6.0f, 0.58f, Path.Direction.CW)

            moveTo(9.7f, 8.2f)
            quadTo(12.0f, 7.1f, 14.3f, 8.2f)
            quadTo(12.0f, 9.9f, 9.7f, 8.2f)
            close()
        }
    }
}

/**
 * ChatGPT / Paseo style compact status indicator:
 * phase-synchronized spinning ring for RUNNING, crisp dot for COMPLETED_DOT / NEEDS_INPUT / FAILED.
 */
class ActivityStatusView(context: Context) : View(context) {

    private var currentState: ActivityIndicatorState = ActivityIndicatorState.NONE
    private var accentColor: Int = AppTheme.Light.accent
    private var warningColor: Int = AppTheme.Light.warning
    private var dangerColor: Int = AppTheme.Light.danger
    private var mutedColor: Int = AppTheme.Light.textMuted
    private var haloColor: Int = AppTheme.Light.bgSurface
    private var showMutedWhenIdle: Boolean = false
    private var showHaloBorder: Boolean = false

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val oval = RectF()

    fun bind(
        state: ActivityIndicatorState,
        palette: ThemePalette,
        showMutedWhenIdle: Boolean = false,
        showHaloBorder: Boolean = false,
        haloColor: Int = palette.bgSurface,
    ) {
        this.currentState = state
        this.accentColor = palette.accent
        this.warningColor = palette.warning
        this.dangerColor = palette.danger
        this.mutedColor = palette.textMuted
        this.showMutedWhenIdle = showMutedWhenIdle
        this.showHaloBorder = showHaloBorder
        this.haloColor = haloColor
        val visible = state != ActivityIndicatorState.NONE || showMutedWhenIdle
        visibility = if (visible) VISIBLE else GONE
        if (visible) {
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (currentState == ActivityIndicatorState.RUNNING && isShown) {
            invalidate()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isShown && currentState == ActivityIndicatorState.RUNNING) {
            invalidate()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown && currentState == ActivityIndicatorState.RUNNING) {
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val cx = width * 0.5f
        val cy = height * 0.5f
        val outerR = min(width, height) * 0.5f
        if (outerR <= 0f) return

        val haloInset = if (showHaloBorder) dpF(1.25f) else 0f
        val r = (outerR - haloInset).coerceAtLeast(1f)

        when (currentState) {
            ActivityIndicatorState.RUNNING -> {
                if (showHaloBorder) {
                    fillPaint.color = haloColor
                    canvas.drawCircle(cx, cy, outerR, fillPaint)
                }
                val stroke = (r * 0.38f).coerceIn(dpF(1.45f), dpF(2.1f))
                ringPaint.strokeWidth = stroke
                val arcRadius = (r - stroke * 0.5f).coerceAtLeast(1f)
                oval.set(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius)

                ringPaint.color = ColorUtils.setAlphaComponent(accentColor, 58)
                canvas.drawArc(oval, 0f, 360f, false, ringPaint)

                val phase = (SystemClock.uptimeMillis() % 1100L) / 1100f
                ringPaint.color = accentColor
                canvas.drawArc(oval, phase * 360f - 90f, 250f, false, ringPaint)

                if (isAttachedToWindow && isShown) {
                    postInvalidateOnAnimation()
                }
            }
            ActivityIndicatorState.COMPLETED_DOT -> {
                val dotR = r * 0.62f
                if (showHaloBorder) {
                    fillPaint.color = haloColor
                    canvas.drawCircle(cx, cy, (dotR + dpF(1.1f)).coerceAtMost(outerR), fillPaint)
                }
                fillPaint.color = accentColor
                canvas.drawCircle(cx, cy, dotR, fillPaint)
            }
            ActivityIndicatorState.NEEDS_INPUT -> {
                val dotR = r * 0.64f
                if (showHaloBorder) {
                    fillPaint.color = haloColor
                    canvas.drawCircle(cx, cy, (dotR + dpF(1.1f)).coerceAtMost(outerR), fillPaint)
                }
                fillPaint.color = warningColor
                canvas.drawCircle(cx, cy, dotR, fillPaint)
            }
            ActivityIndicatorState.FAILED -> {
                val dotR = r * 0.64f
                if (showHaloBorder) {
                    fillPaint.color = haloColor
                    canvas.drawCircle(cx, cy, (dotR + dpF(1.1f)).coerceAtMost(outerR), fillPaint)
                }
                fillPaint.color = dangerColor
                canvas.drawCircle(cx, cy, dotR, fillPaint)
            }
            ActivityIndicatorState.NONE -> {
                if (showMutedWhenIdle) {
                    fillPaint.color = mutedColor
                    canvas.drawCircle(cx, cy, r * 0.54f, fillPaint)
                }
            }
        }
    }
}

enum class ReasoningVisualState {
    STREAMING,
    COMPLETED,
    WARNING,
    ERROR,
}

/**
 * Quiet-Luxury breathing ink indicator for reasoning & tool traces:
 * - STREAMING: single calm monochrome breathing dot with whisper-soft ambient halo (zero spinning radar).
 * - COMPLETED: understated hairline check in muted ink without bouncy overshoot.
 * - WARNING / ERROR: calm semantic dot.
 */
class ReasoningOrbitalView(context: Context) : View(context) {

    private var state: ReasoningVisualState = ReasoningVisualState.STREAMING
    private var accentColor: Int = AppTheme.Light.accent
    private var warningColor: Int = AppTheme.Light.warning
    private var dangerColor: Int = AppTheme.Light.danger
    private var mutedColor: Int = AppTheme.Light.textMuted

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val checkPath = Path()

    init {
        DisplayRefreshRateHelper.applyHighFrameRate(this)
    }

    fun bind(state: ReasoningVisualState, palette: ThemePalette) {
        val changed = this.state != state ||
            this.accentColor != palette.accent ||
            this.warningColor != palette.warning ||
            this.dangerColor != palette.danger ||
            this.mutedColor != palette.textMuted
        this.state = state
        this.accentColor = palette.accent
        this.warningColor = palette.warning
        this.dangerColor = palette.danger
        this.mutedColor = palette.textMuted
        if (changed) {
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (state == ReasoningVisualState.STREAMING && isShown) {
            invalidate()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isShown && state == ReasoningVisualState.STREAMING) {
            invalidate()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown && state == ReasoningVisualState.STREAMING) {
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r = min(width, height) * 0.5f
        if (r <= 0f) return

        val animEnabled = ValueAnimator.areAnimatorsEnabled()
        val nowMs = SystemClock.uptimeMillis()

        when (state) {
            ReasoningVisualState.STREAMING -> {
                // Slow, serene 2.4s cosine breath — calm and completely non-glaring.
                val phase = if (animEnabled) (nowMs % 2400L) / 2400f else 0.5f
                val breath = 0.5f - 0.5f * cos(phase * 2f * PI.toFloat())

                val haloR = r * (0.72f + 0.24f * breath)
                fillPaint.color = ColorUtils.setAlphaComponent(accentColor, (12 + 22 * breath).roundToInt())
                canvas.drawCircle(cx, cy, haloR, fillPaint)

                val coreR = r * (0.38f + 0.09f * breath)
                fillPaint.color = ColorUtils.setAlphaComponent(accentColor, (115 + 115 * breath).roundToInt())
                canvas.drawCircle(cx, cy, coreR, fillPaint)

                if (animEnabled && isAttachedToWindow && isShown) {
                    postInvalidateOnAnimation()
                }
            }
            ReasoningVisualState.COMPLETED -> {
                val bgR = r * 0.82f
                fillPaint.color = ColorUtils.setAlphaComponent(mutedColor, 26)
                canvas.drawCircle(cx, cy, bgR, fillPaint)

                checkPaint.color = ColorUtils.setAlphaComponent(mutedColor, 210)
                checkPaint.strokeWidth = (r * 0.21f).coerceIn(dpF(1.15f), dpF(1.55f))
                checkPath.reset()
                checkPath.moveTo(cx - bgR * 0.35f, cy + bgR * 0.03f)
                checkPath.lineTo(cx - bgR * 0.08f, cy + bgR * 0.29f)
                checkPath.lineTo(cx + bgR * 0.38f, cy - bgR * 0.23f)
                canvas.drawPath(checkPath, checkPaint)
            }
            ReasoningVisualState.WARNING -> {
                fillPaint.color = ColorUtils.setAlphaComponent(warningColor, 32)
                canvas.drawCircle(cx, cy, r * 0.80f, fillPaint)
                fillPaint.color = warningColor
                canvas.drawCircle(cx, cy, r * 0.36f, fillPaint)
            }
            ReasoningVisualState.ERROR -> {
                fillPaint.color = ColorUtils.setAlphaComponent(dangerColor, 34)
                canvas.drawCircle(cx, cy, r * 0.80f, fillPaint)
                fillPaint.color = dangerColor
                canvas.drawCircle(cx, cy, r * 0.36f, fillPaint)
            }
        }
    }
}

/**
 * Single-line TextView with a whisper-soft, low-contrast monochrome silk sheen while streaming.
 * Avoids harsh white glare sweeps; cleanly disables shader when idle.
 */
open class ShimmerTextView(context: Context) : AppCompatTextView(context) {

    private var shimmerEnabled = false
    private var baseTextColor: Int = 0xFF5D5D5D.toInt()
    private var highlightTextColor: Int = 0xFF1F1F1F.toInt()
    private var shimmerShader: LinearGradient? = null
    private val shimmerMatrix = Matrix()
    private var lastShaderSpan: Float = 0f

    init {
        DisplayRefreshRateHelper.applyHighFrameRate(this)
    }

    fun setShimmerState(enabled: Boolean, baseColor: Int, highlightColor: Int) {
        val changed = shimmerEnabled != enabled ||
            baseTextColor != baseColor ||
            highlightTextColor != highlightColor
        if (!changed) return
        shimmerEnabled = enabled
        baseTextColor = baseColor
        highlightTextColor = highlightColor
        setTextColor(baseColor)
        if (!enabled) {
            shimmerShader = null
            paint.shader = null
        } else {
            rebuildShader()
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (shimmerEnabled) {
            rebuildShader()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isShown && shimmerEnabled) {
            invalidate()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown && shimmerEnabled) {
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        paint.shader = null
    }

    private fun rebuildShader() {
        val span = maxOf(width.toFloat(), dpF(160f)) * 0.85f
        lastShaderSpan = span
        val midSoft = ColorUtils.blendARGB(baseTextColor, highlightTextColor, 0.45f)
        shimmerShader = LinearGradient(
            0f,
            0f,
            span,
            0f,
            intArrayOf(baseTextColor, midSoft, highlightTextColor, midSoft, baseTextColor),
            floatArrayOf(0f, 0.28f, 0.5f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val animActive = shimmerEnabled &&
            width > 0 &&
            ValueAnimator.areAnimatorsEnabled() &&
            isAttachedToWindow &&
            isShown
        if (animActive) {
            val shader = shimmerShader ?: run {
                rebuildShader()
                shimmerShader
            }
            if (shader != null) {
                val periodMs = 2800L
                val phase = (SystemClock.uptimeMillis() % periodMs) / periodMs.toFloat()
                val travelStart = -lastShaderSpan
                val travelEnd = width.toFloat() + lastShaderSpan * 0.35f
                val tx = travelStart + (travelEnd - travelStart) * phase
                shimmerMatrix.setTranslate(tx, 0f)
                shader.setLocalMatrix(shimmerMatrix)
                paint.shader = shader
                super.onDraw(canvas)
                paint.shader = null
                postInvalidateOnAnimation()
                return
            }
        }
        if (paint.shader != null) {
            paint.shader = null
        }
        super.onDraw(canvas)
    }
}

/**
 * Minimal Quiet-Luxury single breathing ink dot for inline streaming status rows (zero bouncing clutter).
 */
class StreamingWaveDotsView(context: Context) : View(context) {

    private var active = false
    private var dotColor: Int = AppTheme.Light.accent
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    init {
        DisplayRefreshRateHelper.applyHighFrameRate(this)
    }

    fun bind(color: Int, isActive: Boolean) {
        val changed = dotColor != color || active != isActive
        dotColor = color
        active = isActive
        if (changed) {
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active && isShown) {
            invalidate()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isShown && active) {
            invalidate()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown && active) {
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val animEnabled = active && ValueAnimator.areAnimatorsEnabled()
        val nowMs = SystemClock.uptimeMillis()
        val phase = if (animEnabled) (nowMs % 2400L) / 2400f else 0.5f
        val breath = 0.5f - 0.5f * cos(phase * 2f * PI.toFloat())

        val cx = width * 0.5f
        val cy = height * 0.5f
        val haloR = dpF(4.8f + 1.4f * breath)
        val coreR = dpF(2.5f + 0.5f * breath)

        dotPaint.color = ColorUtils.setAlphaComponent(dotColor, (12 + 22 * breath).roundToInt())
        canvas.drawCircle(cx, cy, haloR, dotPaint)

        dotPaint.color = ColorUtils.setAlphaComponent(dotColor, (110 + 115 * breath).roundToInt())
        canvas.drawCircle(cx, cy, coreR, dotPaint)

        if (animEnabled && isAttachedToWindow && isShown) {
            postInvalidateOnAnimation()
        }
    }
}

/**
 * Calm inline status row pairing a single breathing ink dot with a whisper-soft monochrome sheen label.
 */
class LiveStreamingStatusRow(context: Context) : LinearLayout(context) {

    private val dotsView = StreamingWaveDotsView(context)
    private val labelView = ShimmerTextView(context).apply {
        typeface = fontMedium
        includeFontPadding = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            isFallbackLineSpacing = true
        }
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            dotsView,
            LayoutParams(dp(12f), dp(12f)).apply {
                marginEnd = dp(8f)
            },
        )
        addView(
            labelView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
    }

    fun bind(text: String, palette: ThemePalette, active: Boolean, textSizeSp: Float = 13f) {
        if (labelView.text?.toString() != text) {
            labelView.text = text
        }
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
        val baseColor = ColorUtils.blendARGB(palette.textMuted, palette.textSecondary, 0.45f)
        val highlight = ColorUtils.blendARGB(palette.textSecondary, palette.textPrimary, 0.72f)
        dotsView.bind(palette.accent, active)
        labelView.setShimmerState(active, baseColor, highlight)
    }
}
