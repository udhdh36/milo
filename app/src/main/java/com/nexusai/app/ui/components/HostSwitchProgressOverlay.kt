package com.nexusai.app.ui.components

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HostOsLogoDrawable
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.HostSwitchPhase
import com.nexusai.app.state.HostSwitchProgress
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * 主机切换顶部悬浮进度条（Porcelain / Obsidian Quiet Luxury）。
 * 与 MiloToast 一致挂载于应用级 WindowManager，浮于抽屉、弹窗与设置页之上且不拦截触控。
 */
object HostSwitchProgressOverlay {
    private const val COLOR_DONE_EMERALD = 0xFF10B981.toInt()
    private val handler = Handler(Looper.getMainLooper())

    private var windowManagerRef: WeakReference<WindowManager>? = null
    private var rootRef: WeakReference<FrameLayout>? = null
    private var cardRef: WeakReference<LinearLayout>? = null
    private var osIconRef: WeakReference<ImageView>? = null
    private var labelRef: WeakReference<TextView>? = null
    private var percentRef: WeakReference<TextView>? = null
    private var statusIconRef: WeakReference<ImageView>? = null
    private var trackRef: WeakReference<SmoothSwitchTrackView>? = null
    private var activityRef: WeakReference<Activity>? = null

    private var lastState: HostSwitchProgress? = null
    private var lastSeq: Long = -1L
    private var lastDark: Boolean? = null
    private var lastEnglish: Boolean? = null

