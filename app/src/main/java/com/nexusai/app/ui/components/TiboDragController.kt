package com.nexusai.app.ui.components

import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.PinnableTile
import com.nexusai.app.state.AppStore

/**
 * Tibo ChatGPT Pro style drag-to-dock controller with clean Bento floating preview card.
 */
class TiboDragController(
    private val overlayRoot: FrameLayout,
    private val dockView: PrimaryBottomDockView,
    private val onPinnedSuccess: (PinnableTile, Int) -> Unit,
    private val onDockFull: () -> Unit,
) {
    private var activeTile: PinnableTile? = null
    private var floatingCard: LinearLayout? = null
    private var statusBadge: TextView? = null
    private var originScreenX = 0f
    private var originScreenY = 0f
    private var fingerOffsetX = 0f
    private var fingerOffsetY = 0f
    private var currentSlot = -1

    private val dockRect = IntArray(4)
    private val rootLoc = IntArray(2)

    private var returnAnimX: ChoreographerSpringAnimator? = null
    private var returnAnimY: ChoreographerSpringAnimator? = null

    var onDragStateChanged: ((Boolean) -> Unit)? = null

    val isDragging: Boolean
        get() = activeTile != null

    fun startDrag(
        tile: PinnableTile,
        sourceView: View,
        rawX: Float,
        rawY: Float,
    ) {
        cancelImmediately()
        onDragStateChanged?.invoke(true)
        sourceView.parent?.requestDisallowInterceptTouchEvent(true)
        HapticsEngine.longPressActivate(sourceView)

        overlayRoot.getLocationOnScreen(rootLoc)
        val srcLoc = IntArray(2)
        sourceView.getLocationOnScreen(srcLoc)

        val cardWidth = sourceView.width.coerceIn(overlayRoot.dp(140f), overlayRoot.dp(172f))
        val cardHeight = overlayRoot.dp(74f)

        originScreenX = srcLoc[0] - rootLoc[0].toFloat()
        originScreenY = srcLoc[1] - rootLoc[1].toFloat()

        val touchLocalX = rawX - rootLoc[0]
        val touchLocalY = rawY - rootLoc[1]
        fingerOffsetX = (touchLocalX - originScreenX).coerceIn(cardWidth * 0.25f, cardWidth * 0.75f)
        fingerOffsetY = (touchLocalY - originScreenY).coerceIn(cardHeight * 0.25f, cardHeight * 0.75f)

        val p = AppStore.palette
        val badgeView = TextView(overlayRoot.context).apply {
            text = L("拖到底栏松手固定", "Drag to dock & release to pin")
            textSize = MiloTypography.BADGE
            typeface = fontMedium
            setTextColor(if (p.isDark) 0xFF0D0D0D.toInt() else 0xFFFFFFFF.toInt())
            setPadding(overlayRoot.dp(8f), overlayRoot.dp(3f), overlayRoot.dp(8f), overlayRoot.dp(3f))
            background = roundedBg(p.textPrimary, overlayRoot.dpF(10f))
        }

        val card = LinearLayout(overlayRoot.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(overlayRoot.dp(12f), overlayRoot.dp(11f), overlayRoot.dp(12f), overlayRoot.dp(11f))
            applySoftShadow(this, 18f)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            background = roundedBg(
                fillColor = p.bgSurface,
                radiusPx = overlayRoot.dpF(20f),
                strokeWidthPx = overlayRoot.dp(1f),
                strokeColor = p.borderStrong,
            )

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val iconChip = FrameLayout(context).apply {
                if (tile.targetId == "feat_chief") {
                    val (chiefStyle, chiefColor) = AppStore.chiefAvatarStyleAndColor()
                    addView(
                        ImageView(context).apply {
                            layoutParams = FrameLayout.LayoutParams(dp(28f), dp(28f), Gravity.CENTER)
                            scaleType = ImageView.ScaleType.FIT_XY
                            setImageDrawable(
                                BotAvatarDrawable(chiefStyle, chiefColor).apply {
                                    compactReadabilityBoost = true
                                },
                            )
                        },
                    )
                } else {
                    background = roundedBg((tile.accentColor and 0x00FFFFFF) or 0x1A000000, dpF(10f))
                    addView(
                        ImageView(context).apply {
                            layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER)
                            setImageDrawable(AppIconDrawable(tile.icon, tile.accentColor, dpF(1.9f)))
                        },
                    )
                }
            }
            topRow.addView(iconChip, LinearLayout.LayoutParams(dp(28f), dp(28f)).apply { marginEnd = dp(8f) })
            topRow.addView(
                TextView(context).apply {
                    text = MiloL10n.localize(tile.title)
                    textSize = 14.5f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                },
            )
            addView(topRow)
            addView(
                badgeView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(8f)
                },
            )
        }

        overlayRoot.addView(
            card,
            FrameLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        card.translationX = touchLocalX - fingerOffsetX
        card.translationY = touchLocalY - fingerOffsetY - overlayRoot.dpF(18f)
        card.scaleX = 1.05f
        card.scaleY = 1.05f

        activeTile = tile
        floatingCard = card
        statusBadge = badgeView
        currentSlot = -1
        updateDockHover(rawX, rawY, tile)
    }

    fun handleDispatchTouch(ev: MotionEvent): Boolean {
        val tile = activeTile ?: return false
        val card = floatingCard ?: return false

        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                overlayRoot.getLocationOnScreen(rootLoc)
                val localX = ev.rawX - rootLoc[0]
                val localY = ev.rawY - rootLoc[1]
                card.translationX = localX - fingerOffsetX
                card.translationY = localY - fingerOffsetY - overlayRoot.dpF(18f)
                updateDockHover(ev.rawX, ev.rawY, tile)
                return true
            }

            MotionEvent.ACTION_UP -> {
                finishDrag(tile, card)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                currentSlot = -1
                finishDrag(tile, card)
                return true
            }
        }
        return true
    }

    private fun updateDockHover(rawX: Float, rawY: Float, tile: PinnableTile) {
        val p = AppStore.palette
        dockView.getDockScreenRect(dockRect)
        val alreadyPinned = AppStore.isTilePinned(tile)
        val maxSlots = if (alreadyPinned) AppStore.MAX_DOCK_ITEMS + 1 else AppStore.MAX_DOCK_ITEMS
        val slot = NativePhysicsEngine.resolveDockSlot(
            fingerX = rawX,
            fingerY = rawY,
            dockLeft = dockRect[0].toFloat(),
            dockTop = dockRect[1].toFloat(),
            dockRight = dockRect[2].toFloat(),
            dockBottom = dockRect[3].toFloat(),
            currentCount = AppStore.dockItems.size,
            maxCount = maxSlots,
        )
        currentSlot = slot
        when {
            slot >= 0 -> {
                dockView.setHoverSlot(slot)
                statusBadge?.text = L("松手插入第 ${slot + 1} 格", "Release to pin at slot ${slot + 1}")
                statusBadge?.setTextColor(p.onAccent)
                statusBadge?.background = roundedBg(p.accent, overlayRoot.dpF(10f))
            }
            slot == -2 -> {
                dockView.setHoverSlot(-1)
                statusBadge?.text = L("底栏已满（最多 ${AppStore.MAX_DOCK_ITEMS} 项）", "Dock full (max ${AppStore.MAX_DOCK_ITEMS} items)")
                statusBadge?.setTextColor(0xFFFFFFFF.toInt())
                statusBadge?.background = roundedBg(p.danger, overlayRoot.dpF(10f))
            }
            else -> {
                dockView.setHoverSlot(-1)
                statusBadge?.text = L("拖到底栏松手固定", "Drag to dock & release to pin")
                statusBadge?.setTextColor(if (p.isDark) 0xFF0D0D0D.toInt() else 0xFFFFFFFF.toInt())
                statusBadge?.background = roundedBg(p.textPrimary, overlayRoot.dpF(10f))
            }
        }
    }

    private fun finishDrag(tile: PinnableTile, card: LinearLayout) {
        val dropSlot = currentSlot
        activeTile = null
        dockView.setHoverSlot(-1)
        onDragStateChanged?.invoke(false)

        if (dropSlot >= 0) {
            val pinned = AppStore.pinTileToDock(tile, dropSlot)
            card.animate()
                .scaleX(0.4f)
                .scaleY(0.4f)
                .alpha(0f)
                .setDuration(MiloMotion.QUICK_MS)
                .setInterpolator(MiloMotion.EASE_OUT)
                .withEndAction {
                    overlayRoot.removeView(card)
                }
                .start()
            floatingCard = null
            statusBadge = null
            if (pinned) {
                HapticsEngine.gestureDetent(overlayRoot)
                onPinnedSuccess(tile, dropSlot)
            } else {
                onDockFull()
            }
        } else {
            if (dropSlot == -2) {
                onDockFull()
            }
            val startX = card.translationX
            val startY = card.translationY
            returnAnimX?.stop()
            returnAnimY?.stop()
            returnAnimX = ChoreographerSpringAnimator(
                stiffness = 460f,
                dampingRatio = 0.86f,
                onUpdate = { x -> card.translationX = x },
            ).also { it.animateTo(startX, originScreenX) }

            returnAnimY = ChoreographerSpringAnimator(
                stiffness = 460f,
                dampingRatio = 0.86f,
                onUpdate = { y -> card.translationY = y },
                onSettle = {
                    overlayRoot.removeView(card)
                    if (floatingCard === card) {
                        floatingCard = null
                        statusBadge = null
                    }
                },
            ).also { it.animateTo(startY, originScreenY) }
        }
    }

    fun cancelImmediately() {
        val wasDragging = activeTile != null
        returnAnimX?.stop()
        returnAnimY?.stop()
        floatingCard?.let { overlayRoot.removeView(it) }
        floatingCard = null
        statusBadge = null
        activeTile = null
        currentSlot = -1
        dockView.setHoverSlot(-1)
        if (wasDragging) {
            onDragStateChanged?.invoke(false)
        }
    }
}
