package com.nexusai.app.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.ColorUtils.blendARGB
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.state.AppStore

/** A borderless, matte animal mascot with silky 40-action kinetic choreography. */
class BotAvatarDrawable(
    style: BotAvatarStyle,
    accentColor: Int,
    cornerRadiusPx: Float = 0f,
) : Drawable() {
    private var geometry: BotAvatarGeometry = BotAvatarZoo.geometryFor(style)
    private val lightPaints = AvatarPaints()
    private val darkPaints = AvatarPaints()
    private val compositePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val eyeOverlayPath = Path()
    private val motion = BotAvatarMotionController()

    private var lightComposite: Bitmap? = null
    private var darkComposite: Bitmap? = null
    private var artLeft = 0f
    private var artTop = 0f
    private var artScale = 0f

    var mood: BotAvatarMood
        get() = motion.mood
        set(value) {
            if (motion.mood == value) return
            motion.setMood(value)
            invalidateSelf()
        }

    val isAnimating: Boolean
        get() = motion.isActivelyAnimating

    val currentAction: BotAvatarAction
        get() = motion.currentAction

    val lastActiveAction: BotAvatarAction?
        get() = motion.lastActiveAction

    val lastActiveEye: BotAvatarEyeStyle?
        get() = motion.lastActiveEye

    /** Enables subtle header amplitude & eye stroke boost for compact 28dp–36dp avatars. */
    var compactReadabilityBoost: Boolean = false

    fun applyPhaseSeed(seedKey: String) {
        motion.applyPhaseSeed(seedKey)
    }

    fun setLiveExpression(actionKey: String?, eyeKey: String?) {
        val act = BotAvatarAction.fromWireKey(actionKey)
        val eye = BotAvatarEyeStyle.fromWireKey(eyeKey)
        if (motion.directAction == act && motion.directEye == eye) return
        motion.setLiveExpression(act, eye)
        invalidateSelf()
    }

    fun pulseSpeechPunctuation(ch: Char) {
        motion.pulseSpeechPunctuation(ch)
    }

    var animPhaseSec: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            if (motion.isActivelyAnimating) {
                motion.syncFromPhaseSec(value)
                invalidateSelf()
            }
        }

    fun stepFrame(dtSec: Float): Boolean {
        val stillActive = motion.step(dtSec.toDouble())
        invalidateSelf()
        return stillActive
    }

    fun playOneShot(
        action: BotAvatarAction,
        durationSec: Float = action.naturalCycleSec.toFloat(),
        eyeOverride: BotAvatarEyeStyle? = null,
    ) {
        motion.triggerOneShot(action, durationSec.toDouble(), eyeOverride)
        invalidateSelf()
    }

    fun playRandomFunAction(): BotAvatarAction {
        val chosen = motion.triggerRandomFunAction()
        invalidateSelf()
        return chosen
    }

    var style: BotAvatarStyle = style
        set(value) {
            if (field == value) return
            field = value
            geometry = BotAvatarZoo.geometryFor(value)
            refreshComposites()
            invalidateSelf()
        }

    var accentColor: Int = accentColor
        set(value) {
            if (field == value) return
            field = value
            rebuildAppearance()
            invalidateSelf()
        }

    /** Retained for callers that supply a corner radius. */
    var cornerRadiusPx: Float = cornerRadiusPx

    init {
        rebuildAppearance()
    }

    override fun onBoundsChange(bounds: Rect) {
        val side = minOf(bounds.width(), bounds.height()).coerceAtLeast(0)
        artLeft = bounds.exactCenterX() - side * 0.5f
        artTop = bounds.exactCenterY() - side * 0.5f
        artScale = side / 100f
        refreshComposites()
    }

    private fun rebuildAppearance() {
        val accent = ColorUtils.setAlphaComponent(accentColor, 255)
        val luminance = ColorUtils.calculateLuminance(accent)
        lightPaints.update(accent, luminance, isDark = false)
        darkPaints.update(accent, luminance, isDark = true)
        refreshComposites()
    }

    override fun draw(canvas: Canvas) {
        if (artScale <= 0f || compositePaint.alpha == 0) return
        val isDark = AppStore.isDarkMode
        if (!motion.isActivelyAnimating) {
            val composite = if (isDark) darkComposite else lightComposite
            if (composite != null) {
                canvas.drawBitmap(composite, null, bounds, compositePaint)
            } else {
                drawArtwork(canvas, if (isDark) darkPaints else lightPaints)
            }
            return
        }
        drawAnimatedArtwork(canvas, if (isDark) darkPaints else lightPaints, motion.currentPose)
    }

    private fun drawAnimatedArtwork(canvas: Canvas, paints: AvatarPaints, pose: BotAvatarPose) {
        val checkpoint = canvas.save()
        canvas.translate(artLeft, artTop)
        canvas.scale(artScale, artScale)

        // Subtle amplitude & eye contrast boost at compact header sizes (28dp-36dp)
        val amp = if (compactReadabilityBoost) 1.18f else 1.0f
        val strokeBoost = if (compactReadabilityBoost) 1.18f else 1.0f

        // Apply full Pixar-style 2D rig around natural lower-center pivot (50, 62)
        val pivotX = 50f
        val pivotY = 62f
        val bodyDx = (pose.bodyDx * amp).coerceIn(-10f, 10f)
        val bodyDy = (pose.bodyDy * amp).coerceIn(-10f, 10f)
        val bodyRot = (pose.bodyRotDeg * amp).coerceIn(-18f, 18f)
        canvas.translate(pivotX + bodyDx, pivotY + bodyDy)
        if (bodyRot != 0f) {
            canvas.rotate(bodyRot)
        }
        if (pose.bodySkewX != 0f) {
            canvas.skew(pose.bodySkewX, 0f)
        }
        canvas.scale(pose.bodyScaleX, pose.bodyScaleY)
        canvas.translate(-pivotX, -pivotY)

        // Borderless matte silhouette
        val g = geometry
        canvas.drawPath(g.bodyPath, paints.bodyPaint)

        // Eyes with independent parallax, per-eye scale/wink/tilt, and 10 crisp procedural vector styles
        val eyeDx = (pose.eyeDx * amp).coerceIn(-6.5f, 6.5f)
        val eyeDy = (pose.eyeDy * amp).coerceIn(-6.5f, 6.5f)
        val leftCx = g.leftEyeCx + eyeDx
        val rightCx = g.rightEyeCx + eyeDx
        val baseCy = g.eyeCy + eyeDy
        val leftCy = baseCy + pose.leftEyeDy
        val rightCy = baseCy + pose.rightEyeDy

        when (pose.eyeStyle) {
            BotAvatarEyeStyle.NORMAL -> {
                drawNormalEye(
                    canvas, g.leftEyePath, g.leftEyeCx, g.eyeCy,
                    eyeDx, eyeDy + pose.leftEyeDy,
                    pose.leftEyeScaleX, pose.leftEyeScaleY, pose.leftEyeRotDeg,
                    paints.eyesPaint,
                )
                drawNormalEye(
                    canvas, g.rightEyePath, g.rightEyeCx, g.eyeCy,
                    eyeDx, eyeDy + pose.rightEyeDy,
                    pose.rightEyeScaleX, pose.rightEyeScaleY, pose.rightEyeRotDeg,
                    paints.eyesPaint,
                )
            }
            BotAvatarEyeStyle.HAPPY_ARC -> {
                drawHappyArcEye(canvas, leftCx, leftCy, g.eyeWidth, g.eyeHeight, strokeBoost, paints.eyeStrokePaint)
                drawHappyArcEye(canvas, rightCx, rightCy, g.eyeWidth, g.eyeHeight, strokeBoost, paints.eyeStrokePaint)
            }
            BotAvatarEyeStyle.SPARKLE_STAR -> {
                val r = (g.eyeHeight * 0.46f * (if (compactReadabilityBoost) 1.08f else 1f)).coerceIn(5.6f, 9.4f)
                drawSparkleStarEye(canvas, leftCx, leftCy, r, paints.eyesPaint)
                drawSparkleStarEye(canvas, rightCx, rightCy, r, paints.eyesPaint)
            }
            BotAvatarEyeStyle.CHEVRON_SQUEEZE -> {
                drawChevronEye(canvas, leftCx, leftCy, g.eyeWidth, g.eyeHeight, pointsRight = true, strokeBoost, paints.eyeStrokePaint)
                drawChevronEye(canvas, rightCx, rightCy, g.eyeWidth, g.eyeHeight, pointsRight = false, strokeBoost, paints.eyeStrokePaint)
            }
            BotAvatarEyeStyle.SLEEPY_LINE -> {
                drawSleepyLineEye(canvas, leftCx, leftCy, g.eyeWidth, strokeBoost, paints.eyeStrokePaint)
                drawSleepyLineEye(canvas, rightCx, rightCy, g.eyeWidth, strokeBoost, paints.eyeStrokePaint)
            }
            BotAvatarEyeStyle.HEART_EYES -> {
                val size = (g.eyeHeight * 0.48f * (if (compactReadabilityBoost) 1.08f else 1f)).coerceIn(5.6f, 9.2f)
                drawHeartEye(canvas, leftCx, leftCy, size, paints.eyesPaint)
                drawHeartEye(canvas, rightCx, rightCy, size, paints.eyesPaint)
            }
            BotAvatarEyeStyle.WIDE_SURPRISE -> {
                val r = (g.eyeWidth * 0.72f * (if (compactReadabilityBoost) 1.08f else 1f)).coerceIn(4.8f, 7.6f)
                drawWideSurpriseEye(canvas, leftCx, leftCy, r, paints.eyesPaint, paints.bodyPaint)
                drawWideSurpriseEye(canvas, rightCx, rightCy, r, paints.eyesPaint, paints.bodyPaint)
            }
            BotAvatarEyeStyle.SKEPTIC_SLANT -> {
                drawSkepticSlantEye(canvas, leftCx, leftCy, g.eyeWidth, g.eyeHeight, isLeft = true, paints.eyesPaint)
                drawSkepticSlantEye(canvas, rightCx, rightCy, g.eyeWidth, g.eyeHeight, isLeft = false, paints.eyesPaint)
            }
            BotAvatarEyeStyle.DIZZY_RING -> {
                val r = (g.eyeWidth * 0.70f * (if (compactReadabilityBoost) 1.08f else 1f)).coerceIn(4.8f, 7.4f)
                drawDizzyRingEye(canvas, leftCx, leftCy, r, strokeBoost, paints.eyeStrokePaint, paints.eyesPaint)
                drawDizzyRingEye(canvas, rightCx, rightCy, r, strokeBoost, paints.eyeStrokePaint, paints.eyesPaint)
            }
            BotAvatarEyeStyle.GENTLE_COMFORT -> {
                drawGentleComfortEye(canvas, leftCx, leftCy, g.eyeWidth, g.eyeHeight, strokeBoost, paints.eyeStrokePaint)
                drawGentleComfortEye(canvas, rightCx, rightCy, g.eyeWidth, g.eyeHeight, strokeBoost, paints.eyeStrokePaint)
            }
        }

        canvas.restoreToCount(checkpoint)
    }

    private fun drawNormalEye(
        canvas: Canvas,
        eyePath: Path,
        originCx: Float,
        originCy: Float,
        dx: Float,
        dy: Float,
        scaleX: Float,
        scaleY: Float,
        rotDeg: Float,
        paint: Paint,
    ) {
        val sc = canvas.save()
        canvas.translate(originCx + dx, originCy + dy)
        if (rotDeg != 0f) canvas.rotate(rotDeg)
        canvas.scale(scaleX, scaleY)
        canvas.translate(-originCx, -originCy)
        canvas.drawPath(eyePath, paint)
        canvas.restoreToCount(sc)
    }

    private fun drawHappyArcEye(canvas: Canvas, cx: Float, cy: Float, eyeW: Float, eyeH: Float, strokeBoost: Float, strokePaint: Paint) {
        val rx = (eyeW * 0.74f).coerceIn(4.8f, 7.0f)
        val archH = (eyeH * 0.32f).coerceIn(4.4f, 6.4f)
        strokePaint.strokeWidth = ((eyeW * 0.40f).coerceIn(2.6f, 3.6f) * strokeBoost).coerceAtMost(4.4f)
        eyeOverlayPath.rewind()
        eyeOverlayPath.moveTo(cx - rx, cy + archH * 0.35f)
        eyeOverlayPath.quadTo(cx, cy - archH * 1.18f, cx + rx, cy + archH * 0.35f)
        canvas.drawPath(eyeOverlayPath, strokePaint)
    }

    private fun drawSparkleStarEye(canvas: Canvas, cx: Float, cy: Float, radius: Float, fillPaint: Paint) {
        val inner = radius * 0.34f
        eyeOverlayPath.rewind()
        eyeOverlayPath.moveTo(cx, cy - radius)
        eyeOverlayPath.quadTo(cx + inner * 0.55f, cy - inner * 0.55f, cx + radius, cy)
        eyeOverlayPath.quadTo(cx + inner * 0.55f, cy + inner * 0.55f, cx, cy + radius)
        eyeOverlayPath.quadTo(cx - inner * 0.55f, cy + inner * 0.55f, cx - radius, cy)
        eyeOverlayPath.quadTo(cx - inner * 0.55f, cy - inner * 0.55f, cx, cy - radius)
        eyeOverlayPath.close()
        canvas.drawPath(eyeOverlayPath, fillPaint)
    }

    private fun drawChevronEye(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        eyeW: Float,
        eyeH: Float,
        pointsRight: Boolean,
        strokeBoost: Float,
        strokePaint: Paint,
    ) {
        val dx = (eyeW * 0.58f).coerceIn(4.0f, 5.6f)
        val dy = (eyeH * 0.26f).coerceIn(3.8f, 5.4f)
        val dir = if (pointsRight) 1f else -1f
        strokePaint.strokeWidth = ((eyeW * 0.38f).coerceIn(2.5f, 3.5f) * strokeBoost).coerceAtMost(4.2f)
        eyeOverlayPath.rewind()
        eyeOverlayPath.moveTo(cx - dx * dir, cy - dy)
        eyeOverlayPath.lineTo(cx + dx * 0.85f * dir, cy)
        eyeOverlayPath.lineTo(cx - dx * dir, cy + dy)
        canvas.drawPath(eyeOverlayPath, strokePaint)
    }

    private fun drawSleepyLineEye(canvas: Canvas, cx: Float, cy: Float, eyeW: Float, strokeBoost: Float, strokePaint: Paint) {
        val rx = (eyeW * 0.70f).coerceIn(4.6f, 6.4f)
        strokePaint.strokeWidth = ((eyeW * 0.38f).coerceIn(2.5f, 3.4f) * strokeBoost).coerceAtMost(4.2f)
        eyeOverlayPath.rewind()
        eyeOverlayPath.moveTo(cx - rx, cy)
        eyeOverlayPath.quadTo(cx, cy + 2.4f, cx + rx, cy)
        canvas.drawPath(eyeOverlayPath, strokePaint)
    }

    private fun drawHeartEye(canvas: Canvas, cx: Float, cy: Float, s: Float, fillPaint: Paint) {
        eyeOverlayPath.rewind()
        val topY = cy - s * 0.34f
        val botY = cy + s * 0.92f
        eyeOverlayPath.moveTo(cx, botY)
        eyeOverlayPath.cubicTo(cx - s * 1.12f, cy + s * 0.20f, cx - s * 1.15f, topY - s * 0.65f, cx, topY + s * 0.10f)
        eyeOverlayPath.cubicTo(cx + s * 1.15f, topY - s * 0.65f, cx + s * 1.12f, cy + s * 0.20f, cx, botY)
        eyeOverlayPath.close()
        canvas.drawPath(eyeOverlayPath, fillPaint)
    }

    private fun drawWideSurpriseEye(canvas: Canvas, cx: Float, cy: Float, r: Float, fillPaint: Paint, pupilPaint: Paint) {
        canvas.drawCircle(cx, cy, r, fillPaint)
        canvas.drawCircle(cx + r * 0.16f, cy - r * 0.12f, r * 0.36f, pupilPaint)
    }

    private fun drawSkepticSlantEye(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        eyeW: Float,
        eyeH: Float,
        isLeft: Boolean,
        fillPaint: Paint,
    ) {
        val rx = (eyeW * 0.64f).coerceIn(4.2f, 6.2f)
        val ry = (eyeH * 0.34f).coerceIn(4.2f, 6.2f)
        val lidSlope = if (isLeft) 1.3f else -1.3f
        eyeOverlayPath.rewind()
        eyeOverlayPath.moveTo(cx - rx, cy - ry * 0.20f - lidSlope)
        eyeOverlayPath.lineTo(cx + rx, cy - ry * 0.20f + lidSlope)
        eyeOverlayPath.cubicTo(cx + rx, cy + ry * 1.15f, cx - rx, cy + ry * 1.15f, cx - rx, cy - ry * 0.20f - lidSlope)
        eyeOverlayPath.close()
        canvas.drawPath(eyeOverlayPath, fillPaint)
    }

    private fun drawDizzyRingEye(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        strokeBoost: Float,
        strokePaint: Paint,
        fillPaint: Paint,
    ) {
        strokePaint.strokeWidth = (2.2f * strokeBoost).coerceAtMost(3.0f)
        canvas.drawCircle(cx, cy, r, strokePaint)
        canvas.drawCircle(cx, cy, r * 0.34f, fillPaint)
    }

    private fun drawGentleComfortEye(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        eyeW: Float,
        eyeH: Float,
        strokeBoost: Float,
        strokePaint: Paint,
    ) {
        val rx = (eyeW * 0.72f).coerceIn(4.6f, 6.8f)
        val sag = (eyeH * 0.28f).coerceIn(4.0f, 5.8f)
        strokePaint.strokeWidth = ((eyeW * 0.38f).coerceIn(2.5f, 3.5f) * strokeBoost).coerceAtMost(4.2f)
        eyeOverlayPath.rewind()
        eyeOverlayPath.moveTo(cx - rx, cy - sag * 0.28f)
        eyeOverlayPath.quadTo(cx, cy + sag * 1.05f, cx + rx, cy - sag * 0.28f)
        canvas.drawPath(eyeOverlayPath, strokePaint)
    }

    private fun drawArtwork(canvas: Canvas, paints: AvatarPaints) {
        val g = geometry
        val checkpoint = canvas.save()
        canvas.translate(artLeft, artTop)
        canvas.scale(artScale, artScale)
        canvas.drawPath(g.bodyPath, paints.bodyPaint)
        canvas.drawPath(g.eyesPath, paints.eyesPaint)
        canvas.restoreToCount(checkpoint)
    }

    private fun refreshComposites(contentChanged: Boolean = true) {
        val alpha = compositePaint.alpha
        if (artScale <= 0f || alpha == 0 || (alpha == 255 && compositePaint.colorFilter == null)) {
            lightComposite = null
            darkComposite = null
            return
        }
        if (!contentChanged && lightComposite != null && darkComposite != null) return

        // Prepare both themes outside draw so the completed artwork can receive one alpha or filter.
        lightComposite = renderComposite(lightComposite, lightPaints)
        darkComposite = renderComposite(darkComposite, darkPaints)
    }

    private fun renderComposite(previous: Bitmap?, paints: AvatarPaints): Bitmap {
        val frame = bounds
        val width = frame.width()
        val height = frame.height()
        val bitmap = if (previous?.width == width && previous.height == height) {
            previous.apply { eraseColor(Color.TRANSPARENT) }
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
        val canvas = Canvas(bitmap)
        canvas.translate(-frame.left.toFloat(), -frame.top.toFloat())
        drawArtwork(canvas, paints)
        return bitmap
    }

    override fun setAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(0, 255)
        if (compositePaint.alpha == clamped) return
        compositePaint.alpha = clamped
        refreshComposites(contentChanged = false)
        invalidateSelf()
    }

    override fun getAlpha(): Int = compositePaint.alpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        if (compositePaint.colorFilter === colorFilter) return
        compositePaint.colorFilter = colorFilter
        refreshComposites(contentChanged = false)
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private class AvatarPaints {
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val eyesPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val eyeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        fun update(accent: Int, luminance: Double, isDark: Boolean) {
            val usePorcelain = isDark && luminance < 0.08
            val base = when {
                usePorcelain -> 0xFFF2F4F8.toInt()
                isDark && luminance < 0.16 -> blendARGB(accent, Color.WHITE, 0.20f)
                !isDark && luminance > 0.72 -> blendARGB(accent, 0xFF1E293B.toInt(), 0.22f)
                else -> accent
            }
            val highlight = blendARGB(base, Color.WHITE, 0.16f)
            val shade = blendARGB(base, 0xFF090B14.toInt(), 0.18f)
            bodyPaint.shader = RadialGradient(
                36f, 28f, 64f,
                intArrayOf(highlight, base, shade),
                floatArrayOf(0f, 0.62f, 1f),
                Shader.TileMode.CLAMP,
            )
            val eyeColor = if (usePorcelain) 0xFF15171E.toInt() else Color.WHITE
            eyesPaint.color = eyeColor
            eyeStrokePaint.color = eyeColor
        }
    }
}
