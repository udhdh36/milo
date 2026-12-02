package com.nexusai.app.core

import android.app.Activity
import android.os.Build
import android.view.View

data class DisplayModeCandidate(
    val modeId: Int,
    val physicalWidth: Int,
    val physicalHeight: Int,
    val refreshRate: Float,
)

object DisplayRefreshRateHelper {

    fun selectPreferredHighRefreshModeId(
        currentPhysicalWidth: Int,
        currentPhysicalHeight: Int,
        currentRefreshRate: Float,
        currentModeId: Int,
        supportedModes: List<DisplayModeCandidate>,
    ): Int {
        val sameResolutionModes = supportedModes.filter {
            it.physicalWidth == currentPhysicalWidth && it.physicalHeight == currentPhysicalHeight
        }
        if (sameResolutionModes.isEmpty()) {
            return 0
        }

        val maxRefreshRate = sameResolutionModes.maxOf { it.refreshRate }
        val peakRefreshRate = maxOf(currentRefreshRate, maxRefreshRate)
        if (peakRefreshRate <= 60.5f || maxRefreshRate <= 60.5f) {
            return 0
        }

        val topModes = sameResolutionModes.filter { it.refreshRate >= maxRefreshRate - 0.01f }
        topModes.firstOrNull { it.modeId == currentModeId }?.let { return it.modeId }
        return topModes.maxByOrNull { it.refreshRate }?.modeId ?: 0
    }

    fun applyPeakRefreshRate(activity: Activity, rootView: View? = null) {
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay
        }

        if (display != null) {
            val currentMode = display.mode
            val candidates = display.supportedModes.map { mode ->
                DisplayModeCandidate(
                    modeId = mode.modeId,
                    physicalWidth = mode.physicalWidth,
                    physicalHeight = mode.physicalHeight,
                    refreshRate = mode.refreshRate,
                )
            }
            val targetModeId = selectPreferredHighRefreshModeId(
                currentPhysicalWidth = currentMode.physicalWidth,
                currentPhysicalHeight = currentMode.physicalHeight,
                currentRefreshRate = currentMode.refreshRate,
                currentModeId = currentMode.modeId,
                supportedModes = candidates,
            )
            val window = activity.window
            if (targetModeId != 0 && window != null && window.attributes.preferredDisplayModeId != targetModeId) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = targetModeId
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 35 && rootView != null) {
            rootView.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        }
    }
}
