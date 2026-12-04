package com.nexusai.app.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.nexusai.app.core.ActivityStatusView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.ActivityIndicatorState
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.DockBarItem
import com.nexusai.app.model.DockItemKind
import com.nexusai.app.model.ensureReadableAccentArgb
import com.nexusai.app.state.AppStore
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

internal data class BorderlessDockPillGeometry(
    val leftPx: Float,
    val widthPx: Float,
)

internal object BorderlessDockMath {
    // ChatGPT-calibrated bottom chrome proportions (measured 1:1 on 363dp viewport):
    // - Dock active pill: 46dp tall (inside 48dp touch track), 70dp max width, 9dp bottom clearance when navBottom=0
    // - Composer pill: 48dp collapsed height, 18dp horizontal inset (aligned 1:1 with dock track)
    // - Gap between composer bottom edge and dock active pill top: 10dp
    const val DOCK_HORIZONTAL_INSET_DP = 18f
    const val DOCK_CONTAINER_HEIGHT_DP = 48f
    const val DOCK_ACTIVE_PILL_HEIGHT_DP = 46f
    const val DOCK_ACTIVE_PILL_MAX_WIDTH_DP = 70f
    const val DOCK_ACTIVE_PILL_SLOT_INSET_DP = 5f
    const val DOCK_BOTTOM_MARGIN_NO_NAV_DP = 8f
    const val DOCK_BOTTOM_MARGIN_WITH_NAV_DP = 2f

    const val COMPOSER_HORIZONTAL_INSET_DP = 18f
    const val COMPOSER_WRAPPER_TOP_PAD_DP = 4f
    const val COMPOSER_WRAPPER_BOTTOM_PAD_DP = 6f
    const val COMPOSER_COLLAPSED_HEIGHT_DP = 48f
    const val COMPOSER_COLLAPSED_RADIUS_DP = 24f
    const val COMPOSER_EXPANDED_MIN_HEIGHT_DP = 90f
    const val COMPOSER_TO_DOCK_PILL_GAP_DP = 10f

    /**
     * Vertical lift (in px) applied to PrimaryBottomDockView above the bottom screen edge.
     * Ensures ~9dp visual clearance under the 46dp active pill on gesture-hidden screens
     * (navBottom == 0) while sitting snugly above system gesture bars when navBottom > 0.
     */
    fun computeDockBottomOffsetPx(navBottomPx: Int, density: Float): Float {
        val safeNav = navBottomPx.coerceAtLeast(0).toFloat()
        val extraDp = if (navBottomPx > 0) DOCK_BOTTOM_MARGIN_WITH_NAV_DP else DOCK_BOTTOM_MARGIN_NO_NAV_DP
        return safeNav + extraDp * density
    }

    /**
     * Vertical resting lift (in px) for a bottom-docked composer wrapper (both main Chat
     * and Docked Chief-of-Staff Bot chat) whose bottom padding is [wrapperBottomPadDp].
     * Places the composer pill's visual bottom edge exactly [COMPOSER_TO_DOCK_PILL_GAP_DP]
     * (10dp) above the dock active pill's top edge.
     */
    fun computeDockedComposerRestOffsetPx(
        navBottomPx: Int,
        density: Float,
        wrapperBottomPadDp: Float = COMPOSER_WRAPPER_BOTTOM_PAD_DP,
    ): Float {
        val dockBottomPx = computeDockBottomOffsetPx(navBottomPx, density)
        val pillTopFromDockBottomDp =
            (DOCK_CONTAINER_HEIGHT_DP + DOCK_ACTIVE_PILL_HEIGHT_DP) * 0.5f // 47dp
        val cardBottomFromDockBottomDp = pillTopFromDockBottomDp + COMPOSER_TO_DOCK_PILL_GAP_DP // 57dp
        return dockBottomPx + (cardBottomFromDockBottomDp - wrapperBottomPadDp) * density
    }

    /**
     * Vertical resting lift (in px) for a pushed (non-docked) chat composer wrapper.
     */
    fun computePushedComposerRestOffsetPx(navBottomPx: Int, density: Float): Float {
        val safeNav = navBottomPx.coerceAtLeast(0).toFloat()
        val extraDp = if (navBottomPx > 0) 2f else 4f
        return safeNav + extraDp * density
    }

    /**
     * Computes the centered, borderless active pill span with subtle kinetic horizontal
     * stretch while gliding across slots at 120Hz.
     */
    fun computeActivePillGeometry(
        progress: Float,
        trackWidthPx: Float,
        itemCount: Int,
        maxPillWidthPx: Float,
        slotInsetPx: Float,
    ): BorderlessDockPillGeometry {
        val safeCount = itemCount.coerceAtLeast(1)
        val safeTrack = trackWidthPx.coerceAtLeast(1f)
        val slotW = safeTrack / safeCount.toFloat()
        val clamped = progress.coerceIn(0f, (safeCount - 1).toFloat())
        val baseIdx = floor(clamped)
        val frac = (clamped - baseIdx).coerceIn(0f, 1f)
        val stretch = sin(PI.toFloat() * frac)

        val basePillW = min(
            (slotW - slotInsetPx * 2f).coerceAtLeast(slotW * 0.56f),
            maxPillWidthPx,
        ).coerceAtLeast(1f)
        val extraW = min(basePillW * 0.18f, slotW * 0.22f) * stretch
        val pillW = (basePillW + extraW).coerceAtMost(safeTrack)
        val centerX = (clamped + 0.5f) * slotW
        val left = (centerX - pillW * 0.5f).coerceIn(0f, (safeTrack - pillW).coerceAtLeast(0f))
        return BorderlessDockPillGeometry(leftPx = left, widthPx = pillW)
    }
}

