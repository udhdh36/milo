package com.nexusai.app.ui.chat

import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.floor

/**
 * Pure scroll-distance calculation and smooth-scroll helpers shared by chat timelines and lists.
 */
object ChatScrollMath {

    /**
     * Computes distance from the bottom edge of the adapter content in pixels.
     * Always returns 0 when the list is empty or cannot scroll further down, avoiding
     * RecyclerView ScrollbarHelper's negative scrollOffset under stackFromEnd or uneven items.
     */
    fun computeDistanceFromBottomPx(
        canScrollDown: Boolean,
        itemCount: Int,
        lastVisiblePos: Int,
        lastChildDecoratedBottom: Int?,
        viewportBottomEdge: Int,
        scrollRange: Int,
        scrollOffset: Int,
        scrollExtent: Int,
        fallbackRowHeightPx: Int,
    ): Int {
        if (itemCount <= 0 || !canScrollDown) return 0
        if (lastVisiblePos == itemCount - 1 && lastChildDecoratedBottom != null) {
            return (lastChildDecoratedBottom - viewportBottomEdge).coerceAtLeast(0)
        }
        val safeOffset = scrollOffset.coerceAtLeast(0)
        val estimate = (scrollRange - (safeOffset + scrollExtent)).coerceAtLeast(0)
        val remainingItems = if (lastVisiblePos in 0 until itemCount - 1) {
            itemCount - 1 - lastVisiblePos
        } else {
            0
        }
        val floor = remainingItems * fallbackRowHeightPx.coerceAtLeast(1)
        return maxOf(estimate, floor, 1)
    }

    fun computeDistanceFromBottomPx(
        recyclerView: RecyclerView,
        itemCount: Int,
        fallbackRowHeightPx: Int,
    ): Int {
        if (recyclerView.visibility != View.VISIBLE || itemCount <= 0 || !recyclerView.canScrollVertically(1)) {
            return 0
        }
        val lm = recyclerView.layoutManager as? LinearLayoutManager
        val lastVis = lm?.findLastVisibleItemPosition() ?: RecyclerView.NO_POSITION
        val lastView = if (lastVis == itemCount - 1) lm?.findViewByPosition(lastVis) else null
        val lastBottom = if (lastView != null && lm != null) lm.getDecoratedBottom(lastView) else null
        val viewportBottomEdge = (recyclerView.height - recyclerView.paddingBottom).coerceAtLeast(0)
        return computeDistanceFromBottomPx(
            canScrollDown = true,
            itemCount = itemCount,
            lastVisiblePos = lastVis,
            lastChildDecoratedBottom = lastBottom,
            viewportBottomEdge = viewportBottomEdge,
            scrollRange = recyclerView.computeVerticalScrollRange(),
            scrollOffset = recyclerView.computeVerticalScrollOffset(),
            scrollExtent = recyclerView.computeVerticalScrollExtent(),
            fallbackRowHeightPx = fallbackRowHeightPx,
        )
    }

    fun shouldShowScrollToBottomButton(
        isChatVisible: Boolean,
        hasBlockingOverlay: Boolean,
        itemCount: Int,
        canScrollDown: Boolean,
        distanceFromBottomPx: Int,
        thresholdPx: Int,
    ): Boolean =
        isChatVisible &&
            !hasBlockingOverlay &&
            itemCount > 0 &&
            canScrollDown &&
            distanceFromBottomPx > thresholdPx

    /**
     * Computes the maximum downward scroll delta (in pixels) allowed while auto-following an active
     * streaming turn, matching ChatGPT / Gemini / Claude mobile behavior:
     * - Allows the newly started turn to rise into view until its anchor reaches [topAnchorLimitPx].
     * - Once the anchor reaches (or is already above) [topAnchorLimitPx], returns 0 so streaming
     *   reasoning or reply text never pushes unread top content out of the viewport.
     */
    fun computeAnchoredStreamFollowDeltaPx(
        distanceFromBottomPx: Int,
        anchorDecoratedTopPx: Int?,
        topAnchorLimitPx: Int,
    ): Int {
        if (distanceFromBottomPx <= 0 || anchorDecoratedTopPx == null) return 0
        val availableHeadroom = (anchorDecoratedTopPx - topAnchorLimitPx).coerceAtLeast(0)
        return minOf(distanceFromBottomPx, availableHeadroom)
    }

    fun scrollToBottomSmoothly(recyclerView: RecyclerView, itemCount: Int) {
        val lastIdx = itemCount - 1
        if (lastIdx < 0) return
        val lm = recyclerView.layoutManager as? LinearLayoutManager ?: run {
            recyclerView.smoothScrollToPosition(lastIdx)
            return
        }
        val lastVis = lm.findLastVisibleItemPosition()
        if (lastVis == lastIdx) {
            val lastView = lm.findViewByPosition(lastIdx)
            val viewportBottom = (recyclerView.height - recyclerView.paddingBottom).coerceAtLeast(0)
            val remaining = if (lastView != null) {
                (lm.getDecoratedBottom(lastView) - viewportBottom).coerceAtLeast(0)
            } else {
                0
            }
            if (remaining > 0) {
                recyclerView.smoothScrollBy(0, remaining)
            }
            return
        }
        if (lastVis >= 0 && lastIdx - lastVis > 8) {
            recyclerView.scrollToPosition((lastIdx - 4).coerceAtLeast(0))
        }
        val scroller = object : LinearSmoothScroller(recyclerView.context) {
            override fun getVerticalSnapPreference(): Int = SNAP_TO_END
        }
        scroller.targetPosition = lastIdx
        lm.startSmoothScroll(scroller)
    }

    fun computeNextStreamCursor(
        currentLen: Int,
        targetText: String,
        dtMs: Float = 8.33f,
    ): Int {
        val total = targetText.length
        if (total == 0) return 0
        val safeCur = currentLen.coerceIn(0, total)
        if (safeCur >= total) return total
        val backlog = total - safeCur
        val frameScale = (dtMs / 8.33f).coerceIn(0.5f, 3.0f)
        val step = maxOf(2, kotlin.math.ceil(backlog * 0.28f * frameScale).toInt())
        var next = (safeCur + step).coerceAtMost(total)
        if (next in 1 until total && Character.isHighSurrogate(targetText[next - 1])) {
            next += 1
        }
        return next.coerceAtMost(total)
    }

    fun computeAlphabetIndex(
        y: Float,
        topPad: Float,
        cellHeight: Float,
        count: Int,
    ): Int {
        if (count <= 0) return -1
        val safeCell = cellHeight.coerceAtLeast(1f)
        return floor(((y - topPad) / safeCell).toDouble()).toInt().coerceIn(0, count - 1)
    }
}
