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
     * Large negative top offset passed to [LinearLayoutManager.scrollToPositionWithOffset] so that
     * `fixLayoutEndGap` always aligns the bottom of the last item flush with the viewport bottom
     * (even for tall messages, empty-to-populated loads, or switching from a longer list to a
     * shorter list), while `LinearLayoutManager` still keeps short lists aligned cleanly at the top.
     */
    const val BOTTOM_PIN_OFFSET_PX: Int = -1_000_000

    enum class BottomSnapResult {
        NOT_READY,
        REQUESTED_LAYOUT,
        SETTLED_AT_BOTTOM,
    }

    /**
     * Pure decision rule for whether binding/updating a chat or bot timeline should perform a full
     * jump-to-bottom pin (as opposed to anchored streaming follow or preserving the reader's scroll).
     */
    fun shouldFullPinToBottomOnBind(
        itemCount: Int,
        hasTargetJump: Boolean,
        contextChanged: Boolean,
        forceEntryPin: Boolean,
        previousItemCount: Int,
        countGrew: Boolean,
        lastItemIsFromUser: Boolean,
        isFreshEmptyPlaceholder: Boolean,
        userDetachedFromBottom: Boolean,
    ): Boolean {
        if (itemCount <= 0 || hasTargetJump) return false
        if (contextChanged || forceEntryPin) return true
        if (previousItemCount <= 0) return true
        if (countGrew && lastItemIsFromUser) return true
        return !userDetachedFromBottom && isFreshEmptyPlaceholder
    }

    /**
     * Guards top-chrome layout listeners from resetting scroll to position 0 before RecyclerView
     * finishes its initial layout or while an entry bottom-pin latch is in progress.
     */
    fun shouldResetTopChromeScroll(
        hasActiveBottomPin: Boolean,
        laidOutChildCount: Int,
        itemCount: Int,
        canScrollUp: Boolean,
        canScrollDown: Boolean,
    ): Boolean =
        !hasActiveBottomPin &&
            laidOutChildCount > 0 &&
            itemCount > 0 &&
            !canScrollUp &&
            !canScrollDown

    /**
     * Decides whether [snapToBottomImmediate] should schedule another layout pass after calling
     * [RecyclerView.scrollBy] toward the bottom.
     *
     * Never requests layout when the list can no longer scroll downward (`!canScrollDownAfter`) or
     * when `scrollBy` made zero progress (`remainingAfterPx >= remainingBeforePx`), preventing
     * infinite `OnPreDrawListener` -> `scrollToPositionWithOffset` -> `requestLayout()` loops.
     */
    fun shouldRequestLayoutAfterBottomScroll(
        canScrollDownAfter: Boolean,
        remainingBeforePx: Int,
        remainingAfterPx: Int,
        hasLastViewAfter: Boolean,
    ): Boolean {
        if (!canScrollDownAfter || remainingAfterPx <= 1) return false
        if (!hasLastViewAfter) return true
        return remainingAfterPx < remainingBeforePx
    }

    /**
     * Deterministically snaps a vertical [RecyclerView] to the true bottom of its last item.
     * Returns [BottomSnapResult.NOT_READY] while the view is hidden or unmeasured,
     * [BottomSnapResult.REQUESTED_LAYOUT] when a layout pass was scheduled to materialize the tail,
     * and [BottomSnapResult.SETTLED_AT_BOTTOM] once the last item's bottom is flush with the viewport.
     */
    fun snapToBottomImmediate(
        recyclerView: RecyclerView,
        itemCount: Int,
        fallbackRowHeightPx: Int,
    ): BottomSnapResult {
        if (itemCount <= 0) return BottomSnapResult.SETTLED_AT_BOTTOM
        if (recyclerView.visibility != View.VISIBLE || !recyclerView.isShown || recyclerView.width <= 0 || recyclerView.height <= 0) {
            return BottomSnapResult.NOT_READY
        }
        val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return BottomSnapResult.SETTLED_AT_BOTTOM
        val lastIdx = itemCount - 1
        val lastVis = lm.findLastVisibleItemPosition()
        val lastView = if (lastVis == lastIdx) lm.findViewByPosition(lastIdx) else null
        if (recyclerView.childCount == 0 || lastVis < lastIdx || lastView == null) {
            lm.scrollToPositionWithOffset(lastIdx, BOTTOM_PIN_OFFSET_PX)
            return BottomSnapResult.REQUESTED_LAYOUT
        }
        val viewportBottom = (recyclerView.height - recyclerView.paddingBottom).coerceAtLeast(0)
        val rem = (lm.getDecoratedBottom(lastView) - viewportBottom).coerceAtLeast(0)
        if (rem > 0) {
            if (!recyclerView.canScrollVertically(1)) {
                return BottomSnapResult.SETTLED_AT_BOTTOM
            }
            recyclerView.scrollBy(0, rem)
            val updatedLastView = lm.findViewByPosition(lastIdx)
            val remainingAfter = if (updatedLastView != null) {
                (lm.getDecoratedBottom(updatedLastView) - viewportBottom).coerceAtLeast(0)
            } else {
                computeDistanceFromBottomPx(recyclerView, itemCount, fallbackRowHeightPx)
            }
            if (shouldRequestLayoutAfterBottomScroll(
                    canScrollDownAfter = recyclerView.canScrollVertically(1),
                    remainingBeforePx = rem,
                    remainingAfterPx = remainingAfter,
                    hasLastViewAfter = updatedLastView != null,
                )
            ) {
                lm.scrollToPositionWithOffset(lastIdx, BOTTOM_PIN_OFFSET_PX)
                return BottomSnapResult.REQUESTED_LAYOUT
            }
        }
        return BottomSnapResult.SETTLED_AT_BOTTOM
    }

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
     * Resolves whether the reader has manually detached from bottom auto-follow during streaming:
     * - Any user-driven upward scroll (`dy < -1` while dragging or flinging) immediately detaches,
     *   without a near-bottom deadzone that could trap short upward thumb flicks under 120Hz pacing.
     * - Re-attaches ONLY on downward movement (`dy > 0`) into [reattachThresholdPx], so programmatic
     *   content shrinkage (e.g., auto-collapsing thinking trace) never clears user detach state.
     */
    fun resolveUserDetachedOnScroll(
        currentlyDetached: Boolean,
        dy: Int,
        isUserGestureOrFling: Boolean,
        distanceFromBottomPx: Int,
        reattachThresholdPx: Int,
    ): Boolean {
        if (dy < -1 && isUserGestureOrFling) {
            return true
        }
        if (dy > 0 && distanceFromBottomPx <= reattachThresholdPx) {
            return false
        }
        return currentlyDetached
    }

    /**
     * Pure lift-scale rule for 1:1 IME-open + composer-expand feed translation across Chat and Bot:
     * - Long list at or within [nearBottomThresholdPx] of the bottom: returns `1f` so the tail rides up
     *   1:1 with the rising keyboard + expanding composer with zero occlusion.
     * - Long list scrolled away from the bottom (`distanceFromBottomPx > nearBottomThresholdPx`): returns `0f`
     *   so the reader's top reading position stays anchored instead of jumping upward.
     * - Short / medium list (`!canScrollDown`): remains motionless through [freeSpaceAboveRestComposerPx]
     *   and picks up smoothly on contact so the bottom item is never occluded.
     */
    fun computeImeOpenLiftScale(
        targetDeltaPx: Int,
        itemCount: Int,
        canScrollDown: Boolean,
        distanceFromBottomPx: Int,
        nearBottomThresholdPx: Int,
        freeSpaceAboveRestComposerPx: Int = 0,
    ): Float {
        if (targetDeltaPx <= 0 || itemCount <= 0) return 0f
        if (canScrollDown) {
            return if (distanceFromBottomPx <= nearBottomThresholdPx.coerceAtLeast(0)) 1f else 0f
        }
        val free = freeSpaceAboveRestComposerPx.coerceAtLeast(0)
        return ((targetDeltaPx - free).toFloat() / targetDeltaPx.toFloat()).coerceIn(0f, 1f)
    }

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

    const val MAX_STAGE_USER_VIEWPORT_RATIO: Float = 0.72f

    /**
     * Computes dynamic trailing stage spacer height below a newly sent Chat turn so the user bubble
     * glides cleanly to the top of the viewport and the assistant reply pours downward with zero
     * scroll jump, shrinking 1:1 to `0` once the turn fills the viewport. (Chat ONLY, never Bot.)
     */
    fun computeSendStageSpacerPx(
        usableViewportHeightPx: Int,
        activeTurnHeightPx: Int,
        userBubbleHeightPx: Int,
        longPromptContextPeekPx: Int,
    ): Int {
        if (usableViewportHeightPx <= 1) return 0
        val safeTurn = activeTurnHeightPx.coerceAtLeast(0)
        val safeUser = userBubbleHeightPx.coerceAtLeast(0)
        val maxUserStageH = (usableViewportHeightPx * MAX_STAGE_USER_VIEWPORT_RATIO).toInt()
        if (safeUser <= maxUserStageH) {
            return (usableViewportHeightPx - safeTurn).coerceAtLeast(0)
        }
        val clippedAbove = (safeUser - longPromptContextPeekPx.coerceAtLeast(0)).coerceAtLeast(0)
        val visibleTurnTail = (safeTurn - clippedAbove).coerceAtLeast(0)
        return (usableViewportHeightPx - visibleTurnTail).coerceAtLeast(0)
    }

    /**
     * Computes the target decorated top Y (in RecyclerView coordinates) where a newly sent Chat
     * user message should land (`topAnchorLimitPx` normally, or shifted up for ultra-long pastes
     * so the bottom `longPromptContextPeekPx` context + assistant reply stay in view).
     */
    fun computeSendStageTargetDecoratedTopPx(
        userBubbleHeightPx: Int,
        topAnchorLimitPx: Int,
        usableViewportHeightPx: Int,
        longPromptContextPeekPx: Int,
    ): Int {
        val safeUser = userBubbleHeightPx.coerceAtLeast(0)
        val maxUserStageH = (usableViewportHeightPx * MAX_STAGE_USER_VIEWPORT_RATIO).toInt()
        if (usableViewportHeightPx > 1 && safeUser > maxUserStageH) {
            return topAnchorLimitPx - (safeUser - longPromptContextPeekPx.coerceAtLeast(0)).coerceAtLeast(0)
        }
        return topAnchorLimitPx
    }

    fun scrollToBottomSmoothly(recyclerView: RecyclerView, itemCount: Int) {
        val lastIdx = itemCount - 1
        if (lastIdx < 0) return
        // Explicit scroll-to-bottom tap strictly outranks any active upward fling/deceleration.
        recyclerView.stopScroll()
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

    /**
     * Advances the streaming reveal cursor by natural semantic micro-phrases (whole words / CJK
     * 3-6 char clusters / punctuation boundaries) instead of mechanical 1-char typewriter ticks,
     * pairing with [StreamingInkTextAnimator]'s 120Hz 0% -> 100% ink-dissolve for silk rendering.
     */
    fun computeNextStreamCursor(
        currentLen: Int,
        targetText: String,
        dtMs: Float = 32f,
    ): Int {
        val total = targetText.length
        if (total == 0) return 0
        val safeCur = currentLen.coerceIn(0, total)
        if (safeCur >= total) return total
        val backlog = total - safeCur
        val frameScale = (dtMs / 16.67f).coerceIn(0.6f, 3.5f)
        // Release natural phrase waves (3-10 chars for steady flow; fast catch-up for bursts)
        // so the 300ms per-wave ink-dissolve blooms across phrases instead of stuttering char-by-char.
        val rawStep = when {
            backlog <= 8 -> backlog
            backlog <= 48 -> kotlin.math.ceil(maxOf(4f, backlog * 0.28f) * frameScale).toInt().coerceIn(4, 18)
            else -> maxOf(10, kotlin.math.ceil(backlog * 0.36f * frameScale).toInt())
        }
        var next = (safeCur + rawStep).coerceAtMost(total)
        // Snap forward up to 12 chars (or back to preceding space for ultra-long tokens) to complete
        // an English/ASCII word or natural punctuation boundary so words materialize intact rather
        // than slicing mid-word like a mechanical typewriter.
        if (next < total && backlog > 8) {
            val prevCh = targetText[next - 1]
            if (prevCh.isLetterOrDigit() && prevCh.code < 0x2E80 && targetText[next].isLetterOrDigit()) {
                val snapLimit = minOf(total, next + 12)
                var scan = next
                var snapped = false
                while (scan < snapLimit) {
                    val c = targetText[scan]
                    if (c.isWhitespace() || !c.isLetterOrDigit()) {
                        next = if (c == ' ') scan + 1 else scan
                        snapped = true
                        break
                    }
                    scan++
                }
                if (!snapped && snapLimit == total) {
                    next = total
                }
            }
        }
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