/**
 * Borderless ChatGPT-inspired bottom navigation dock with 120Hz spring-gliding active pill
 * and full Tibo drag-and-drop pinning support.
 */
class PrimaryBottomDockView(
    context: Context,
    private val onItemClick: (DockBarItem) -> Unit,
    private val onPinnedItemLongPress: (DockBarItem) -> Unit,
) : FrameLayout(context) {

    private var hoverSlotIndex: Int = -1
    private var lastRenderedItemIds: List<String> = emptyList()
    private var lastActiveIndex: Int = 0
    private var pillProgress: Float = 0f
    private var hasInitializedPill: Boolean = false

    var surfaceBackdropColor: Int = AppStore.palette.bgChat
        set(value) {
            if (field != value) {
                field = value
                render()
            }
        }

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillRect = RectF()
    private val pressReleaseInterpolator = DecelerateInterpolator(1.6f)

    private val pillSpring = ChoreographerSpringAnimator(
        stiffness = 540f,
        dampingRatio = 0.87f,
        onUpdate = { pos ->
            pillProgress = pos / 1000f
            dockContainer.invalidate()
        },
        onSettle = {
            pillProgress = lastActiveIndex.toFloat()
            dockContainer.invalidate()
        },
    )

    private val dockContainer = object : LinearLayout(context) {
        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setWillNotDraw(false)
            clipChildren = false
            clipToPadding = false
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val count = AppStore.dockItems.size
            if (hoverSlotIndex >= 0 || count <= 0 || width <= 0 || height <= 0) return

            val geom = BorderlessDockMath.computeActivePillGeometry(
                progress = pillProgress,
                trackWidthPx = width.toFloat(),
                itemCount = count,
                maxPillWidthPx = dpF(BorderlessDockMath.DOCK_ACTIVE_PILL_MAX_WIDTH_DP),
                slotInsetPx = dpF(BorderlessDockMath.DOCK_ACTIVE_PILL_SLOT_INSET_DP),
            )
            val pillH = min(
                dpF(BorderlessDockMath.DOCK_ACTIVE_PILL_HEIGHT_DP),
                height.toFloat() - dpF(2f),
            ).coerceAtLeast(dpF(36f))
            val top = (height.toFloat() - pillH) * 0.5f
            val radius = pillH * 0.5f
            pillRect.set(geom.leftPx, top, geom.leftPx + geom.widthPx, top + pillH)
            canvas.drawRoundRect(pillRect, radius, radius, pillPaint)
        }
    }

    init {
        clipChildren = false
        clipToPadding = false
        val hInset = dp(BorderlessDockMath.DOCK_HORIZONTAL_INSET_DP)
        setPadding(hInset, 0, hInset, 0)
        addView(
            dockContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(BorderlessDockMath.DOCK_CONTAINER_HEIGHT_DP)),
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

    fun setHoverSlot(slotIndex: Int) {
        if (hoverSlotIndex != slotIndex) {
            if (slotIndex >= 0) {
                HapticsEngine.menuHoverTick(this)
            }
            hoverSlotIndex = slotIndex
            render()
        }
    }

    private fun resolveActivePillTint(isDark: Boolean): Int =
        if (isDark) 0x18FFFFFF else 0x0C000000

    private fun resolveOpaqueHaloColor(isActive: Boolean, isDark: Boolean): Int {
        val base = surfaceBackdropColor or 0xFF000000.toInt()
        if (!isActive) return base
        return ColorUtils.compositeColors(resolveActivePillTint(isDark), base)
    }

    fun render() {
        val p = AppStore.palette
        val pillTint = resolveActivePillTint(p.isDark)
        pillPaint.color = pillTint

        // Completely borderless at rest; subtle borderless drop guide only during Tibo drag hover
        dockContainer.background = if (hoverSlotIndex >= 0) {
            roundedBg(
                fillColor = ColorUtils.setAlphaComponent(p.textPrimary, if (p.isDark) 16 else 10),
                radiusPx = dpF(BorderlessDockMath.DOCK_CONTAINER_HEIGHT_DP * 0.5f),
            )
        } else {
            null
        }

        val items = AppStore.dockItems
        val activeId = AppStore.activeDockId
        val activeIdx = items.indexOfFirst { it.id == activeId }.coerceAtLeast(0)
        val itemIds = items.map { it.id }
        val sameTopology = itemIds == lastRenderedItemIds

        if (!hasInitializedPill || !sameTopology || hoverSlotIndex >= 0 || dockContainer.width <= 0) {
            pillSpring.stop()
            pillProgress = activeIdx.toFloat()
            hasInitializedPill = true
        } else if (activeIdx != lastActiveIndex) {
            pillSpring.animateTo(pillProgress * 1000f, activeIdx * 1000f)
        }
        lastRenderedItemIds = itemIds
        lastActiveIndex = activeIdx

        dockContainer.removeAllViews()
        items.forEachIndexed { index, item ->
            if (hoverSlotIndex == index) {
                dockContainer.addView(buildDropPlaceholder())
            }
            dockContainer.addView(buildTabView(item, item.id == activeId))
        }
        if (hoverSlotIndex >= items.size) {
            dockContainer.addView(buildDropPlaceholder())
        }
        dockContainer.invalidate()
    }

    private fun buildDropPlaceholder(): View {
        val p = AppStore.palette
        return FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(dp(3f), dp(4f), dp(3f), dp(4f))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            background = roundedBg(
                fillColor = resolveActivePillTint(p.isDark),
                radiusPx = dpF(22f),
            )
            addView(
                ImageView(context).apply {
                    setImageDrawable(AppIconDrawable(AppIcon.PLUS, p.textPrimary, dpF(2f)))
                },
                LayoutParams(dp(20f), dp(20f), Gravity.CENTER),
            )
        }
    }

    private fun buildTabView(item: DockBarItem, isActive: Boolean): View {
        val p = AppStore.palette
        val isChiefFeature = item.kind == DockItemKind.PINNED_FEATURE && item.targetId == "feat_chief"
        val readableAccent = ensureReadableAccentArgb(item.accentColor, p.isDark)
        val inactiveIconTint = if (p.isDark) 0xFF8F94A3.toInt() else 0xFF555966.toInt()
        val tintColor = if (isActive) {
            if (item.isCore || isChiefFeature) p.textPrimary else readableAccent
        } else {
            inactiveIconTint
        }
        val effectiveBadgeCount = if (isChiefFeature) AppStore.chiefUnreadCount() else item.badgeCount
        val title = MiloL10n.localize(item.title)
        val haloColor = resolveOpaqueHaloColor(isActive && hoverSlotIndex < 0, p.isDark)

        val iconHolder = FrameLayout(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            layoutParams = LayoutParams(dp(30f), dp(26f), Gravity.CENTER)
        }

        val itemRoot = object : FrameLayout(context) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        iconHolder.animate().cancel()
                        iconHolder.animate()
                            .scaleX(0.88f)
                            .scaleY(0.88f)
                            .setDuration(75L)
                            .start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        iconHolder.animate().cancel()
                        iconHolder.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(150L)
                            .setInterpolator(pressReleaseInterpolator)
                            .start()
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            isFocusable = true
            isSelected = isActive
            contentDescription = if (effectiveBadgeCount > 0) {
                L("$title，$effectiveBadgeCount 条未读", "$title, $effectiveBadgeCount unread")
            } else {
                title
            }
            background = null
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

        val iconSize = if (isActive) dp(21.5f) else dp(20.5f)
        val iconView = if (isChiefFeature) {
            val (chiefStyle, chiefColor) = AppStore.chiefAvatarStyleAndColor()
            ImageView(context).apply {
                layoutParams = LayoutParams(iconSize, iconSize, Gravity.CENTER)
                scaleType = ImageView.ScaleType.FIT_XY
                alpha = if (isActive) 1f else 0.78f
                setImageDrawable(
                    BotAvatarDrawable(chiefStyle, chiefColor).apply {
                        compactReadabilityBoost = true
                    },
                )
            }
        } else {
            ImageView(context).apply {
                layoutParams = LayoutParams(iconSize, iconSize, Gravity.CENTER)
                setImageDrawable(AppIconDrawable(item.icon, tintColor, dpF(if (isActive) 2.15f else 1.75f)))
            }
        }
        iconHolder.addView(iconView)

        if (effectiveBadgeCount > 0) {
            iconHolder.addView(
                View(context).apply {
                    background = roundedBg(p.danger, dpF(4.5f), dp(1f), haloColor)
                },
                LayoutParams(dp(9f), dp(9f), Gravity.TOP or Gravity.END),
            )
        } else if (isChiefFeature) {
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
                        bind(act, p, showHaloBorder = true, haloColor = haloColor)
                    },
                    LayoutParams(badgeSize, badgeSize, Gravity.TOP or Gravity.END),
                )
            }
        } else if (item.kind == DockItemKind.PINNED_PROJECT) {
            val projState = AppStore.projectActivityState(item.targetId)
            if (projState != ActivityIndicatorState.NONE) {
                val badgeSize = if (projState == ActivityIndicatorState.RUNNING) dp(10.5f) else dp(8.5f)
                iconHolder.addView(
                    ActivityStatusView(context).apply {
                        bind(projState, p, showHaloBorder = true, haloColor = haloColor)
                    },
                    LayoutParams(badgeSize, badgeSize, Gravity.TOP or Gravity.END),
                )
            }
        }

        itemRoot.addView(iconHolder)
        return itemRoot
    }

    override fun onDetachedFromWindow() {
        pillSpring.stop()
        super.onDetachedFromWindow()
    }
}
