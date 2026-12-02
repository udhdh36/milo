package com.nexusai.app.ui.components

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.nexusai.app.core.ActivityStatusView
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ActivityIndicatorState
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.DockBarItem
import com.nexusai.app.model.DockItemKind
import com.nexusai.app.model.ensureReadableAccentArgb
import com.nexusai.app.state.AppStore

/**
 * Floating frosted-style pill bottom dock supporting Tibo drag-and-drop pinning.
 */
class PrimaryBottomDockView(
    context: Context,
    private val onItemClick: (DockBarItem) -> Unit,
    private val onPinnedItemLongPress: (DockBarItem) -> Unit,
) : FrameLayout(context) {

    private val dockContainer = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(5f), dp(5f), dp(5f), dp(5f))
    }

    private var hoverSlotIndex: Int = -1
    private var hoverTitle: String = ""

    init {
        setPadding(dp(20f), dp(4f), dp(20f), dp(10f))
        applySoftShadow(dockContainer, 10f)
        addView(
            dockContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(58f)),
        )
        render()
    }

    fun getDockScreenRect(outRect: IntArray) {
        val loc = IntArray(2)
        dockContainer.getLocationOnScreen(loc)
        outRect[0] = loc[0]
        outRect[1] = loc[1]
        outRect[2] = loc[0] + dockContainer.width
        outRect[3] = loc[1] + dockContainer.height
    }

    fun setHoverSlot(slotIndex: Int, title: String = "") {
        if (hoverSlotIndex != slotIndex || hoverTitle != title) {
            if (slotIndex >= 0 && slotIndex != hoverSlotIndex) {
                HapticsEngine.menuHoverTick(this)
            }
            hoverSlotIndex = slotIndex
            hoverTitle = title
            render()
        }
    }

    fun render() {
        val p = AppStore.palette
        dockContainer.background = roundedBg(
            fillColor = p.dockBg,
            radiusPx = dpF(29f),
            strokeWidthPx = dp(0.75f).coerceAtLeast(1),
            strokeColor = if (hoverSlotIndex >= 0) p.textPrimary else p.dockBorder,
        )

        dockContainer.removeAllViews()
        val items = AppStore.dockItems
        val activeId = AppStore.activeDockId

        items.forEachIndexed { index, item ->
            if (hoverSlotIndex == index) {
                dockContainer.addView(buildDropPlaceholder())
            }
            dockContainer.addView(buildTabView(item, item.id == activeId))
        }
        if (hoverSlotIndex >= items.size) {
            dockContainer.addView(buildDropPlaceholder())
        }
    }

    private fun buildDropPlaceholder(): View {
        val p = AppStore.palette
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(dp(2f), dp(1f), dp(2f), dp(1f))
            }
            background = roundedBg(
                fillColor = p.dockActivePill,
                radiusPx = dpF(24f),
                strokeWidthPx = dp(1f),
                strokeColor = p.borderStrong,
            )
            addView(
                TextView(context).apply {
                    text = if (hoverTitle.isNotEmpty()) "+ $hoverTitle" else "+ 放入"
                    textSize = 11f
                    typeface = fontMedium
                    setTextColor(p.textPrimary)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
        }
    }

    private fun buildTabView(item: DockBarItem, isActive: Boolean): View {
        val p = AppStore.palette
        val readableAccent = ensureReadableAccentArgb(item.accentColor, p.isDark)
        val tintColor = if (isActive) {
            if (item.isCore) p.textPrimary else readableAccent
        } else {
            p.textMuted
        }

        val itemRoot = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(dp(2f), 0, dp(2f), 0)
            }
            background = if (isActive) {
                roundedBg(fillColor = p.dockActivePill, radiusPx = dpF(24f))
            } else {
                null
            }
            setOnClickListener {
                HapticsEngine.selectionTick(it)
                onItemClick(item)
            }
            if (!item.isCore) {
                setOnLongClickListener {
                    HapticsEngine.destructiveWarning(it)
                    onPinnedItemLongPress(item)
                    true
                }
            }
        }

        val contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        val iconHolder = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28f), dp(22f))
        }

        val iconView = ImageView(context).apply {
            layoutParams = LayoutParams(dp(19f), dp(19f), Gravity.CENTER)
            setImageDrawable(AppIconDrawable(item.icon, tintColor, dpF(if (isActive) 2.0f else 1.75f)))
        }
        iconHolder.addView(iconView)

        val effectiveBadgeCount = if (item.kind == DockItemKind.PINNED_FEATURE && item.targetId == "feat_chief") {
            AppStore.chiefUnreadCount()
        } else {
            item.badgeCount
        }
        if (effectiveBadgeCount > 0) {
            val badge = TextView(context).apply {
                text = if (effectiveBadgeCount > 99) "99" else effectiveBadgeCount.toString()
                textSize = 9f
                typeface = fontMedium
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.CENTER
                minWidth = dp(14f)
                setPadding(dp(3.5f), 0, dp(3.5f), 0)
                background = roundedBg(p.danger, dpF(7f), dp(1f), p.bgSurface)
            }
            iconHolder.addView(
                badge,
                LayoutParams(LayoutParams.WRAP_CONTENT, dp(14f), Gravity.TOP or Gravity.END),
            )
        } else if (item.kind == DockItemKind.PINNED_FEATURE && item.targetId == "feat_chief") {
            val chiefState = AppStore.chiefRunState()
            val act = when (chiefState) {
                BotRunState.RUNNING -> ActivityIndicatorState.RUNNING
                BotRunState.APPROVAL_PAUSED, BotRunState.QUESTION_PENDING, BotRunState.TAKEOVER_REQUIRED -> ActivityIndicatorState.COMPLETED_DOT
                else -> ActivityIndicatorState.NONE
            }
            if (act != ActivityIndicatorState.NONE) {
                val badgeSize = if (act == ActivityIndicatorState.RUNNING) dp(10.5f) else dp(8.5f)
                iconHolder.addView(
                    ActivityStatusView(context).apply {
                        bind(act, p, showHaloBorder = true, haloColor = p.dockBg)
                    },
                    LayoutParams(badgeSize, badgeSize, Gravity.TOP or Gravity.END),
                )
            } else {
                val dot = View(context).apply {
                    background = roundedBg(readableAccent, dpF(2.5f))
                }
                iconHolder.addView(
                    dot,
                    LayoutParams(dp(5f), dp(5f), Gravity.TOP or Gravity.END),
                )
            }
        } else if (item.kind == DockItemKind.PINNED_PROJECT) {
            val projState = AppStore.projectActivityState(item.targetId)
            if (projState != ActivityIndicatorState.NONE) {
                val badgeSize = if (projState == ActivityIndicatorState.RUNNING) dp(10.5f) else dp(8.5f)
                iconHolder.addView(
                    ActivityStatusView(context).apply {
                        bind(projState, p, showHaloBorder = true, haloColor = p.dockBg)
                    },
                    LayoutParams(badgeSize, badgeSize, Gravity.TOP or Gravity.END),
                )
            } else {
                val dot = View(context).apply {
                    background = roundedBg(readableAccent, dpF(2.5f))
                }
                iconHolder.addView(
                    dot,
                    LayoutParams(dp(5f), dp(5f), Gravity.TOP or Gravity.END),
                )
            }
        } else if (!item.isCore) {
            val dot = View(context).apply {
                background = roundedBg(readableAccent, dpF(2.5f))
            }
            iconHolder.addView(
                dot,
                LayoutParams(dp(5f), dp(5f), Gravity.TOP or Gravity.END),
            )
        }

        val label = TextView(context).apply {
            text = item.title
            textSize = 10.5f
            typeface = if (isActive) fontMedium else fontRegular
            setTextColor(tintColor)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(2f), dp(1f), dp(2f), 0)
        }

        contentCol.addView(iconHolder)
        contentCol.addView(label)
        itemRoot.addView(contentCol)
        return itemRoot
    }
}