    fun update(context: Context, state: HostSwitchProgress) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { update(context, state) }
            return
        }
        val isDark = AppStore.palette.isDark
        val isEnglish = MiloL10n.isEnglish
        if (!state.active || state.phase == HostSwitchPhase.IDLE) {
            if (rootRef?.get() != null) {
                lastState = state
                animateOut()
            }
            return
        }
        if (lastState == state && lastDark == isDark && lastEnglish == isEnglish && rootRef?.get()?.isAttachedToWindow == true) {
            return
        }
        val activity = context.findActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) return

        val existingRoot = rootRef?.get()
        if (existingRoot == null || activityRef?.get() !== activity || !existingRoot.isAttachedToWindow || lastDark != isDark) {
            dismissImmediately()
            try {
                attach(activity, state)
            } catch (_: RuntimeException) {
                dismissImmediately()
                return
            }
        } else {
            existingRoot.animate().cancel()
            existingRoot.alpha = 1f
            existingRoot.translationY = 0f
            bindState(activity, state, isNewSwitch = (state.seq != lastSeq))
        }
        lastState = state
        lastSeq = state.seq
        lastDark = isDark
        lastEnglish = isEnglish
    }

    fun dismissImmediately() {
        trackRef?.get()?.stopAnimations()
        val root = rootRef?.get()
        val wm = windowManagerRef?.get()
        rootRef = null
        cardRef = null
        osIconRef = null
        labelRef = null
        percentRef = null
        statusIconRef = null
        trackRef = null
        windowManagerRef = null
        activityRef = null
        lastState = null
        lastSeq = -1L
        if (root != null && wm != null && root.isAttachedToWindow) {
            runCatching { wm.removeViewImmediate(root) }
        }
    }

    private fun attach(activity: Activity, state: HostSwitchProgress) {
        val p = AppStore.palette
        val ctx = activity
        val shadowPad = ctx.dp(14f)

        val root = FrameLayout(ctx).apply {
            setPadding(shadowPad, shadowPad / 2, shadowPad, shadowPad)
            clipChildren = false
            clipToPadding = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        val cardWidth = (ctx.resources.displayMetrics.widthPixels * 0.72f)
            .toInt()
            .coerceIn(ctx.dp(244f), ctx.dp(304f))

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(14f), ctx.dp(10f), ctx.dp(14f), ctx.dp(11f))
            background = roundedBg(p.bgSurface, ctx.dpF(16f), ctx.dp(0.8f).coerceAtLeast(1), p.border)
            applySoftShadow(this, 12f)
        }

        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val osIcon = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ctx.dp(16f), ctx.dp(16f)).apply {
                marginEnd = ctx.dp(9f)
            }
        }
        val label = TextView(ctx).apply {
            textSize = 13f
            typeface = fontMedium
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val percent = TextView(ctx).apply {
            textSize = 11.5f
            typeface = fontSemibold
            fontFeatureSettings = "tnum"
            setTextColor(p.textSecondary)
            gravity = Gravity.END
            minWidth = ctx.dp(30f)
        }
        val statusIcon = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ctx.dp(15f), ctx.dp(15f)).apply {
                marginStart = ctx.dp(6f)
            }
            visibility = View.GONE
        }

        topRow.addView(osIcon)
        topRow.addView(
            label,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = ctx.dp(8f)
            },
        )
        topRow.addView(percent)
        topRow.addView(statusIcon)
        card.addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val track = SmoothSwitchTrackView(ctx).apply {
            onDisplayProgressChanged = { pct ->
                if (percent.visibility == View.VISIBLE) {
                    percent.text = "${pct.coerceIn(0, 100)}%"
                }
            }
        }
        card.addView(
            track,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(4f)).apply {
                topMargin = ctx.dp(8f)
            },
        )

        root.addView(card, FrameLayout.LayoutParams(cardWidth, FrameLayout.LayoutParams.WRAP_CONTENT))

        val decor = activity.window?.decorView
        val topInset = decor?.let { ViewCompat.getRootWindowInsets(it) }
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            ?.top ?: ctx.dp(24f)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + ctx.dp(4f)
            windowAnimations = 0
            title = "MiloHostSwitchProgress"
        }

        val wm = activity.windowManager
        root.alpha = 0f
        root.translationY = -ctx.dpF(26f)
        wm.addView(root, lp)

        windowManagerRef = WeakReference(wm)
        rootRef = WeakReference(root)
        cardRef = WeakReference(card)
        osIconRef = WeakReference(osIcon)
        labelRef = WeakReference(label)
        percentRef = WeakReference(percent)
        statusIconRef = WeakReference(statusIcon)
        trackRef = WeakReference(track)
        activityRef = WeakReference(activity)

        bindState(activity, state, isNewSwitch = true)

        root.animate()
            .alpha(1f)
            .translationY(0f)
            .setInterpolator(OvershootInterpolator(0.85f))
            .setDuration(260L)
            .start()
    }

    private fun bindState(ctx: Context, state: HostSwitchProgress, isNewSwitch: Boolean) {
        val p = AppStore.palette
        val osIcon = osIconRef?.get() ?: return
        val label = labelRef?.get() ?: return
        val percent = percentRef?.get() ?: return
        val statusIcon = statusIconRef?.get() ?: return
        val track = trackRef?.get() ?: return

        val tint = when (state.phase) {
            HostSwitchPhase.DONE -> COLOR_DONE_EMERALD
            HostSwitchPhase.FAILED -> p.danger
            else -> p.textPrimary
        }
        osIcon.setImageDrawable(HostOsLogoDrawable(state.targetOsKind, tint))
        label.text = localizeSwitchDetail(state.detail, state.targetHostName)

        when (state.phase) {
            HostSwitchPhase.DONE -> {
                percent.visibility = View.GONE
                statusIcon.visibility = View.VISIBLE
                statusIcon.setImageDrawable(AppIconDrawable(AppIcon.CHECK, COLOR_DONE_EMERALD, ctx.dpF(2.2f)))
                track.applyPhase(
                    targetFraction = 1f,
                    creepCapFraction = 1f,
                    barColor = COLOR_DONE_EMERALD,
                    shimmer = false,
                    resetStart = isNewSwitch,
                    fastSweep = state.isInstantHotSwap,
                )
            }
            HostSwitchPhase.FAILED -> {
                percent.visibility = View.GONE
                statusIcon.visibility = View.VISIBLE
                statusIcon.setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.danger, ctx.dpF(2.1f)))
                track.applyPhase(
                    targetFraction = 1f,
                    creepCapFraction = 1f,
                    barColor = p.danger,
                    shimmer = false,
                    resetStart = isNewSwitch,
                    fastSweep = true,
                )
            }
            HostSwitchPhase.CONNECTING -> {
                statusIcon.visibility = View.GONE
                percent.visibility = View.VISIBLE
                val target = (state.progress / 100f).coerceIn(0.12f, 0.92f)
                percent.text = "${state.progress.coerceIn(1, 99)}%"
                track.applyPhase(
                    targetFraction = target,
                    creepCapFraction = 0.64f,
                    barColor = p.accent,
                    shimmer = true,
                    resetStart = isNewSwitch,
                    fastSweep = false,
                )
            }
            HostSwitchPhase.SYNCING -> {
                statusIcon.visibility = View.GONE
                percent.visibility = View.VISIBLE
                val target = (state.progress / 100f).coerceIn(0.35f, 0.94f)
                percent.text = "${state.progress.coerceIn(1, 99)}%"
                track.applyPhase(
                    targetFraction = target,
                    creepCapFraction = if (state.isInstantHotSwap) 0.92f else 0.93f,
                    barColor = p.accent,
                    shimmer = true,
                    resetStart = isNewSwitch,
                    fastSweep = state.isInstantHotSwap,
                )
            }
            HostSwitchPhase.IDLE -> Unit
        }
    }

    private fun localizeSwitchDetail(raw: String, targetHostName: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return L("正在切换至 $targetHostName…", "Switching to $targetHostName…")
        }
        if (!MiloL10n.isEnglish) return trimmed
        return when {
            trimmed.startsWith("正在同步 ") && trimmed.endsWith(" 工作区…") -> {
                val host = trimmed.removePrefix("正在同步 ").removeSuffix(" 工作区…")
                "Syncing $host workspace…"
            }
            trimmed.startsWith("正在切换至 ") -> {
                val host = trimmed.removePrefix("正在切换至 ").removeSuffix("…")
                "Switching to $host…"
            }
            trimmed.startsWith("已秒切至 ") -> "Switched to ${trimmed.removePrefix("已秒切至 ")}"
            trimmed.startsWith("已切换至 ") -> "Switched to ${trimmed.removePrefix("已切换至 ")}"
            trimmed.startsWith("正在连接 ") -> {
                val host = trimmed.removePrefix("正在连接 ").removeSuffix("…")
                "Connecting to $host…"
            }
            trimmed.startsWith("无法连接 ") -> "Cannot connect to ${trimmed.removePrefix("无法连接 ")}"
            trimmed.startsWith("连接 ") && trimmed.endsWith(" 超时") -> {
                val host = trimmed.removePrefix("连接 ").removeSuffix(" 超时")
                "Connection to $host timed out"
            }
            else -> MiloL10n.localize(trimmed)
        }
    }

    private fun animateOut() {
        val root = rootRef?.get() ?: return
        if (!root.isAttachedToWindow) {
            dismissImmediately()
            return
        }
        trackRef?.get()?.stopAnimations()
        root.animate()
            .alpha(0f)
            .translationY(-root.context.dpF(18f))
            .setInterpolator(DecelerateInterpolator())
            .setDuration(200L)
            .withEndAction {
                if (rootRef?.get() === root) dismissImmediately()
            }
            .start()
    }

    private fun Context.findActivity(): Activity? {
        var cur: Context? = this
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is Activity) return cur
            cur = (cur as? ContextWrapper)?.baseContext
            depth += 1
        }
        return null
    }

    private class SmoothSwitchTrackView(context: Context) : View(context) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val fillRect = RectF()

        private var displayFraction: Float = 0.08f
        private var shimmerFraction: Float = -0.35f
        private var shimmerEnabled: Boolean = false
        private var barColor: Int = AppStore.palette.accent

        private var progressAnimator: ValueAnimator? = null
        private var creepAnimator: ValueAnimator? = null
        private var shimmerAnimator: ValueAnimator? = null

        var onDisplayProgressChanged: ((Int) -> Unit)? = null

        fun applyPhase(
            targetFraction: Float,
            creepCapFraction: Float,
            barColor: Int,
            shimmer: Boolean,
            resetStart: Boolean,
            fastSweep: Boolean,
        ) {
            this.barColor = barColor
            this.shimmerEnabled = shimmer
            progressAnimator?.cancel()
            creepAnimator?.cancel()

            val start = if (resetStart) 0.08f else displayFraction.coerceAtLeast(0.08f)
            val clampedTarget = targetFraction.coerceIn(start, 1f)
            val durationMs = when {
                clampedTarget >= 0.999f -> if (fastSweep) 170L else 220L
                fastSweep -> 140L
                else -> 280L
            }

            progressAnimator = ValueAnimator.ofFloat(start, clampedTarget).apply {
                duration = durationMs
                interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener { anim ->
                    displayFraction = anim.animatedValue as Float
                    onDisplayProgressChanged?.invoke((displayFraction * 100f).roundToInt())
                    invalidate()
                }
                start()
            }

            if (shimmer && creepCapFraction > clampedTarget + 0.02f) {
                creepAnimator = ValueAnimator.ofFloat(clampedTarget, creepCapFraction).apply {
                    startDelay = durationMs
                    duration = if (fastSweep) 1800L else 3600L
                    interpolator = DecelerateInterpolator(2.2f)
                    addUpdateListener { anim ->
                        displayFraction = anim.animatedValue as Float
                        onDisplayProgressChanged?.invoke((displayFraction * 100f).roundToInt())
                        invalidate()
                    }
                    start()
                }
            }

            if (shimmer) {
                if (shimmerAnimator == null || shimmerAnimator?.isRunning != true) {
                    shimmerAnimator = ValueAnimator.ofFloat(-0.35f, 1.35f).apply {
                        duration = 950L
                        repeatCount = ValueAnimator.INFINITE
                        interpolator = LinearInterpolator()
                        addUpdateListener { anim ->
                            shimmerFraction = anim.animatedValue as Float
                            invalidate()
                        }
                        start()
                    }
                }
            } else {
                shimmerAnimator?.cancel()
                shimmerAnimator = null
            }
            invalidate()
        }

        fun stopAnimations() {
            progressAnimator?.cancel()
            creepAnimator?.cancel()
            shimmerAnimator?.cancel()
            progressAnimator = null
            creepAnimator = null
            shimmerAnimator = null
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            stopAnimations()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val radius = h / 2f
            val p = AppStore.palette

            trackPaint.color = ColorUtils.setAlphaComponent(p.textPrimary, if (p.isDark) 34 else 20)
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, radius, radius, trackPaint)

            val fillW = (w * displayFraction.coerceIn(0.06f, 1f)).coerceAtLeast(h)
            fillPaint.color = barColor
            fillRect.set(0f, 0f, fillW, h)
            canvas.drawRoundRect(fillRect, radius, radius, fillPaint)

            if (shimmerEnabled && fillW > h * 2f) {
                val bandW = (w * 0.28f).coerceAtLeast(h * 4f)
                val centerX = fillW * shimmerFraction
                val highlight = ColorUtils.setAlphaComponent(
                    if (p.isDark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(),
                    if (p.isDark) 90 else 135,
                )
                shimmerPaint.shader = LinearGradient(
                    centerX - bandW / 2f,
                    0f,
                    centerX + bandW / 2f,
                    0f,
                    intArrayOf(0x00000000, highlight, 0x00000000),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.save()
                canvas.clipRect(0f, 0f, fillW, h)
                canvas.drawRoundRect(fillRect, radius, radius, shimmerPaint)
                canvas.restore()
            }
        }
    }
}
