package com.nexusai.app.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.roundedBg
import com.nexusai.app.state.AppStore
import java.lang.ref.WeakReference

/**
 * Milo 统一提示：顶部滑入的单色胶囊，替代系统 Toast。
 * 以独立的应用级窗口挂在 Activity 上，因此在弹窗 / 底部面板之上也能看到，且不抢焦点、不拦截触摸。
 */
object MiloToast {
    private const val VISIBLE_MS = 1800L
    private val handler = Handler(Looper.getMainLooper())

    private var windowManagerRef: WeakReference<WindowManager>? = null
    private var rootRef: WeakReference<FrameLayout>? = null
    private var labelRef: WeakReference<TextView>? = null
    private var activityRef: WeakReference<Activity>? = null
    private val currentWindowManager: WindowManager? get() = windowManagerRef?.get()
    private val currentRoot: FrameLayout? get() = rootRef?.get()
    private val currentLabel: TextView? get() = labelRef?.get()
    private val currentActivity: Activity? get() = activityRef?.get()
    private var toastGen = 0L
    private val hideRunnable = Runnable { animateOut() }

    fun show(context: Context, message: CharSequence) {
        val displayMsg: CharSequence = if (message is String) MiloL10n.localize(message) else message
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { show(context, displayMsg) }
            return
        }
        val activity = context.findActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            Toast.makeText(context.applicationContext, displayMsg, Toast.LENGTH_SHORT).show()
            return
        }

        // Reuse the visible capsule on the same activity: swap text and restart the timer.
        val label = currentLabel
        val root = currentRoot
        if (label != null && root != null && currentActivity === activity && root.isAttachedToWindow) {
            toastGen++
            label.text = displayMsg
            root.animate().cancel()
            root.alpha = 1f
            root.translationY = 0f
            handler.removeCallbacks(hideRunnable)
            handler.postDelayed(hideRunnable, VISIBLE_MS)
            return
        }
        removeImmediately()

        try {
            attach(activity, displayMsg)
        } catch (_: RuntimeException) {
            removeImmediately()
            Toast.makeText(context.applicationContext, displayMsg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun attach(activity: Activity, message: CharSequence) {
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

        val wm = activity.windowManager
        root.alpha = 0f
        root.translationY = -ctx.dpF(26f)
        wm.addView(root, lp)
        windowManagerRef = WeakReference(wm)
        rootRef = WeakReference(root)
        labelRef = WeakReference(label)
        activityRef = WeakReference(activity)

        root.animate()
            .alpha(1f)
            .translationY(0f)
            .setInterpolator(OvershootInterpolator(1.1f))
            .setDuration(320L)
            .start()
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, VISIBLE_MS)
    }

    private fun animateOut() {
        val root = currentRoot ?: return
        if (!root.isAttachedToWindow) {
            removeImmediately()
            return
        }
        val gen = toastGen
        root.animate()
            .alpha(0f)
            .translationY(-root.context.dpF(20f))
            .setInterpolator(DecelerateInterpolator())
            .setDuration(200L)
            .withEndAction {
                if (toastGen == gen && currentRoot === root) removeImmediately()
            }
            .start()
    }

    private fun removeImmediately() {
        toastGen++
        handler.removeCallbacks(hideRunnable)
        val root = currentRoot
        val wm = currentWindowManager
        rootRef = null
        labelRef = null
        windowManagerRef = null
        activityRef = null
        if (root != null && wm != null) {
            root.animate().cancel()
            try {
                if (root.isAttachedToWindow) wm.removeViewImmediate(root)
            } catch (_: RuntimeException) {
                // Activity already torn down; the window went with it.
            }
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
