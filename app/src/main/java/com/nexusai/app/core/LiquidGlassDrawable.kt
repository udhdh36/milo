package com.nexusai.app.core

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Optical Apple-style Liquid Glass drawable with translucent refraction base,
 * top convex meniscus highlight, inner caustic glow, and diagonal specular rim.
 * Zero allocations occur in draw().
 */
class LiquidGlassDrawable(
    isDark: Boolean,
    private var cornerRadiusPx: Float,
    private val strokeWidthPx: Float,
) : Drawable() {

    var isDark: Boolean = isDark
        set(value) {
            if (field != value) {
                field = value
                rebuildShaders()
                invalidateSelf()
            }
        }

    fun updateCornerRadius(radiusPx: Float) {
        if (cornerRadiusPx != radiusPx) {
            cornerRadiusPx = radiusPx
            invalidateSelf()
        }
    }

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val meniscusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val innerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx * 0.85f
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }

    private val bodyRect = RectF()
    private val meniscusRect = RectF()
    private val innerRect = RectF()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildShaders()
    }

    private fun rebuildShaders() {
        val b = bounds
        if (b.isEmpty) return
        val left = b.left.toFloat()
        val top = b.top.toFloat()
        val right = b.right.toFloat()
        val bottom = b.bottom.toFloat()
        val h = b.height().toFloat()

        val hasLiveBackdropBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        if (isDark) {
            bodyPaint.shader = LinearGradient(
                left, top, left, bottom,
                if (hasLiveBackdropBlur) {
                    intArrayOf(0xDA252732.toInt(), 0xCC1C1E28.toInt(), 0xD621232E.toInt())
                } else {
                    intArrayOf(0xE2242630.toInt(), 0xD41B1D26.toInt(), 0xDD20222C.toInt())
                },
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
            meniscusPaint.shader = LinearGradient(
                left, top, left, top + h * 0.48f,
                0x20FFFFFF,
                0x00FFFFFF,
                Shader.TileMode.CLAMP,
            )
            innerGlowPaint.color = 0x14FFFFFF
            rimPaint.shader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(0x3CFFFFFF, 0x14FFFFFF, 0x2AFFFFFF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        } else {
            bodyPaint.shader = LinearGradient(
                left, top, left, bottom,
                if (hasLiveBackdropBlur) {
                    intArrayOf(0xEEFFFFFF.toInt(), 0xE3FCFCFE.toInt(), 0xEAF8F9FB.toInt())
                } else {
                    intArrayOf(0xF2FFFFFF.toInt(), 0xE8FCFCFE.toInt(), 0xEEF8F9FB.toInt())
                },
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
            meniscusPaint.shader = LinearGradient(
                left, top, left, top + h * 0.48f,
                0x60FFFFFF.toInt(),
                0x00FFFFFF,
                Shader.TileMode.CLAMP,
            )
            innerGlowPaint.color = 0x38FFFFFF
            rimPaint.shader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(0xDCFFFFFF.toInt(), 0x14000000, 0xB0FFFFFF.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return

        val halfStroke = strokeWidthPx * 0.5f
        bodyRect.set(
            b.left + halfStroke,
            b.top + halfStroke,
            b.right - halfStroke,
            b.bottom - halfStroke,
        )
        canvas.drawRoundRect(bodyRect, cornerRadiusPx, cornerRadiusPx, bodyPaint)

        // Upper meniscus gloss
        val menRadius = (cornerRadiusPx - strokeWidthPx).coerceAtLeast(0f)
        meniscusRect.set(
            b.left + strokeWidthPx,
            b.top + strokeWidthPx,
            b.right - strokeWidthPx,
            b.top + b.height() * 0.55f,
        )
        canvas.drawRoundRect(meniscusRect, menRadius, menRadius, meniscusPaint)

        // Inner caustic rim
        val innerInset = strokeWidthPx * 1.35f
        val innerRadius = (cornerRadiusPx - innerInset).coerceAtLeast(0f)
        innerRect.set(
            b.left + innerInset,
            b.top + innerInset,
            b.right - innerInset,
            b.bottom - innerInset,
        )
        canvas.drawRoundRect(innerRect, innerRadius, innerRadius, innerGlowPaint)

        // Outer diagonal specular glass border
        canvas.drawRoundRect(bodyRect, cornerRadiusPx, cornerRadiusPx, rimPaint)
    }

    override fun setAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(0, 255)
        bodyPaint.alpha = clamped
        meniscusPaint.alpha = clamped
        val baseGlowAlpha = if (isDark) 0x14 else 0x38
        innerGlowPaint.alpha = (baseGlowAlpha * clamped) / 255
        rimPaint.alpha = clamped
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bodyPaint.colorFilter = colorFilter
        meniscusPaint.colorFilter = colorFilter
        innerGlowPaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

fun View.applyLiquidGlass(
    isDark: Boolean,
    cornerRadiusPx: Float,
    elevationDp: Float = 6f,
) {
    val existing = background
    if (existing is LiquidGlassDrawable) {
        existing.isDark = isDark
        existing.updateCornerRadius(cornerRadiusPx)
    } else {
        background = LiquidGlassDrawable(
            isDark = isDark,
            cornerRadiusPx = cornerRadiusPx,
            strokeWidthPx = dpF(0.75f),
        )
    }
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
        }
    }
    clipToOutline = false
    applySoftShadow(this, elevationDp)
}

class LiquidGlassFrameLayout(context: Context) : FrameLayout(context) {
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().scaleX(0.93f).scaleY(0.93f).setDuration(85L).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}

class LiquidGlassLinearLayout(context: Context) : LinearLayout(context) {
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().scaleX(0.95f).scaleY(0.95f).setDuration(85L).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}
