package com.nexusai.app.core

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.PopupWindow
import android.widget.ScrollView

data class DisplayModeCandidate(
    val modeId: Int,
    val physicalWidth: Int,
    val physicalHeight: Int,
    val refreshRate: Float,
)

data class HighRefreshModeSpec(
    val modeId: Int,
    val refreshRate: Float,
)

object DisplayRefreshRateHelper {

    fun selectPreferredHighRefreshSpec(
        currentPhysicalWidth: Int,
        currentPhysicalHeight: Int,
        currentRefreshRate: Float,
        currentModeId: Int,
        supportedModes: List<DisplayModeCandidate>,
    ): HighRefreshModeSpec? {
        val sameResolutionModes = supportedModes.filter {
            it.physicalWidth == currentPhysicalWidth && it.physicalHeight == currentPhysicalHeight
        }
        if (sameResolutionModes.isEmpty()) {
            return null
        }

        val maxRefreshRate = sameResolutionModes.maxOf { it.refreshRate }
        val peakRefreshRate = maxOf(currentRefreshRate, maxRefreshRate)
        if (peakRefreshRate <= 60.5f || maxRefreshRate <= 60.5f) {
            return null
        }

        val topModes = sameResolutionModes.filter { it.refreshRate >= maxRefreshRate - 0.01f }
        val chosen = topModes.firstOrNull { it.modeId == currentModeId }
            ?: topModes.maxByOrNull { it.refreshRate }
            ?: return null
        return HighRefreshModeSpec(modeId = chosen.modeId, refreshRate = chosen.refreshRate)
    }

    fun selectPreferredHighRefreshModeId(
        currentPhysicalWidth: Int,
        currentPhysicalHeight: Int,
        currentRefreshRate: Float,
        currentModeId: Int,
        supportedModes: List<DisplayModeCandidate>,
    ): Int = selectPreferredHighRefreshSpec(
        currentPhysicalWidth = currentPhysicalWidth,
        currentPhysicalHeight = currentPhysicalHeight,
        currentRefreshRate = currentRefreshRate,
        currentModeId = currentModeId,
        supportedModes = supportedModes,
    )?.modeId ?: 0

    private fun resolveDisplay(context: Context): Display? {
        val activity = context.findActivity()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { activity?.display }.getOrNull()?.let { return it }
            runCatching { context.display }.getOrNull()?.let { return it }
        }
        val dm = runCatching { context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager }.getOrNull()
        dm?.getDisplay(Display.DEFAULT_DISPLAY)?.let { return it }
        @Suppress("DEPRECATION")
        return runCatching {
            (activity?.windowManager ?: context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay
        }.getOrNull()
    }

    private fun resolveHighRefreshSpec(context: Context): HighRefreshModeSpec? {
        val display = resolveDisplay(context) ?: return null
        val currentMode = display.mode ?: return null
        val candidates = display.supportedModes.map { mode ->
            DisplayModeCandidate(
                modeId = mode.modeId,
                physicalWidth = mode.physicalWidth,
                physicalHeight = mode.physicalHeight,
                refreshRate = mode.refreshRate,
            )
        }
        return selectPreferredHighRefreshSpec(
            currentPhysicalWidth = currentMode.physicalWidth,
            currentPhysicalHeight = currentMode.physicalHeight,
            currentRefreshRate = currentMode.refreshRate,
            currentModeId = currentMode.modeId,
            supportedModes = candidates,
        )
    }

    fun applyHighFrameRate(view: View?) {
        if (Build.VERSION.SDK_INT >= 35 && view != null) {
            view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        }
    }

    fun applyHighFrameRateTree(root: View?) {
        if (Build.VERSION.SDK_INT < 35 || root == null) return
        applyHighFrameRate(root)
        if (root !is ViewGroup) return
        val stack = ArrayDeque<ViewGroup>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val group = stack.removeLast()
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i) ?: continue
                if (child is ScrollView ||
                    child is HorizontalScrollView ||
                    child.isScrollContainer ||
                    child.javaClass.name.contains("ScrollView") ||
                    child.javaClass.name.contains("RecyclerView")
                ) {
                    applyHighFrameRate(child)
                }
                if (child is ViewGroup) {
                    stack.addLast(child)
                }
            }
        }
    }

    fun applyPeakRefreshRate(activity: Activity, rootView: View? = null) {
        applyPeakRefreshRate(activity.window, activity, rootView)
    }

    fun applyPeakRefreshRate(window: Window?, context: Context, rootView: View? = null) {
        val spec = resolveHighRefreshSpec(context)
        if (spec != null && window != null) {
            val attrs = window.attributes
            if (attrs.preferredDisplayModeId != spec.modeId || attrs.preferredRefreshRate != spec.refreshRate) {
                window.attributes = attrs.apply {
                    preferredDisplayModeId = spec.modeId
                    preferredRefreshRate = spec.refreshRate
                }
            }
        }
        applyHighFrameRateTree(rootView)
        applyHighFrameRate(window?.peekDecorView())
    }

    fun applyPeakRefreshRate(context: Context, lp: WindowManager.LayoutParams, rootView: View? = null) {
        val spec = resolveHighRefreshSpec(context)
        if (spec != null) {
            lp.preferredDisplayModeId = spec.modeId
            lp.preferredRefreshRate = spec.refreshRate
        }
        applyHighFrameRateTree(rootView)
    }

    fun applyPeakRefreshRate(popupWindow: PopupWindow, context: Context, contentView: View? = null) {
        val targetView = contentView ?: popupWindow.contentView
        applyHighFrameRateTree(targetView)
        val spec = resolveHighRefreshSpec(context) ?: return
        val applyToPopupRoot = {
            runCatching {
                val root = targetView?.rootView ?: return@runCatching
                applyHighFrameRate(root)
                val lp = root.layoutParams as? WindowManager.LayoutParams ?: return@runCatching
                if (lp.preferredDisplayModeId != spec.modeId || lp.preferredRefreshRate != spec.refreshRate) {
                    lp.preferredDisplayModeId = spec.modeId
                    lp.preferredRefreshRate = spec.refreshRate
                    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                    if (root.isAttachedToWindow) {
                        wm?.updateViewLayout(root, lp)
                    }
                }
            }
        }
        if (targetView?.isAttachedToWindow == true) {
            applyToPopupRoot()
        } else {
            targetView?.post { applyToPopupRoot() }
        }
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
}
