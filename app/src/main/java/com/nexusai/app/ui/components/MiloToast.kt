package com.nexusai.app.ui.components

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.DisplayRefreshRateHelper
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.state.AppStore
import java.lang.ref.WeakReference

/**
 * Milo 统一提示与可点击前台消息横幅：
 * - 普通提示：顶部滑入的单色胶囊，不抢焦点、不拦截触摸。
 * - 消息通知横幅：带发送者头像与名称，支持点击直接进入对应对话界面。
 */
object MiloToast {
    private const val VISIBLE_MS = 1800L
    private const val BANNER_VISIBLE_MS = 3800L
    private const val EXIT_ANIM_MS = MiloMotion.QUICK_MS
    private const val EXIT_FALLBACK_MS = 240L
    private val handler = Handler(Looper.getMainLooper())

    private val liveWindowManagers = LinkedHashMap<FrameLayout, WindowManager>()
    private var activeRoot: FrameLayout? = null
    private var labelRef: WeakReference<TextView>? = null
    private var activityRef: WeakReference<Activity>? = null
    private var lastDark: Boolean? = null
    private var activeIsBanner: Boolean = false
    private var isAnimatingOut: Boolean = false
    private val currentLabel: TextView? get() = labelRef?.get()
    private val currentActivity: Activity? get() = activityRef?.get()
    private var toastGen = 0L
    private val hideRunnable = Runnable { animateOut() }
    private var exitFallbackRunnable: Runnable? = null

    fun show(context: Context, message: CharSequence) {
        val displayMsg: CharSequence = if (message is String) MiloL10n.localize(message) else message
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { show(context, displayMsg) }
            return
        }
        val activity = context.findActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            dismissImmediately()
            Toast.makeText(context.applicationContext, displayMsg, Toast.LENGTH_SHORT).show()
            return
        }

        val isDark = AppStore.palette.isDark
        // Reuse the visible (or pending-traversal) capsule on the same activity: swap text and restart the timer.
        val label = currentLabel
        val root = activeRoot
        if (!activeIsBanner && label != null && root != null && liveWindowManagers.containsKey(root) && currentActivity === activity && lastDark == isDark) {
            toastGen++
            label.text = displayMsg
            if (isAnimatingOut) {
                isAnimatingOut = false
                cancelExitFallback()
                root.animate().setListener(null).withEndAction(null).cancel()
                root.alpha = 1f
                root.translationY = 0f
            }
            handler.removeCallbacks(hideRunnable)
            handler.postDelayed(hideRunnable, VISIBLE_MS)
            return
        }
        dismissImmediately()

        try {
            attach(activity, displayMsg, isDark)
        } catch (_: RuntimeException) {
            dismissImmediately()
            Toast.makeText(context.applicationContext, displayMsg, Toast.LENGTH_SHORT).show()
        }
    }

    fun showNotificationBanner(
        context: Context,
        title: String,
        body: String,
        avatarStyle: BotAvatarStyle? = null,
        avatarColor: Int? = null,
        fallbackGlyph: String = "M",
        onTap: (() -> Unit)? = null,
    ) {
        val displayTitle = MiloL10n.localize(title).trim()
        val displayBody = MiloL10n.localize(body).trim()
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post {
                showNotificationBanner(context, displayTitle, displayBody, avatarStyle, avatarColor, fallbackGlyph, onTap)
            }
            return
        }
        val activity = context.findActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            return
        }
        dismissImmediately()
        val isDark = AppStore.palette.isDark
        try {
            attachNotificationBanner(
                activity = activity,
                title = displayTitle,
                body = displayBody,
                avatarStyle = avatarStyle,
                avatarColor = avatarColor,
                fallbackGlyph = fallbackGlyph,
                isDark = isDark,
                onTap = onTap,
            )
        } catch (_: RuntimeException) {
            dismissImmediately()
            val fallback = if (displayBody.isNotBlank()) "$displayTitle：$displayBody" else displayTitle
            Toast.makeText(context.applicationContext, fallback, Toast.LENGTH_SHORT).show()
        }
    }

    fun dismissImmediately() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { dismissImmediately() }
            return
        }
        toastGen++
        isAnimatingOut = false
        activeIsBanner = false
        handler.removeCallbacks(hideRunnable)
        cancelExitFallback()
        val roots = LinkedHashSet<FrameLayout>(liveWindowManagers.keys)
        activeRoot?.let { roots.add(it) }
        activeRoot = null
        labelRef = null
        activityRef = null
        lastDark = null
        for (root in roots) {
            val wm = liveWindowManagers.remove(root)
            root.animate().setListener(null).withEndAction(null).cancel()
            if (wm != null) {
                // Unconditionally remove even before the first VSYNC traversal so views never leak.
                runCatching { wm.removeViewImmediate(root) }
            }
        }
        liveWindowManagers.clear()
    }

    private fun cancelExitFallback() {
        exitFallbackRunnable?.let { handler.removeCallbacks(it) }
        exitFallbackRunnable = null
    }

    private fun attach(activity: Activity, message: CharSequence, isDark: Boolean) {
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
        val label = TextView(ctx).apply {
            text = message
            textSize = 13.5f
            typeface = fontMedium
            setTextColor(p.bgPrimary)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (ctx.resources.displayMetrics.widthPixels * 0.78f).toInt()
            setPadding(ctx.dp(18f), ctx.dp(10f), ctx.dp(18f), ctx.dp(10f))
            background = roundedBg(p.textPrimary, ctx.dpF(20f))
            applySoftShadow(this, 10f)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(label, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))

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
            y = topInset + ctx.dp(2f)
            windowAnimations = 0
            title = "MiloToast"
        }

        attachRootWindow(activity, root, lp, label, isDark, isBanner = false, visibleMs = VISIBLE_MS)
    }

    private fun attachNotificationBanner(
        activity: Activity,
        title: String,
        body: String,
        avatarStyle: BotAvatarStyle?,
        avatarColor: Int?,
        fallbackGlyph: String,
        isDark: Boolean,
        onTap: (() -> Unit)?,
    ) {
        val p = AppStore.palette
        val ctx = activity
        val shadowPad = ctx.dp(14f)
        val root = FrameLayout(ctx).apply {
            setPadding(shadowPad, shadowPad / 2, shadowPad, shadowPad)
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        val cardBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = ctx.dpF(18f)
            setColor(p.bgElevated)
            setStroke(ctx.dp(1f), p.border)
        }
        val cardWidth = (ctx.resources.displayMetrics.widthPixels - ctx.dp(32f)).coerceIn(ctx.dp(240f), ctx.dp(420f))
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg
            setPadding(ctx.dp(12f), ctx.dp(10f), ctx.dp(14f), ctx.dp(10f))
            applySoftShadow(this, 14f)
            isClickable = onTap != null
            isFocusable = false
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener {
                dismissImmediately()
                onTap?.invoke()
            }
        }

        val avatarSize = ctx.dp(36f)
        if (avatarStyle != null) {
            val avatarView = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(
                    BotAvatarDrawable(
                        style = avatarStyle,
                        accentColor = avatarColor ?: avatarStyle.defaultColor,
                        cornerRadiusPx = ctx.dpF(10f),
                    ).apply { compactReadabilityBoost = true },
                )
            }
            row.addView(
                avatarView,
                LinearLayout.LayoutParams(avatarSize, avatarSize).apply {
                    marginEnd = ctx.dp(10f)
                },
            )
        } else {
            val glyph = fallbackGlyph.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "M"
            val badge = TextView(ctx).apply {
                text = glyph
                textSize = 14f
                typeface = fontSemibold
                setTextColor(p.bgPrimary)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(p.textPrimary)
                }
            }
            row.addView(
                badge,
                LinearLayout.LayoutParams(avatarSize, avatarSize).apply {
                    marginEnd = ctx.dp(10f)
                },
            )
        }

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleView = TextView(ctx).apply {
            text = title.ifBlank { "Milo" }
            textSize = 13.5f
            typeface = fontSemibold
            setTextColor(p.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(titleView)

        if (body.isNotBlank()) {
            val bodyView = TextView(ctx).apply {
                text = body
                textSize = 12.5f
                typeface = fontMedium
                setTextColor(p.textSecondary)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(
                bodyView,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ctx.dp(2f)
                },
            )
        }
        row.addView(
            textCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )

        root.addView(row, FrameLayout.LayoutParams(cardWidth, FrameLayout.LayoutParams.WRAP_CONTENT))

        val decor = activity.window?.decorView
        val topInset = decor?.let { ViewCompat.getRootWindowInsets(it) }
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            ?.top ?: ctx.dp(24f)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + ctx.dp(4f)
            windowAnimations = 0
            this.title = "MiloNotificationBanner"
        }

        attachRootWindow(activity, root, lp, titleView, isDark, isBanner = true, visibleMs = BANNER_VISIBLE_MS)
    }

    private fun attachRootWindow(
        activity: Activity,
        root: FrameLayout,
        lp: WindowManager.LayoutParams,
        label: TextView,
        isDark: Boolean,
        isBanner: Boolean,
        visibleMs: Long,
    ) {
        val ctx = activity
        root.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit

                override fun onViewDetachedFromWindow(v: View) {
                    liveWindowManagers.remove(root)
                    if (activeRoot === root) {
                        toastGen++
                        isAnimatingOut = false
                        activeIsBanner = false
                        handler.removeCallbacks(hideRunnable)
                        cancelExitFallback()
                        activeRoot = null
                        labelRef = null
                        activityRef = null
                        lastDark = null
                    }
                }
            },
        )

        val wm = activity.windowManager
        DisplayRefreshRateHelper.applyPeakRefreshRate(activity, lp, root)
        root.alpha = 0f
        root.translationY = -ctx.dpF(26f)
        wm.addView(root, lp)
        liveWindowManagers[root] = wm
        activeRoot = root
        labelRef = WeakReference(label)
        activityRef = WeakReference(activity)
        lastDark = isDark
        activeIsBanner = isBanner
        isAnimatingOut = false

        if (ValueAnimator.areAnimatorsEnabled()) {
            root.animate()
                .alpha(1f)
                .translationY(0f)
                .setInterpolator(MiloMotion.EASE_OUT)
                .setDuration(MiloMotion.STANDARD_MS)
                .start()
        } else {
            root.alpha = 1f
            root.translationY = 0f
        }
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, visibleMs)
    }

    private fun animateOut() {
        val root = activeRoot ?: run {
            if (liveWindowManagers.isNotEmpty()) dismissImmediately()
            return
        }
        if (isAnimatingOut) return
        isAnimatingOut = true
        cancelExitFallback()
        if (!root.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
            dismissImmediately()
            return
        }
        val gen = ++toastGen
        val fallback = Runnable {
            if (toastGen == gen && activeRoot === root) dismissImmediately()
        }
        exitFallbackRunnable = fallback
        handler.postDelayed(fallback, EXIT_FALLBACK_MS)
        root.animate().setListener(null).withEndAction(null).cancel()
        root.animate()
            .alpha(0f)
            .translationY(-root.context.dpF(16f))
            .setInterpolator(MiloMotion.EASE_OUT)
            .setDuration(EXIT_ANIM_MS)
            .withEndAction {
                if (toastGen == gen && activeRoot === root) dismissImmediately()
            }
            .start()
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
