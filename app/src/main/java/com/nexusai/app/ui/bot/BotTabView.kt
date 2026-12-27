package com.nexusai.app.ui.bot

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.BotAvatarMood
import com.nexusai.app.core.BotAvatarMotionEngine
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.setMiloLongClickListener
import com.nexusai.app.core.L
import com.nexusai.app.core.LiquidGlassFrameLayout
import com.nexusai.app.core.LiquidGlassLinearLayout
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.MiloMotion
import com.nexusai.app.core.MiloRadius
import com.nexusai.app.core.MiloTypography
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.PinyinIndexer
import com.nexusai.app.core.applyLiquidGlass
import com.nexusai.app.core.applyPressFeedback
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.clearPressSelectionImmediate
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fadeOutPressSelection
import com.nexusai.app.core.latchPressSelection
import com.nexusai.app.core.setPressSelectionFraction
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.makeDivider
import com.nexusai.app.core.roundedBg
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotListFilter
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.BotSubTab
import com.nexusai.app.model.MiniProgramItem
import com.nexusai.app.model.MiniProgramScheme
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.ChatScrollMath
import com.nexusai.app.ui.chat.TopFadeScrimView
import com.nexusai.app.ui.components.AnchoredPopover
import com.nexusai.app.ui.components.MonochromeDialog
import com.nexusai.app.ui.components.PullDownRevealLayout
import com.nexusai.app.ui.miniprogram.localizedName
import java.util.WeakHashMap
import kotlin.math.abs
import com.nexusai.app.ui.components.MiloToast

internal data class BotTopBarSegmentedBounds(
    val leftPx: Int,
    val widthPx: Int,
)

internal object BotTopBarMath {
    /**
     * Computes collision-free horizontal bounds for the Bot top-bar segmented control when the
     * left side hosts the circular drawer button and the right side hosts [Search + Plus].
     * Centers the capsule horizontally whenever room allows, and otherwise shifts/shrinks smoothly
     * inside [leftReservedPx + minGapPx, contentWidthPx - rightReservedPx - minGapPx].
     */
    fun computeSegmentedBounds(
        contentWidthPx: Int,
        leftReservedPx: Int,
        rightReservedPx: Int,
        preferredWidthPx: Int,
        minGapPx: Int,
    ): BotTopBarSegmentedBounds {
        val safeContent = contentWidthPx.coerceAtLeast(0)
        val minLeft = (leftReservedPx + minGapPx).coerceIn(0, safeContent)
        val maxRight = (safeContent - rightReservedPx - minGapPx).coerceIn(minLeft, safeContent)
        val availWidth = (maxRight - minLeft).coerceAtLeast(0)
        val segWidth = preferredWidthPx.coerceIn(0, availWidth)
        val idealLeft = (safeContent - segWidth) / 2
        val maxLeft = (maxRight - segWidth).coerceAtLeast(minLeft)
        val clampedLeft = idealLeft.coerceIn(minLeft, maxLeft)
        return BotTopBarSegmentedBounds(leftPx = clampedLeft, widthPx = segWidth)
    }
}

/**
 * Tab 2: Quiet Luxury Agentic IM Workspace.
 * - Floating Liquid Glass [ Sidebar | 消息 · 联系人 | 搜索 + ] top bar synchronized with PullDownRevealLayout so mini-programs are never occluded
 * - WeChat-style A-Z / # Pinyin-sorted Contacts directory with fast vertical alphabet sidebar + floating letter HUD
 * - Codex-generated designer-toy vinyl BotAvatarDrawable across messages, group mosaics, and contacts
 */
class BotTabView(
    context: Context,
    private val onOpenDrawer: () -> Unit = {},
    private val onOpenBotChat: (String) -> Unit,
    private val onOpenBotConversation: (String) -> Unit,
    private val onOpenBotProfile: (String) -> Unit,
    private val onLaunchMiniProgram: (MiniProgramItem) -> Unit,
) : FrameLayout(context) {

    private var isSearchExpanded = false
    val isSearchBarExpanded: Boolean get() = isSearchExpanded
    private var currentPageProgress = 0f
    private var springTargetProgress = 0f
    private var isDraggingPager = false
    private var pagerLayersActive = false
    private var topSafeInsetPx = 0
    private var bottomSafeInsetPx = 0
    private var latchedConvId: String? = null
    private var latchedContactId: String? = null
    var onPageBackgroundChanged: ((Int) -> Unit)? = null

    fun setLatchedSelectionProgress(fraction: Float) {
        if (latchedConvId != null) {
            for (i in 0 until msgRecycler.childCount) {
                val child = msgRecycler.getChildAt(i)
                val dr = child?.foreground as? com.nexusai.app.core.MiloPressRippleDrawable
                if (dr != null && (dr.isSelectionActive || fraction > 0.004f)) {
                    val holder = msgRecycler.getChildViewHolder(child)
                    if (holder is MessagesFeedAdapter.ConvHolder && holder.boundConvId == latchedConvId) {
                        child.setPressSelectionFraction(fraction)
                    }
                }
            }
        }
        if (latchedContactId != null) {
            for (i in 0 until contactsRecycler.childCount) {
                val child = contactsRecycler.getChildAt(i)
                val holder = child?.let { contactsRecycler.getChildViewHolder(it) }
                val matches = when (holder) {
                    is ContactsAdapter.ContactRowHolder -> holder.boundContactKey == latchedContactId
                    is ContactsAdapter.ActionEntryHolder -> holder.boundActionKey == latchedContactId
                    else -> false
                }
                if (matches) {
                    child.setPressSelectionFraction(fraction)
                }
            }
        }
    }

    fun clearLatchedSelection() {
        latchedConvId = null
        latchedContactId = null
        for (i in 0 until msgRecycler.childCount) {
            msgRecycler.getChildAt(i)?.clearPressSelectionImmediate()
        }
        for (i in 0 until contactsRecycler.childCount) {
            contactsRecycler.getChildAt(i)?.clearPressSelectionImmediate()
        }
    }

    fun fadeOutLatchedSelection(
        durationMs: Long = MiloMotion.SELECTION_FADE_OUT_MS,
        startDelayMs: Long = 0L,
    ) {
        latchedConvId = null
        latchedContactId = null
        for (i in 0 until msgRecycler.childCount) {
            msgRecycler.getChildAt(i)?.fadeOutPressSelection(durationMs, startDelayMs)
        }
        for (i in 0 until contactsRecycler.childCount) {
            contactsRecycler.getChildAt(i)?.fadeOutPressSelection(durationMs, startDelayMs)
        }
    }
    var onDarkShelfVisibilityChanged: (() -> Unit)? = null
    var onSearchExpandedChanged: ((Boolean) -> Unit)? = null
    val isDarkShelfOpen: Boolean get() = pullRevealLayout.isDarkShelfVisible
    private var lastDarkShelfVisible = false
    private var lastMiniShelfSig = ""
    private var lastChromeSig = Long.MIN_VALUE
    private var contactsDirty = true

    private val pagerSpring = ChoreographerSpringAnimator(
        stiffness = 440f,
        dampingRatio = 0.94f,
        onUpdate = { pos ->
            applyPageProgress(pos / 1000f, notifyPill = true)
        },
        onSettle = {
            applyPageSettled(springTargetProgress, notifyPill = true)
        },
    )

    // Floating Liquid Glass Top Chrome
    private val topScrim = TopFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
    }
    private val floatingTopBar = object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val contentW = (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0)
            if (contentW > 0 && segmentedTabs.visibility != View.GONE) {
                val leftReserved = drawerBtn.measuredWidth.takeIf { it > 0 } ?: dp(40f)
                val rightReserved = topRightActionsRow.measuredWidth.takeIf { it > 0 } ?: dp(86f)
                val bounds = BotTopBarMath.computeSegmentedBounds(
                    contentWidthPx = contentW,
                    leftReservedPx = leftReserved,
                    rightReservedPx = rightReserved,
                    preferredWidthPx = dp(172f),
                    minGapPx = dp(8f),
                )
                val targetH = dp(40f)
                segmentedTabs.measure(
                    MeasureSpec.makeMeasureSpec(bounds.widthPx, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY),
                )
            }
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            if (segmentedTabs.visibility == View.GONE) return
            val contentW = (right - left - paddingLeft - paddingRight).coerceAtLeast(0)
            val contentH = (bottom - top - paddingTop - paddingBottom).coerceAtLeast(0)
            val leftReserved = drawerBtn.measuredWidth.takeIf { it > 0 } ?: dp(40f)
            val rightReserved = topRightActionsRow.measuredWidth.takeIf { it > 0 } ?: dp(86f)
            val bounds = BotTopBarMath.computeSegmentedBounds(
                contentWidthPx = contentW,
                leftReservedPx = leftReserved,
                rightReservedPx = rightReserved,
                preferredWidthPx = dp(172f),
                minGapPx = dp(8f),
            )
            val segL = paddingLeft + bounds.leftPx
            val segH = segmentedTabs.measuredHeight.coerceAtLeast(dp(40f))
            val segT = paddingTop + ((contentH - segH) / 2).coerceAtLeast(0)
            segmentedTabs.layout(segL, segT, segL + bounds.widthPx, segT + segH)
        }
    }.apply {
        setPadding(dp(14f), dp(8f), dp(14f), dp(6f))
        clipChildren = false
        clipToPadding = false
    }
    private val drawerBtn = LiquidGlassFrameLayout(context)
    private val drawerIcon = ImageView(context)
    private val segmentedTabs = LiquidSegmentedTabsView(context) { subTab ->
        AppStore.selectBotSubTab(subTab)
    }
    private val topRightActionsRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val searchBtn = LiquidGlassFrameLayout(context)
    private val searchIcon = ImageView(context)
    private val plusBtn = LiquidGlassFrameLayout(context)
    private val plusIcon = ImageView(context)

    // Inline Search Bar over top chrome
    private val inlineSearchBar = LiquidGlassLinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12f), 0, dp(8f), 0)
        visibility = View.GONE
    }
    private val inlineSearchIcon = ImageView(context)
    private val inlineSearchInput = EditText(context).apply {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            isAutoHandwritingEnabled = false
        }
        hint = L("搜索消息、联系人或技能…", "Search messages, contacts, or skills…")
        textSize = 13.5f
        typeface = fontRegular
        background = null
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setPadding(0, 0, 0, 0)
    }
    private val inlineSearchClose = ImageView(context).apply {
        setPadding(dp(11f), dp(11f), dp(11f), dp(11f))
    }

    // Horizontal 120Hz Swipe Pager between 消息 (0f) & 联系人 (1f)
    private val pagerContainer = SubTabSwipePager(context)

    // Sub-screen A: 消息 (PullDownReveal + RecyclerView)
    private val pullRevealLayout = PullDownRevealLayout(context)
    private val miniProgramShelfView = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(14f), dp(16f), dp(16f))
    }
    private val msgRecycler = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        itemAnimator = null
        clipToPadding = false
        setPadding(0, dp(60f), 0, dp(24f))
    }
    private val msgAdapter = MessagesFeedAdapter()

    // Sub-screen B: 联系人 (WeChat A-Z Directory + Fast Index Sidebar)
    private val contactsContainer = FrameLayout(context)
    private val contactsRecycler = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        itemAnimator = null
        clipToPadding = false
        setPadding(0, dp(60f), 0, dp(24f))
    }
    private val contactsAdapter = ContactsAdapter()
    private val alphabetBar = AlphabetSideBarView(context) { letter ->
        onAlphabetLetterSelected(letter)
    }
    private val letterHudView = TextView(context).apply {
        textSize = 22f
        typeface = fontSemibold
        gravity = Gravity.CENTER
        visibility = View.GONE
    }

    init {
        drawerBtn.addView(drawerIcon, LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
        drawerBtn.setOnClickListener {
            if (pullRevealLayout.isOpen) pullRevealLayout.close(false)
            onOpenDrawer()
        }

        searchBtn.addView(searchIcon, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        searchBtn.setOnClickListener {
            toggleSearch(true)
        }

        plusBtn.addView(plusIcon, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        plusBtn.setOnClickListener { btn ->
            showTopPlusPopover(btn)
        }

        topRightActionsRow.addView(searchBtn, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        topRightActionsRow.addView(
            plusBtn,
            LinearLayout.LayoutParams(dp(40f), dp(40f)).apply {
                marginStart = dp(6f)
            },
        )

        floatingTopBar.addView(drawerBtn, LayoutParams(dp(40f), dp(40f), Gravity.START or Gravity.CENTER_VERTICAL))
        floatingTopBar.addView(segmentedTabs, LayoutParams(dp(172f), dp(40f), Gravity.CENTER))
        floatingTopBar.addView(
            topRightActionsRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(40f), Gravity.END or Gravity.CENTER_VERTICAL),
        )

        inlineSearchBar.addView(inlineSearchIcon, LinearLayout.LayoutParams(dp(15f), dp(15f)).apply { marginEnd = dp(8f) })
        inlineSearchBar.addView(inlineSearchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        inlineSearchBar.addView(inlineSearchClose, LinearLayout.LayoutParams(dp(44f), dp(40f)))
        inlineSearchInput.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    AppStore.setBotSearchQuery(s?.toString().orEmpty())
                }
            },
        )
        inlineSearchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                true
            } else {
                false
            }
        }
        inlineSearchClose.setOnClickListener {
            toggleSearch(false)
        }
        floatingTopBar.addView(
            inlineSearchBar,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(40f), Gravity.CENTER_VERTICAL),
        )

        msgRecycler.adapter = msgAdapter
        pullRevealLayout.hintIdleText = L("下拉打开小程序", "Pull down for mini apps")
        pullRevealLayout.hintReadyText = L("松手打开小程序", "Release to open mini apps")
        pullRevealLayout.onOffsetChanged = { offsetPx, _ ->
            if (!isDraggingPager &&
                !pagerSpring.isRunning &&
                currentPageProgress < 0.01f &&
                AppStore.activeBotSubTab == BotSubTab.MESSAGES
            ) {
                floatingTopBar.translationY = offsetPx
                topScrim.translationY = offsetPx
            }
            val darkVis = pullRevealLayout.isDarkShelfVisible
            if (darkVis != lastDarkShelfVisible) {
                lastDarkShelfVisible = darkVis
                onDarkShelfVisibilityChanged?.invoke()
            }
        }
        pullRevealLayout.onOpenStateChanged = {
            lastDarkShelfVisible = pullRevealLayout.isDarkShelfVisible
            onDarkShelfVisibilityChanged?.invoke()
        }
        pullRevealLayout.setRevealContent(miniProgramShelfView)
        pullRevealLayout.setContent(msgRecycler) { msgRecycler }

        contactsRecycler.adapter = contactsAdapter
        contactsContainer.addView(contactsRecycler, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        contactsContainer.addView(
            alphabetBar,
            LayoutParams(dp(22f), LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                topMargin = dp(48f)
                bottomMargin = dp(12f)
                marginEnd = dp(2f)
            },
        )
        contactsContainer.addView(
            letterHudView,
            LayoutParams(dp(54f), dp(54f), Gravity.CENTER),
        )

        pagerContainer.addView(pullRevealLayout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        pagerContainer.addView(contactsContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(pagerContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(topScrim, LayoutParams(LayoutParams.MATCH_PARENT, dp(128f), Gravity.TOP))
        addView(floatingTopBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        render()
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            pullRevealLayout.topSafeInsetPx = topPx
            floatingTopBar.setPadding(dp(14f), topPx + dp(8f), dp(14f), dp(6f))
            (topScrim.layoutParams as? LayoutParams)?.let { lp ->
                val targetH = topPx + dp(124f)
                if (lp.height != targetH) {
                    lp.height = targetH
                    topScrim.layoutParams = lp
                }
            }
            (alphabetBar.layoutParams as? LayoutParams)?.let { lp ->
                val targetTop = topPx + dp(48f)
                if (lp.topMargin != targetTop) {
                    lp.topMargin = targetTop
                    alphabetBar.layoutParams = lp
                }
            }
            applyListPaddings()
        }
    }

    fun updateBottomSafeInset(bottomPx: Int) {
        if (bottomSafeInsetPx != bottomPx) {
            bottomSafeInsetPx = bottomPx
            applyListPaddings()
        }
    }

    private fun applyListPaddings() {
        val topPad = topSafeInsetPx + dp(60f)
        val bottomPad = bottomSafeInsetPx.coerceAtLeast(dp(24f))
        msgRecycler.setPadding(0, topPad, 0, bottomPad)
        contactsRecycler.setPadding(0, topPad, 0, bottomPad)
        miniProgramShelfView.setPadding(dp(16f), topSafeInsetPx + dp(14f), dp(16f), dp(16f))
    }

    fun closePullShelfIfOpen(): Boolean {
        if (pullRevealLayout.isOpen) {
            pullRevealLayout.close(true)
            return true
        }
        if (isSearchExpanded) {
            toggleSearch(false)
            return true
        }
        return false
    }

    private fun onAlphabetLetterSelected(letter: String?) {
        if (letter == null) {
            letterHudView.visibility = View.GONE
            return
        }
        val p = AppStore.palette
        letterHudView.text = letter
        letterHudView.setTextColor(p.bgSurface)
        letterHudView.background = roundedBg(ColorUtils.setAlphaComponent(p.textPrimary, 215), dpF(14f))
        letterHudView.visibility = View.VISIBLE

        val pos = contactsAdapter.positionForLetter(letter)
        if (pos >= 0) {
            (contactsRecycler.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(pos, dp(16f))
        }
    }

    private fun toggleSearch(open: Boolean) {
        isSearchExpanded = open
        inlineSearchBar.animate().cancel()
        val animate = ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (open) {
            drawerBtn.visibility = View.INVISIBLE
            segmentedTabs.visibility = View.INVISIBLE
            topRightActionsRow.visibility = View.INVISIBLE
            inlineSearchBar.visibility = View.VISIBLE
            if (animate) {
                inlineSearchBar.alpha = 0f
                inlineSearchBar.translationY = -dpF(8f)
                inlineSearchBar.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(MiloMotion.STANDARD_MS)
                    .setInterpolator(MiloMotion.EASE_OUT)
                    .withEndAction(null)
                    .start()
            } else {
                inlineSearchBar.alpha = 1f
                inlineSearchBar.translationY = 0f
            }
            inlineSearchInput.requestFocus()
            imm?.showSoftInput(inlineSearchInput, InputMethodManager.SHOW_IMPLICIT)
        } else {
            inlineSearchInput.setText("")
            inlineSearchInput.clearFocus()
            AppStore.setBotSearchQuery("")
            imm?.hideSoftInputFromWindow(inlineSearchInput.windowToken, 0)
            drawerBtn.visibility = View.VISIBLE
            segmentedTabs.visibility = View.VISIBLE
            topRightActionsRow.visibility = View.VISIBLE
            if (animate && inlineSearchBar.visibility == View.VISIBLE) {
                inlineSearchBar.animate()
                    .alpha(0f)
                    .translationY(-dpF(8f))
                    .setDuration(MiloMotion.STANDARD_MS)
                    .setInterpolator(MiloMotion.EASE_OUT)
                    .withEndAction {
                        if (!isSearchExpanded) {
                            inlineSearchBar.visibility = View.GONE
                            inlineSearchBar.alpha = 1f
                            inlineSearchBar.translationY = 0f
                        }
                    }
                    .start()
            } else {
                inlineSearchBar.visibility = View.GONE
                inlineSearchBar.alpha = 1f
                inlineSearchBar.translationY = 0f
            }
        }
        onSearchExpandedChanged?.invoke(open)
    }

    private fun showTopPlusPopover(anchor: View) {
        val p = AppStore.palette
        AnchoredPopover.show(context, anchor, preferredWidthDp = 214f) { dismiss ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                background = roundedBg(p.bgSurface, dpF(MiloRadius.LG), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 14f, p.isDark)
            }
            fun addItem(icon: AppIcon, title: String, onTap: () -> Unit) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(11f), dp(10.5f), dp(11f), dp(10.5f))
                    background = roundedBg(Color.TRANSPARENT, dpF(12f))
                    applyPressFeedback(p, cornerRadiusDp = 12f)
                    setOnClickListener {
                        dismiss()
                        onTap()
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(10f) }
                        setImageDrawable(AppIconDrawable(icon, p.textPrimary, dpF(1.85f)))
                    },
                )
                row.addView(
                    TextView(context).apply {
                        text = title
                        textSize = 15f
                        typeface = fontMedium
                        setTextColor(p.textPrimary)
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                card.addView(row)
            }

            addItem(AppIcon.BOT, L("创建助手", "New Bot")) {
                AppStore.openCreateBotPage()
            }
            addItem(AppIcon.USERS, L("创建群聊", "New Group")) {
                AppStore.openCreateGroupPage()
            }

            card.addView(
                makeDivider(context, p.border),
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1f)).apply {
                    setMargins(dp(8f), dp(4f), dp(8f), dp(6f))
                },
            )
            card.addView(
                TextView(context).apply {
                    text = L("消息视图筛选", "Filter Messages")
                    textSize = 11f
                    typeface = fontMedium
                    setTextColor(p.textMuted)
                    setPadding(dp(10f), dp(2f), dp(10f), dp(5f))
                },
            )
            val filterRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6f), 0, dp(6f), dp(2f))
            }
            BotListFilter.entries.forEach { f ->
                val isSel = f == AppStore.botListFilter
                filterRow.addView(
                    TextView(context).apply {
                        text = if (f == BotListFilter.ALL) L("全部", "All") else f.label
                        textSize = 11f
                        typeface = if (isSel) fontMedium else fontRegular
                        gravity = Gravity.CENTER
                        setTextColor(if (isSel) p.bgSurface else p.textSecondary)
                        setPadding(dp(6f), dp(5f), dp(6f), dp(5f))
                        background = roundedBg(if (isSel) p.textPrimary else p.bgElevated, dpF(10f))
                        applyPressFeedback(p, cornerRadiusDp = 10f, onDarkSurface = isSel && !p.isDark)
                        setOnClickListener {
                            AppStore.selectBotSubTab(BotSubTab.MESSAGES)
                            AppStore.setBotListFilter(f)
                            dismiss()
                        }
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4f) },
                )
            }
            card.addView(filterRow)
            card
        }
    }

    fun render() {
        val p = AppStore.palette
        val isMessages = AppStore.activeBotSubTab == BotSubTab.MESSAGES
        val targetProgress = if (isMessages) 0f else 1f

        if (!isMessages) {
            floatingTopBar.translationY = 0f
            topScrim.translationY = 0f
            if (pullRevealLayout.isOpen) {
                pullRevealLayout.close(animate = false)
            }
        }

        if (!isDraggingPager) {
            val alreadyAnimatingToTarget = pagerSpring.isRunning &&
                abs(springTargetProgress - targetProgress) < 0.01f
            if (!alreadyAnimatingToTarget) {
                if (pagerContainer.width > 0 && abs(currentPageProgress - targetProgress) > 0.01f) {
                    springTargetProgress = targetProgress
                    enablePagerLayers()
                    pagerSpring.animateTo(currentPageProgress * 1000f, targetProgress * 1000f, 0f)
                } else {
                    pagerSpring.stop()
                    applyPageSettled(targetProgress, notifyPill = false)
                }
            }
        }

        val botPullActive = AppStore.miniProgramScheme != MiniProgramScheme.SCHEME_2_PANEL_FIXED
        val chromeSig = (if (p.isDark) 1L else 0L) or
            ((if (MiloL10n.isEnglish) 1L else 0L) shl 1) or
            ((if (botPullActive) 1L else 0L) shl 2) or
            ((p.bgChat.toLong() and 0xFFFFFFFFL) shl 3) or
            ((p.textPrimary.toLong() and 0xFFFFFFFFL) shl 35)
        if (chromeSig != lastChromeSig) {
            lastChromeSig = chromeSig
            pullRevealLayout.isPullEnabled = botPullActive
            pullRevealLayout.hintIdleText = L("下拉打开小程序", "Pull down for mini apps")
            pullRevealLayout.hintReadyText = L("松手打开小程序", "Release to open mini apps")
            pullRevealLayout.applyTheme()

            msgRecycler.setBackgroundColor(p.bgChat)
            contactsRecycler.setBackgroundColor(p.bgPrimary)

            drawerBtn.contentDescription = L("打开会话列表", "Open sidebar")
            drawerBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)
            drawerIcon.setImageDrawable(AppIconDrawable(AppIcon.SIDEBAR, p.textPrimary, dpF(1.9f)))
            searchBtn.contentDescription = L("搜索消息或联系人", "Search messages or contacts")
            searchBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)
            searchIcon.setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textPrimary, dpF(1.9f)))
            plusBtn.contentDescription = L("新建助手、群聊或筛选", "New bot, group, or filter")
            plusBtn.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)
            plusIcon.setImageDrawable(AppIconDrawable(AppIcon.PLUS, p.textPrimary, dpF(1.95f)))

            inlineSearchBar.applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)
            inlineSearchIcon.setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textMuted, dpF(1.85f)))
            inlineSearchInput.hint = L("搜索消息、联系人或技能…", "Search messages, contacts, or skills…")
            inlineSearchInput.setTextColor(p.textPrimary)
            inlineSearchInput.setHintTextColor(p.textMuted)
            inlineSearchClose.setImageDrawable(AppIconDrawable(AppIcon.CLOSE, p.textSecondary, dpF(1.9f)))

            alphabetBar.applyTheme()
        }
        val currentBg = ColorUtils.blendARGB(p.bgChat, p.bgPrimary, currentPageProgress)
        setBackgroundColor(currentBg)
        topScrim.baseColor = currentBg

        val unreadTotal = AppStore.sortedBotConversations(BotListFilter.ALL, "")
            .filter { !it.isMuted }
            .sumOf { it.unreadCount }
        if (isDraggingPager || pagerSpring.isRunning) {
            segmentedTabs.updateLabelsAndTheme(
                activeMsg = currentPageProgress < 0.5f,
                unreadTotal = unreadTotal,
            )
        } else {
            segmentedTabs.updateState(AppStore.activeBotSubTab, unreadTotal)
        }

        rebuildMiniProgramShelf()
        msgAdapter.submit(buildFeedRows())
        if (!isMessages || isDraggingPager || pagerSpring.isRunning || contactsContainer.visibility == View.VISIBLE) {
            contactsDirty = false
            contactsAdapter.submit(buildContactRows())
        } else {
            contactsDirty = true
        }
    }

    private fun enablePagerLayers() {
        if (pullRevealLayout.visibility != View.VISIBLE) {
            pullRevealLayout.visibility = View.VISIBLE
        }
        if (contactsContainer.visibility != View.VISIBLE) {
            contactsContainer.visibility = View.VISIBLE
        }
        if (contactsDirty) {
            contactsDirty = false
            contactsAdapter.submit(buildContactRows())
        }
        pullRevealLayout.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        contactsContainer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (pagerLayersActive) return
        pagerLayersActive = true
        if (pullRevealLayout.layerType != View.LAYER_TYPE_HARDWARE) {
            pullRevealLayout.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        if (contactsContainer.layerType != View.LAYER_TYPE_HARDWARE) {
            contactsContainer.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    private fun releasePagerLayers() {
        if (!pagerLayersActive) return
        pagerLayersActive = false
        if (pullRevealLayout.layerType != View.LAYER_TYPE_NONE) {
            pullRevealLayout.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        if (contactsContainer.layerType != View.LAYER_TYPE_NONE) {
            contactsContainer.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun applyPageProgress(progress: Float, notifyPill: Boolean) {
        val clamped = progress.coerceIn(0f, 1f)
        currentPageProgress = clamped
        val w = pagerContainer.width.toFloat()
        val p = AppStore.palette
        val blendedBg = ColorUtils.blendARGB(p.bgChat, p.bgPrimary, clamped)
        setBackgroundColor(blendedBg)
        topScrim.baseColor = blendedBg
        onPageBackgroundChanged?.invoke(blendedBg)

        if (clamped > 0f && floatingTopBar.translationY != 0f) {
            floatingTopBar.translationY = 0f
            topScrim.translationY = 0f
        }
        if (clamped in 0.0001f..0.9999f || isDraggingPager || pagerSpring.isRunning) {
            if (pullRevealLayout.visibility != View.VISIBLE) pullRevealLayout.visibility = View.VISIBLE
            if (contactsContainer.visibility != View.VISIBLE) contactsContainer.visibility = View.VISIBLE
        }
        if (w > 0f) {
            pullRevealLayout.translationX = -clamped * w
            contactsContainer.translationX = (1f - clamped) * w
        }
        if (notifyPill) {
            segmentedTabs.setInteractiveProgress(clamped)
        }
    }

    private fun applyPageSettled(targetProgress: Float, notifyPill: Boolean) {
        releasePagerLayers()
        val clamped = targetProgress.coerceIn(0f, 1f)
        currentPageProgress = clamped
        springTargetProgress = clamped
        val isMessages = clamped < 0.5f
        val w = pagerContainer.width.toFloat()
        val p = AppStore.palette
        val pageBg = if (isMessages) p.bgChat else p.bgPrimary
        setBackgroundColor(pageBg)
        topScrim.baseColor = pageBg
        onPageBackgroundChanged?.invoke(pageBg)

        pullRevealLayout.visibility = if (isMessages) View.VISIBLE else View.INVISIBLE
        pullRevealLayout.importantForAccessibility = if (isMessages) {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        pullRevealLayout.translationX = if (w > 0f && !isMessages) -w else 0f

        contactsContainer.visibility = if (!isMessages) View.VISIBLE else View.INVISIBLE
        contactsContainer.importantForAccessibility = if (!isMessages) {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        contactsContainer.translationX = if (w > 0f && isMessages) w else 0f

        if (notifyPill) {
            segmentedTabs.setInteractiveProgress(clamped)
        }
    }

    private val animatedListAvatars = WeakHashMap<BotAvatarDrawable, ImageView>()
    private var listAvatarAnimRunning = false
    private var listAvatarLastNanos = 0L
    private val listAvatarFrameCb = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!listAvatarAnimRunning || !isAttachedToWindow || !isShown || isReduceMotionEnabled(context)) {
                listAvatarAnimRunning = false
                listAvatarLastNanos = 0L
                return
            }
            val dtSec = if (listAvatarLastNanos == 0L) {
                1f / 120f
            } else {
                ((frameTimeNanos - listAvatarLastNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.06f)
            }
            listAvatarLastNanos = frameTimeNanos
            val isActivelyScrollingOrSwiping = isDraggingPager
                || pagerSpring.isRunning
                || msgRecycler.scrollState != RecyclerView.SCROLL_STATE_IDLE
                || contactsRecycler.scrollState != RecyclerView.SCROLL_STATE_IDLE
            var anyStepped = false
            val iter = animatedListAvatars.entries.iterator()
            while (iter.hasNext()) {
                val (dr, iv) = iter.next()
                if (iv == null || iv.drawable !== dr) {
                    iter.remove()
                    continue
                }
                if (iv.isAttachedToWindow && iv.isShown && dr.isAnimating) {
                    if (isActivelyScrollingOrSwiping && dr.mood == BotAvatarMood.ALIVE_IDLE) {
                        // Keep callback alive so passive idle resumes immediately once scroll/fling settles,
                        // while skipping per-frame Drawable invalidations during 120Hz list motion.
                        anyStepped = true
                    } else {
                        dr.stepFrame(dtSec)
                        anyStepped = true
                    }
                }
            }
            if (!anyStepped) {
                listAvatarAnimRunning = false
                listAvatarLastNanos = 0L
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun registerAnimatedListAvatar(iv: ImageView, dr: BotAvatarDrawable) {
        animatedListAvatars[dr] = iv
        if (dr.isAnimating) {
            startListAvatarAnimIfNeeded()
        }
    }

    private fun startListAvatarAnimIfNeeded() {
        if (listAvatarAnimRunning || !isAttachedToWindow || !isShown || isReduceMotionEnabled(context)) return
        if (animatedListAvatars.isEmpty() || animatedListAvatars.keys.none { it.isAnimating }) return
        listAvatarAnimRunning = true
        listAvatarLastNanos = 0L
        Choreographer.getInstance().postFrameCallback(listAvatarFrameCb)
    }

    private fun stopListAvatarAnim() {
        if (!listAvatarAnimRunning) return
        listAvatarAnimRunning = false
        listAvatarLastNanos = 0L
        Choreographer.getInstance().removeFrameCallback(listAvatarFrameCb)
    }

    private val timeTickRunnable = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || !isShown) return
            msgAdapter.submit(buildFeedRows())
            postDelayed(this, 30_000L)
        }
    }

    private fun updateTimeTickerState(refreshNow: Boolean = false) {
        removeCallbacks(timeTickRunnable)
        if (isAttachedToWindow && isShown) {
            if (refreshNow) {
                msgAdapter.submit(buildFeedRows())
            }
            postDelayed(timeTickRunnable, 30_000L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startListAvatarAnimIfNeeded()
        updateTimeTickerState(refreshNow = true)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.VISIBLE && isShown) {
            startListAvatarAnimIfNeeded()
            updateTimeTickerState(refreshNow = true)
        } else {
            stopListAvatarAnim()
            removeCallbacks(timeTickRunnable)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && isShown) {
            startListAvatarAnimIfNeeded()
            updateTimeTickerState(refreshNow = true)
        } else {
            stopListAvatarAnim()
            removeCallbacks(timeTickRunnable)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(timeTickRunnable)
        stopListAvatarAnim()
        super.onDetachedFromWindow()
        pagerSpring.stop()
        isDraggingPager = false
        releasePagerLayers()
    }

    private inner class SubTabSwipePager(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val minFlingVel = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
        private val maxFlingVel = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
        private var downX = 0f
        private var downY = 0f
        private var dragStartX = 0f
        private var dragStartProgress = 0f
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var velocityTracker: VelocityTracker? = null

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && w != oldw) {
                if (isDraggingPager || pagerSpring.isRunning) {
                    applyPageProgress(currentPageProgress, notifyPill = false)
                } else {
                    applyPageSettled(currentPageProgress, notifyPill = false)
                }
            }
        }

        override fun canScrollHorizontally(direction: Int): Boolean {
            if (isSearchExpanded || pullRevealLayout.isOpen) return false
            // direction < 0 means dragging finger rightward (back from Contacts -> Messages);
            // when already on Messages (progress == 0), return false so FullScreenPushDrawerLayout
            // smoothly intercepts rightward swipes to slide out the Session Drawer.
            return when {
                direction < 0 -> currentPageProgress > 0.001f
                direction > 0 -> currentPageProgress < 0.999f
                else -> false
            }
        }

        private fun canStartHorizontalSwipe(ev: MotionEvent): Boolean {
            if (width <= 0 || isSearchExpanded || pullRevealLayout.isOpen) return false
            if (currentPageProgress > 0.5f && ev.x >= width - dpF(36f)) return false
            return true
        }

        private fun handleSecondaryPointerUp(ev: MotionEvent) {
            val actionIndex = ev.actionIndex
            val pointerId = ev.getPointerId(actionIndex)
            if (pointerId == activePointerId) {
                val newIndex = if (actionIndex == 0) 1 else 0
                if (newIndex < ev.pointerCount) {
                    activePointerId = ev.getPointerId(newIndex)
                    val newX = ev.getX(newIndex)
                    downX = newX
                    downY = ev.getY(newIndex)
                    dragStartX = newX
                    dragStartProgress = currentPageProgress
                } else {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
            }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isDraggingPager = false
                    velocityTracker?.recycle()
                    velocityTracker = null
                    if (!canStartHorizontalSwipe(ev)) {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        return false
                    }
                    activePointerId = ev.getPointerId(0)
                    downX = ev.x
                    downY = ev.y
                    dragStartX = ev.x
                    dragStartProgress = currentPageProgress
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isDraggingPager) return true
                    if (activePointerId == MotionEvent.INVALID_POINTER_ID) return false
                    val pIdx = ev.findPointerIndex(activePointerId)
                    if (pIdx < 0) return false
                    if (!canStartHorizontalSwipe(ev)) {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        velocityTracker?.recycle()
                        velocityTracker = null
                        return false
                    }
                    velocityTracker?.addMovement(ev)
                    val x = ev.getX(pIdx)
                    val y = ev.getY(pIdx)
                    val dx = x - downX
                    val dy = y - downY
                    if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        velocityTracker?.recycle()
                        velocityTracker = null
                        return false
                    }
                    if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.15f) {
                        val wantsContacts = dx < 0f
                        val atLeftEdgeSwipingRight = currentPageProgress <= 0.001f && !wantsContacts
                        val atRightEdgeSwipingLeft = currentPageProgress >= 0.999f && wantsContacts
                        if (atLeftEdgeSwipingRight || atRightEdgeSwipingLeft) {
                            return false
                        }
                        pagerSpring.stop()
                        isDraggingPager = true
                        dragStartX = x
                        dragStartProgress = currentPageProgress
                        enablePagerLayers()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> handleSecondaryPointerUp(ev)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDraggingPager = false
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    velocityTracker?.recycle()
                    velocityTracker = null
                }
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!canStartHorizontalSwipe(event)) return false
                    activePointerId = event.getPointerId(0)
                    downX = event.x
                    downY = event.y
                    dragStartX = event.x
                    dragStartProgress = currentPageProgress
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val pIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        event.findPointerIndex(activePointerId)
                    } else {
                        -1
                    }
                    if (pIdx < 0) return false
                    velocityTracker?.addMovement(event)
                    val x = event.getX(pIdx)
                    val y = event.getY(pIdx)
                    if (!isDraggingPager) {
                        val dx = x - downX
                        val dy = y - downY
                        if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.15f) {
                            val wantsContacts = dx < 0f
                            val atLeftEdgeSwipingRight = currentPageProgress <= 0.001f && !wantsContacts
                            val atRightEdgeSwipingLeft = currentPageProgress >= 0.999f && wantsContacts
                            if (atLeftEdgeSwipingRight || atRightEdgeSwipingLeft) {
                                return false
                            }
                            pagerSpring.stop()
                            isDraggingPager = true
                            dragStartX = x
                            dragStartProgress = currentPageProgress
                            enablePagerLayers()
                            parent?.requestDisallowInterceptTouchEvent(true)
                        } else {
                            return true
                        }
                    }
                    val w = width.toFloat().coerceAtLeast(1f)
                    val nextProg = (dragStartProgress - (x - dragStartX) / w).coerceIn(0f, 1f)
                    applyPageProgress(nextProg, notifyPill = true)
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    handleSecondaryPointerUp(event)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDraggingPager) {
                        velocityTracker?.addMovement(event)
                        velocityTracker?.computeCurrentVelocity(1000, maxFlingVel)
                        val rawVx = if (
                            event.actionMasked != MotionEvent.ACTION_CANCEL &&
                            activePointerId != MotionEvent.INVALID_POINTER_ID
                        ) {
                            velocityTracker?.getXVelocity(activePointerId) ?: 0f
                        } else {
                            0f
                        }
                        val w = width.toFloat().coerceAtLeast(1f)
                        val targetTab = if (abs(rawVx) >= minFlingVel) {
                            if (rawVx < 0f) BotSubTab.CONTACTS else BotSubTab.MESSAGES
                        } else {
                            if (currentPageProgress >= 0.5f) BotSubTab.CONTACTS else BotSubTab.MESSAGES
                        }
                        val targetProg = if (targetTab == BotSubTab.MESSAGES) 0f else 1f
                        val initialUnitVel = ((-rawVx / w) * 1000f).coerceIn(-4500f, 4500f)
                        isDraggingPager = false
                        springTargetProgress = targetProg
                        if (abs(currentPageProgress - targetProg) < 0.001f && abs(initialUnitVel) < 10f) {
                            pagerSpring.stop()
                            applyPageSettled(targetProg, notifyPill = true)
                        } else {
                            enablePagerLayers()
                            pagerSpring.animateTo(
                                currentPageProgress * 1000f,
                                targetProg * 1000f,
                                initialUnitVel,
                            )
                        }
                        if (targetTab != AppStore.activeBotSubTab) {
                            AppStore.selectBotSubTab(targetTab)
                        }
                    }
                    velocityTracker?.recycle()
                    velocityTracker = null
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    private fun buildFeedRows(): List<FeedRow> {
        val rows = mutableListOf<FeedRow>()
        if (AppStore.botListFilter != BotListFilter.ALL) {
            rows.add(FeedRow.ActiveFilterBanner(AppStore.botListFilter))
        }
        val convs = AppStore.sortedBotConversations()
        if (convs.isEmpty()) {
            val isFiltered = AppStore.botSearchQuery.isNotBlank() || AppStore.botListFilter != BotListFilter.ALL
            rows.add(
                FeedRow.EmptyNotice(
                    if (isFiltered) L("未找到匹配的对话或联系人", "No matching chats or contacts") else L("暂无助手对话", "No bot chats yet"),
                ),
            )
            return rows
        }
        val nowMs = System.currentTimeMillis()
        var lastHostId: String? = null
        convs.forEachIndexed { idx, conv ->
            if (AppStore.botListFilter == BotListFilter.BY_HOST && conv.hostId != lastHostId) {
                lastHostId = conv.hostId
                val host = AppStore.hostById(conv.hostId)
                rows.add(FeedRow.HostHeader(host?.name ?: L("宿主机", "Host"), MiloL10n.localize(host?.statusLabel ?: "在线")))
            }
            val nextIsSameHost = idx == convs.lastIndex ||
                AppStore.botListFilter != BotListFilter.BY_HOST ||
                convs[idx + 1].hostId == conv.hostId
            rows.add(
                FeedRow.ConversationItem(
                    conv = conv,
                    isLast = idx == convs.lastIndex || !nextIsSameHost,
                    displayTime = AppStore.displayBotConversationLastTime(conv, nowMs),
                ),
            )
        }
        return rows
    }

    private fun buildContactRows(): List<ContactRow> {
        val rows = mutableListOf<ContactRow>()
        if (AppStore.botSearchQuery.isBlank()) {
            rows.add(
                ContactRow.ActionEntry(
                    key = "create_bot",
                    icon = AppIcon.BOT,
                    title = L("创建助手", "New Bot"),
                    isLast = false,
                ) {
                    AppStore.openCreateBotPage()
                },
            )
            rows.add(
                ContactRow.ActionEntry(
                    key = "create_group",
                    icon = AppIcon.USERS,
                    title = L("创建群聊", "New Group"),
                    isLast = true,
                ) {
                    AppStore.openCreateGroupPage()
                },
            )
        }
        val filtered = AppStore.filteredBotContacts()
        if (filtered.isEmpty()) {
            rows.add(ContactRow.FooterCount(0, isFiltered = AppStore.botSearchQuery.isNotBlank()))
            return rows
        }
        val curHostId = AppStore.currentHostId()
        val showRemoteTag = AppStore.showOtherDevices
        if (AppStore.botSearchQuery.isBlank()) {
            val starred = filtered.filter { it.isStarred }
            if (starred.isNotEmpty()) {
                rows.add(ContactRow.LetterHeader(L("★ 星标", "★ Starred")))
                starred.forEachIndexed { idx, bot ->
                    val remoteLabel = if (showRemoteTag && bot.hostId != curHostId) {
                        AppStore.hostById(bot.hostId)?.name
                    } else {
                        null
                    }
                    rows.add(
                        ContactRow.ContactItem(
                            bot = bot,
                            isLastInSection = idx == starred.lastIndex,
                            remoteHostLabel = remoteLabel,
                            keyPrefix = "star_",
                        ),
                    )
                }
            }
        }
        val grouped = LinkedHashMap<String, MutableList<BotContact>>()
        filtered.forEach { bot ->
            val bucket = PinyinIndexer.initialBucket(bot.name)
            grouped.getOrPut(bucket) { mutableListOf() }.add(bot)
        }
        val orderedBuckets = grouped.keys.sortedWith { a, b ->
            when {
                a == b -> 0
                a == "#" -> 1
                b == "#" -> -1
                else -> a.compareTo(b)
            }
        }
        orderedBuckets.forEach { letter ->
            rows.add(ContactRow.LetterHeader(letter))
            val list = grouped[letter].orEmpty()
            list.forEachIndexed { idx, bot ->
                val remoteLabel = if (showRemoteTag && bot.hostId != curHostId) {
                    AppStore.hostById(bot.hostId)?.name
                } else {
                    null
                }
                rows.add(
                    ContactRow.ContactItem(
                        bot = bot,
                        isLastInSection = idx == list.lastIndex,
                        remoteHostLabel = remoteLabel,
                    ),
                )
            }
        }
        rows.add(ContactRow.FooterCount(filtered.size))
        return rows
    }

    private fun rebuildMiniProgramShelf() {
        val p = AppStore.palette
        val sig = buildString {
            append(MiloL10n.isEnglish).append('|')
            append(p.isDark).append('|').append(p.miniShelfBg).append('|')
            AppStore.miniPrograms.forEach { mp ->
                append(mp.id).append(':').append(mp.name).append(':').append(mp.icon.name).append(',')
            }
        }
        if (sig == lastMiniShelfSig && miniProgramShelfView.childCount > 0) return
        lastMiniShelfSig = sig
        miniProgramShelfView.removeAllViews()
        miniProgramShelfView.setBackgroundColor(p.miniShelfBg)

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(
            TextView(context).apply {
                text = L("最近使用的小程序", "Recent Mini Apps")
                textSize = 13f
                typeface = fontMedium
                setTextColor(0xFFE8E8E8.toInt())
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        topRow.addView(
            TextView(context).apply {
                text = L("收起", "Close")
                textSize = 11.5f
                typeface = fontMedium
                setTextColor(0x99FFFFFF.toInt())
                setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                applyPressFeedback(p, cornerRadiusDp = 10f, onDarkSurface = true)
                setOnClickListener { pullRevealLayout.close(true) }
            },
        )
        miniProgramShelfView.addView(
            topRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12f) },
        )

        AppStore.miniPrograms.chunked(4).forEach { rowItems ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (i in 0 until 4) {
                if (i < rowItems.size) {
                    val mp = rowItems[i]
                    val cell = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                        setPadding(dp(4f), dp(6f), dp(4f), dp(8f))
                        applyPressFeedback(p, cornerRadiusDp = 14f, onDarkSurface = true)
                        setOnClickListener {
                            pullRevealLayout.close(true)
                            onLaunchMiniProgram(mp)
                        }
                    }
                    val iconBox = FrameLayout(context).apply {
                        background = roundedBg(0xFF262626.toInt(), dpF(16f))
                        addView(
                            ImageView(context).apply {
                                layoutParams = LayoutParams(dp(20f), dp(20f), Gravity.CENTER)
                                setImageDrawable(AppIconDrawable(mp.icon, 0xFFECECEC.toInt(), dpF(1.8f)))
                            },
                        )
                    }
                    cell.addView(iconBox, LinearLayout.LayoutParams(dp(46f), dp(46f)))
                    cell.addView(
                        TextView(context).apply {
                            text = mp.localizedName()
                            textSize = 11f
                            typeface = fontRegular
                            setTextColor(0xFFD4D4D4.toInt())
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
                    )
                    row.addView(cell)
                } else {
                    row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                }
            }
            miniProgramShelfView.addView(
                row,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4f) },
            )
        }
    }

    // --- Feed Adapter with DiffUtil ---

    private sealed class FeedRow {
        data class ActiveFilterBanner(val filter: BotListFilter) : FeedRow()
        data class HostHeader(val hostName: String, val latency: String) : FeedRow()
        data class ConversationItem(val conv: BotConversation, val isLast: Boolean, val displayTime: String) : FeedRow()
        data class EmptyNotice(val text: String) : FeedRow()

        fun stableKey(): String = when (this) {
            is ActiveFilterBanner -> "active_filter"
            is HostHeader -> "host_$hostName"
            is ConversationItem -> "conv_${conv.id}"
            is EmptyNotice -> "empty"
        }
    }

    private inner class MessagesFeedAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<FeedRow> = emptyList()
        private var sigs: List<String> = emptyList()

        private fun rowSignature(row: FeedRow, isDark: Boolean, isEnglish: Boolean): String = when (row) {
            is FeedRow.ActiveFilterBanner -> "f:${row.filter.name}:$isDark:$isEnglish"
            is FeedRow.HostHeader -> "h:${row.hostName}:${row.latency}:$isDark:$isEnglish"
            is FeedRow.EmptyNotice -> "e:${row.text}:$isDark:$isEnglish"
            is FeedRow.ConversationItem -> {
                val c = row.conv
                val bot = AppStore.botById(c.botId)
                val memberSig = if (c.kind == BotConvKind.GROUP) {
                    c.memberBotIds.take(4).joinToString(",") { mid ->
                        val mb = AppStore.botById(mid)
                        "${mb?.avatarStyle?.name}:${mb?.avatarColor}"
                    }
                } else {
                    "${bot?.avatarStyle?.name}:${bot?.avatarColor}"
                }
                buildString {
                    append("c:")
                    append(AppStore.conversationDisplayName(c)).append('|')
                    append(c.isPinned).append('|')
                    append(c.isMuted).append('|')
                    append(c.unreadCount).append('|')
                    append(row.displayTime).append('|')
                    append(c.runState.name).append('|')
                    append(c.liveStatusText.orEmpty()).append('|')
                    append(c.liveEmoji.orEmpty()).append('|')
                    append(c.liveAction.orEmpty()).append('|')
                    append(c.liveEye.orEmpty()).append('|')
                    append(c.queuedPrompts.count { !it.isLockedDispatched }).append('|')
                    append(c.lastPreview).append('|')
                    append(memberSig).append('|')
                    append(AppStore.showOtherDevices).append('|')
                    append(AppStore.currentHostId()).append('|')
                    append(row.isLast).append('|')
                    append(isDark).append('|')
                    append(isEnglish)
                }
            }
        }

        fun submit(next: List<FeedRow>) {
            val isDark = AppStore.palette.isDark
            val isEnglish = MiloL10n.isEnglish
            val nextSigs = next.map { rowSignature(it, isDark, isEnglish) }
            val old = rows
            val oldSigs = sigs
            val diff = DiffUtil.calculateDiff(
                object : DiffUtil.Callback() {
                    override fun getOldListSize(): Int = old.size
                    override fun getNewListSize(): Int = next.size
                    override fun areItemsTheSame(o: Int, n: Int): Boolean =
                        old[o].stableKey() == next[n].stableKey()
                    override fun areContentsTheSame(o: Int, n: Int): Boolean =
                        o < oldSigs.size && n < nextSigs.size && oldSigs[o] == nextSigs[n]
                },
                false,
            )
            rows = next
            sigs = nextSigs
            diff.dispatchUpdatesTo(this)
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is FeedRow.ActiveFilterBanner -> 0
            is FeedRow.HostHeader -> 1
            is FeedRow.ConversationItem -> 2
            is FeedRow.EmptyNotice -> 3
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                0 -> FilterBannerHolder(LinearLayout(parent.context))
                1 -> HostHeaderHolder(LinearLayout(parent.context))
                2 -> ConvHolder(LinearLayout(parent.context))
                else -> EmptyHolder(TextView(parent.context))
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is FeedRow.ActiveFilterBanner -> (holder as FilterBannerHolder).bind(r.filter)
                is FeedRow.HostHeader -> (holder as HostHeaderHolder).bind(r.hostName, r.latency)
                is FeedRow.ConversationItem -> (holder as ConvHolder).bind(r.conv, r.isLast, r.displayTime)
                is FeedRow.EmptyNotice -> (holder as EmptyHolder).bind(r.text)
            }
        }

        inner class FilterBannerHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            private val labelView = TextView(context).apply {
                textSize = 12f
                typeface = fontMedium
            }
            private val resetView = TextView(context).apply {
                text = L("显示全部", "Show All")
                textSize = 12f
                typeface = fontMedium
                setPadding(dp(8f), dp(3f), dp(4f), dp(3f))
                setOnClickListener {
                    AppStore.setBotListFilter(BotListFilter.ALL)
                }
            }

            init {
                root.orientation = LinearLayout.HORIZONTAL
                root.gravity = Gravity.CENTER_VERTICAL
                root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                root.setPadding(dp(16f), dp(6f), dp(16f), dp(6f))
                root.addView(labelView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                root.addView(resetView)
            }

            fun bind(filter: BotListFilter) {
                val p = AppStore.palette
                labelView.text = L("当前视图 · ${filter.label}", "Filter · ${filter.label}")
                labelView.setTextColor(p.textMuted)
                resetView.text = L("显示全部", "Show All")
                resetView.setTextColor(p.accent)
                resetView.applyPressFeedback(p, cornerRadiusDp = 8f)
            }
        }

        inner class HostHeaderHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            private val label = TextView(context).apply {
                textSize = 11.5f
                typeface = fontMedium
                setPadding(dp(16f), dp(10f), dp(16f), dp(4f))
            }
            init {
                root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                root.addView(label)
            }
            fun bind(hostName: String, latency: String) {
                label.text = "$hostName · $latency"
                label.setTextColor(AppStore.palette.textMuted)
            }
        }

        inner class EmptyHolder(val label: TextView) : RecyclerView.ViewHolder(label) {
            init {
                label.gravity = Gravity.CENTER
                label.textSize = 13f
                label.typeface = fontRegular
                label.setPadding(dp(24f), dp(52f), dp(24f), dp(52f))
                label.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
            fun bind(text: String) {
                label.text = text
                label.setTextColor(AppStore.palette.textMuted)
            }
        }

        inner class ConvHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            var boundConvId: String? = null
            private val rowMain = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            }
            private val avatarHolder = FrameLayout(context)
            private val singleAvatar = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
            }
            private val unreadBadge = TextView(context).apply {
                textSize = MiloTypography.BADGE
                typeface = fontMedium
                fontFeatureSettings = "tnum"
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.CENTER
                minWidth = dp(18f)
                setPadding(dp(4f), 0, dp(4f), 0)
            }
            private val mutedDot = View(context)
            private val nameView = TextView(context).apply {
                textSize = 15.5f
                typeface = fontMedium
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val pinIcon = ImageView(context)
            private val timeView = TextView(context).apply {
                textSize = 11.5f
                typeface = fontRegular
                fontFeatureSettings = "tnum"
            }
            private val previewView = TextView(context).apply {
                textSize = 13.5f
                typeface = fontRegular
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val divider = makeDivider(context, 0x12000000, startMarginDp = 76f)

            init {
                root.orientation = LinearLayout.VERTICAL
                root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

                val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val topRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(nameView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                    addView(pinIcon, LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { marginStart = dp(5f) })
                    addView(timeView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
                }
                textCol.addView(topRow)
                textCol.addView(
                    previewView,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
                )

                rowMain.addView(avatarHolder, LinearLayout.LayoutParams(dp(52f), dp(52f)).apply { marginEnd = dp(10f) })
                rowMain.addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                root.addView(rowMain)
                root.addView(divider)
            }

            fun bind(conv: BotConversation, isLast: Boolean, displayTime: String) {
                boundConvId = conv.id
                val p = AppStore.palette
                // A conversation delta may arrive before its contact. Always clear
                // the recycled row and only bind an avatar for the actual owner.
                val bot = AppStore.botById(conv.botId)
                root.setBackgroundColor(
                    if (conv.isPinned) ColorUtils.setAlphaComponent(p.bgElevated, if (p.isDark) 90 else 120) else p.bgChat,
                )
                root.applyPressFeedback(p)
                if (conv.id == latchedConvId) {
                    root.latchPressSelection()
                } else {
                    root.clearPressSelectionImmediate()
                }

                avatarHolder.removeAllViews()
                if (conv.kind == BotConvKind.GROUP) {
                    avatarHolder.addView(buildGroupMosaicAvatar(conv.memberBotIds, conv.runState == BotRunState.RUNNING), LayoutParams(dp(46f), dp(46f), Gravity.CENTER))
                } else if (bot != null) {
                    val existing = singleAvatar.drawable as? BotAvatarDrawable
                    val dr = if (existing != null && existing.style == bot.avatarStyle && existing.accentColor == bot.avatarColor) {
                        existing
                    } else {
                        BotAvatarDrawable(bot.avatarStyle, bot.avatarColor, dpF(13f)).also {
                            it.applyPhaseSeed(bot.id)
                            singleAvatar.setImageDrawable(it)
                        }
                    }
                    val isWaiting = conv.runState == BotRunState.APPROVAL_PAUSED ||
                        conv.runState == BotRunState.QUESTION_PENDING ||
                        conv.runState == BotRunState.TAKEOVER_REQUIRED
                    val isActive = conv.runState == BotRunState.RUNNING || isWaiting
                    val lastMsg = conv.activeMessages().lastOrNull { !it.isContextResetMarker }
                    val isBotLast = lastMsg != null && !lastMsg.isFromUser
                    if (isActive) {
                        dr.setLiveExpression(conv.liveAction, conv.liveEye)
                        dr.mood = BotAvatarMotionEngine.resolveMoodForActivity(
                            isRunning = conv.runState == BotRunState.RUNNING,
                            isWaiting = isWaiting,
                            liveStatusText = conv.liveStatusText,
                            activityLabel = if (isBotLast) lastMsg?.activityLabel else null,
                            hasThinking = isBotLast && !lastMsg?.thinkingText.isNullOrBlank(),
                            hasStreamingText = isBotLast && lastMsg?.deliveryStatus == BotDeliveryStatus.REPLYING && !lastMsg.text.isBlank(),
                            hasProcessSteps = isBotLast && (lastMsg?.processSteps?.isNotEmpty() == true),
                        )
                    } else {
                        dr.setLiveExpression(null, null)
                        dr.mood = BotAvatarMood.ALIVE_IDLE
                    }
                    registerAnimatedListAvatar(singleAvatar, dr)
                    avatarHolder.addView(singleAvatar, LayoutParams(dp(46f), dp(46f), Gravity.CENTER))
                }

                if (conv.unreadCount > 0) {
                    if (conv.isMuted) {
                        mutedDot.background = roundedBg(p.textMuted, dpF(4f), dp(1.5f), p.bgChat)
                        avatarHolder.addView(mutedDot, LayoutParams(dp(8f), dp(8f), Gravity.TOP or Gravity.END))
                    } else {
                        unreadBadge.text = conv.unreadCount.toString()
                        unreadBadge.background = roundedBg(p.danger, dpF(8f), dp(1.5f), p.bgChat)
                        avatarHolder.addView(unreadBadge, LayoutParams(LayoutParams.WRAP_CONTENT, dp(16f), Gravity.TOP or Gravity.END))
                    }
                }

                nameView.text = AppStore.conversationDisplayName(conv)
                nameView.setTextColor(p.textPrimary)

                if (conv.isPinned) {
                    pinIcon.visibility = View.VISIBLE
                    pinIcon.setImageDrawable(AppIconDrawable(AppIcon.PIN, p.textMuted, dpF(1.75f)))
                } else {
                    pinIcon.visibility = View.GONE
                }

                val isRemote = AppStore.showOtherDevices && conv.hostId != AppStore.currentHostId() && conv.kind != BotConvKind.GROUP
                val remoteHostName = if (isRemote) AppStore.hostById(conv.hostId)?.name?.substringBefore("-") else null
                timeView.text = if (!remoteHostName.isNullOrBlank()) "$remoteHostName · $displayTime" else displayTime
                timeView.setTextColor(p.textMuted)

                previewView.text = formatCleanPreview(conv)
                previewView.setTextColor(p.textSecondary)

                divider.setBackgroundColor(p.border)
                divider.visibility = if (isLast) View.GONE else View.VISIBLE

                root.setOnClickListener {
                    if (conv.kind == BotConvKind.GROUP || AppStore.botById(conv.botId) != null) {
                        latchedConvId = conv.id
                        latchedContactId = null
                        root.latchPressSelection()
                        onOpenBotConversation(conv.id)
                        if (!AppStore.isBotPushedActive) {
                            postDelayed({ fadeOutLatchedSelection(durationMs = 160L, startDelayMs = 0L) }, 50L)
                        }
                    }
                }
                root.setMiloLongClickListener { view ->
                    HapticsEngine.longPressActivate(view)
                    showConversationContextPopover(view, conv)
                    true
                }
            }

            private fun formatCleanPreview(conv: BotConversation): CharSequence {
                val p = AppStore.palette
                if (conv.kind != BotConvKind.GROUP) {
                    val mainDraft = conv.draftText.trim()
                    if (mainDraft.isNotEmpty()) {
                        return prefixedPreview(L("草稿 · ", "Draft · "), mainDraft, p.danger)
                    }
                    val side = conv.activeSideChat()
                    val sideDraft = side?.draftText?.trim().orEmpty()
                    if (side != null && sideDraft.isNotEmpty()) {
                        return prefixedPreview(L("草稿 [#${side.title}] · ", "Draft [#${side.title}] · "), sideDraft, p.danger)
                    }
                } else {
                    val draft = conv.currentDraft().trim()
                    if (draft.isNotEmpty()) {
                        return prefixedPreview(L("草稿 · ", "Draft · "), draft, p.danger)
                    }
                }
                val bodyRaw = conv.cleanPreviewBody()
                val body = MiloL10n.localize(bodyRaw)
                return when (conv.runState) {
                    BotRunState.APPROVAL_PAUSED -> prefixedPreview(L("待批准 · ", "Approval · "), body, p.warning)
                    BotRunState.TAKEOVER_REQUIRED -> prefixedPreview(L("需接管 · ", "Takeover · "), body, p.danger)
                    BotRunState.QUESTION_PENDING -> prefixedPreview(L("待确认 · ", "Question · "), body, p.accent)
                    BotRunState.RUNNING -> {
                        val liveRaw = conv.liveStatusText?.trim().orEmpty().ifEmpty { "正在输入…" }
                        val live = if (liveRaw == "正在输入…") L("正在输入…", "Typing…") else MiloL10n.localize(liveRaw)
                        val emojiPrefix = conv.liveEmoji?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it " }.orEmpty()
                        val fullLive = "$emojiPrefix$live"
                        if (bodyRaw == liveRaw || bodyRaw == "正在输入…" || body == live) {
                            prefixedPreview(fullLive, "", p.accent)
                        } else {
                            prefixedPreview("$fullLive · ", body, p.accent)
                        }
                    }
                    else -> {
                        val pendingQueued = conv.queuedPrompts.count { !it.isLockedDispatched }
                        if (pendingQueued > 0) {
                            prefixedPreview(L("队列 $pendingQueued · ", "Queued $pendingQueued · "), body, p.textPrimary)
                        } else if (conv.kind == BotConvKind.GROUP) {
                            val lastMsg = conv.activeMessages().lastOrNull { !it.isContextResetMarker }
                                ?: conv.topics.asSequence()
                                    .mapNotNull { t -> t.messages.lastOrNull { !it.isContextResetMarker } }
                                    .maxByOrNull { it.createdAtMs }
                            val speaker = if (lastMsg != null && !lastMsg.isFromUser) {
                                lastMsg.speakerBotId?.let { AppStore.botById(it)?.name }
                            } else {
                                null
                            }
                            if (!speaker.isNullOrBlank()) "$speaker: $body" else body
                        } else {
                            body
                        }
                    }
                }
            }

            private fun prefixedPreview(prefix: String, body: String, prefixColor: Int): CharSequence {
                val ssb = SpannableStringBuilder(prefix).append(body)
                ssb.setSpan(ForegroundColorSpan(prefixColor), 0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(StyleSpan(Typeface.BOLD), 0, prefix.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                return ssb
            }
        }
    }

    private fun buildGroupMosaicAvatar(memberIds: List<String>, isRunning: Boolean = false): View {
        val p = AppStore.palette
        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2.5f), dp(2.5f), dp(2.5f), dp(2.5f))
            background = roundedBg(p.bgElevated, dpF(13f), dp(0.5f).coerceAtLeast(1), p.border)
        }
        val members = memberIds.take(4).mapNotNull { AppStore.botById(it) }
        for (r in 0 until 2) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            }
            for (c in 0 until 2) {
                val m = members.getOrNull(r * 2 + c)
                val tile: View = if (m != null) {
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_XY
                        val dr = BotAvatarDrawable(m.avatarStyle, m.avatarColor, dpF(4.5f)).apply {
                            applyPhaseSeed("${m.id}_${r * 2 + c}")
                            mood = if (isRunning) BotAvatarMood.THINKING else BotAvatarMood.ALIVE_IDLE
                        }
                        setImageDrawable(dr)
                        registerAnimatedListAvatar(this, dr)
                    }
                } else {
                    View(context)
                }
                row.addView(
                    tile,
                    LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        setMargins(dp(1.2f), dp(1.2f), dp(1.2f), dp(1.2f))
                    },
                )
            }
            grid.addView(row)
        }
        return grid
    }

    private fun showConversationContextPopover(anchor: View, conv: BotConversation) {
        val p = AppStore.palette
        AnchoredPopover.show(context, anchor, preferredWidthDp = 216f) { dismiss ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                background = roundedBg(p.bgSurface, dpF(18f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 14f)
            }
            fun item(icon: AppIcon, title: String, isDanger: Boolean = false, onTap: () -> Unit) {
                val tint = if (isDanger) p.danger else p.textPrimary
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
                    applyPressFeedback(p, cornerRadiusDp = 10f)
                    setOnClickListener {
                        dismiss()
                        onTap()
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(9f) }
                        setImageDrawable(AppIconDrawable(icon, tint, dpF(1.85f)))
                    },
                )
                row.addView(
                    TextView(context).apply {
                        text = title
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(tint)
                    },
                )
                card.addView(row)
            }
            item(AppIcon.CHAT, if (conv.unreadCount > 0) L("标为已读", "Mark as Read") else L("标为未读", "Mark as Unread")) {
                AppStore.toggleBotConversationUnread(conv.id)
            }
            item(if (conv.isPinned) AppIcon.UNPIN else AppIcon.PIN, if (conv.isPinned) L("取消置顶", "Unpin") else L("置顶对话", "Pin Chat")) {
                AppStore.toggleBotConversationPinned(conv.id)
            }
            item(AppIcon.LOCK, if (conv.isMuted) L("恢复消息提醒", "Unmute") else L("消息免打扰", "Mute Notifications")) {
                AppStore.toggleBotConversationMuted(conv.id)
            }
            if (conv.kind == BotConvKind.GROUP) {
                item(AppIcon.EDIT, L("重命名对话", "Rename Chat")) {
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = L("重命名对话", "Rename Chat"),
                        fieldLabel = L("对话名称", "Chat Name"),
                        initialText = AppStore.conversationDisplayName(conv),
                        hintText = L("输入对话名称", "Enter chat name"),
                    ) { nextName ->
                        AppStore.renameBotConversation(conv.id, nextName)
                    }
                }
                item(AppIcon.USERS, L("群聊资料", "Group Info")) {
                    AppStore.openBotGroupProfile(conv.id, fromChat = false)
                }
            } else {
                item(AppIcon.PLUS, L("新建旁聊", "New Side Chat")) {
                    MonochromeDialog.showTextInput(
                        context = context,
                        title = L("新建旁聊", "New Side Chat"),
                        fieldLabel = L("旁聊名称", "Side Chat Name"),
                        initialText = L("旁聊 #${conv.sideChats.size + 1}", "Side Chat #${conv.sideChats.size + 1}"),
                        hintText = L("输入旁聊名称（不计入主聊记忆）", "Side chat name (excluded from main memory)"),
                        confirmLabel = L("创建", "Create"),
                    ) { title ->
                        AppStore.createBotSideChat(conv.id, title)
                        onOpenBotConversation(conv.id)
                    }
                }
                item(AppIcon.USERS, L("查看联系人资料", "View Contact Info")) {
                    onOpenBotProfile(conv.botId)
                }
            }
            item(AppIcon.TRASH, L("删除对话", "Delete Chat"), isDanger = true) {
                val convName = AppStore.conversationDisplayName(conv)
                MonochromeDialog.showConfirmDestructive(
                    context = context,
                    title = if (conv.kind == BotConvKind.GROUP) L("解散并删除群聊", "Delete Group Chat") else L("删除对话", "Delete Chat"),
                    message = L("确定删除「$convName」吗？消息记录将被移除。", "Delete \"$convName\"? Message history will be removed."),
                    confirmLabel = L("删除", "Delete"),
                ) {
                    AppStore.deleteBotConversation(conv.id)
                }
            }
            card
        }
    }

    private fun showContactContextPopover(anchor: View, bot: BotContact) {
        val p = AppStore.palette
        AnchoredPopover.show(context, anchor, preferredWidthDp = 204f) { dismiss ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                background = roundedBg(p.bgSurface, dpF(18f), dp(0.5f).coerceAtLeast(1), p.borderStrong)
                applySoftShadow(this, 14f)
            }
            fun item(icon: AppIcon, title: String, isDanger: Boolean = false, onTap: () -> Unit) {
                val tint = if (isDanger) p.danger else p.textPrimary
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
                    applyPressFeedback(p, cornerRadiusDp = 10f)
                    setOnClickListener {
                        dismiss()
                        onTap()
                    }
                }
                row.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply { marginEnd = dp(9f) }
                        setImageDrawable(AppIconDrawable(icon, tint, dpF(1.85f)))
                    },
                )
                row.addView(
                    TextView(context).apply {
                        text = title
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(tint)
                    },
                )
                card.addView(row)
            }
            item(AppIcon.CHAT, L("发消息", "Send Message")) { onOpenBotChat(bot.id) }
            item(AppIcon.PLUS, L("新建旁聊", "New Side Chat")) {
                val existingCount = AppStore.botConversations
                    .firstOrNull { it.kind != BotConvKind.GROUP && it.botId == bot.id }
                    ?.sideChats
                    ?.size ?: 0
                MonochromeDialog.showTextInput(
                    context = context,
                    title = L("新建旁聊", "New Side Chat"),
                    fieldLabel = L("旁聊名称", "Side Chat Name"),
                    initialText = L("旁聊 #${existingCount + 1}", "Side Chat #${existingCount + 1}"),
                    hintText = L("输入旁聊名称（不计入主聊记忆）", "Side chat name (excluded from main memory)"),
                    confirmLabel = L("创建", "Create"),
                ) { title ->
                    AppStore.createBotSideChatForBot(bot.id, title, fromProfile = false)
                }
            }
            item(AppIcon.USERS, L("查看资料", "View Profile")) { onOpenBotProfile(bot.id) }
            item(if (bot.isStarred) AppIcon.UNPIN else AppIcon.PIN, if (bot.isStarred) L("取消星标", "Unstar") else L("设为星标", "Star")) {
                AppStore.toggleBotStarred(bot.id)
            }
            item(AppIcon.EDIT, L("修改名称", "Rename")) {
                MonochromeDialog.showTextInput(
                    context = context,
                    title = L("修改助手名称", "Rename Bot"),
                    fieldLabel = L("助手名称", "Bot Name"),
                    initialText = bot.name,
                    hintText = L("输入助手名称", "Enter bot name"),
                ) { nextName ->
                    AppStore.renameBot(bot.id, nextName)
                }
            }
            if (AppStore.canDeleteBot(bot.id)) {
                item(AppIcon.TRASH, L("删除助手", "Delete Bot"), isDanger = true) {
                    MonochromeDialog.showConfirmDestructive(
                        context = context,
                        title = L("删除助手", "Delete Bot"),
                        message = L("确定删除「${bot.name}」及其单聊对话吗？群聊中的该成员也会被移除。", "Delete \"${bot.name}\" and its direct chat? It will also be removed from groups."),
                        confirmLabel = L("删除", "Delete"),
                    ) {
                        AppStore.deleteBot(bot.id)
                    }
                }
            }
            card
        }
    }

    // --- WeChat-style A-Z Contacts Adapter with DiffUtil ---

    private sealed class ContactRow {
        data class ActionEntry(
            val key: String,
            val icon: AppIcon,
            val title: String,
            val isLast: Boolean,
            val onTap: () -> Unit,
        ) : ContactRow()
        data class LetterHeader(val letter: String) : ContactRow()
        data class ContactItem(
            val bot: BotContact,
            val isLastInSection: Boolean,
            val remoteHostLabel: String?,
            val keyPrefix: String = "",
        ) : ContactRow()
        data class FooterCount(val totalContacts: Int, val isFiltered: Boolean = false) : ContactRow()

        fun stableKey(): String = when (this) {
            is ActionEntry -> "act_$key"
            is LetterHeader -> "sec_$letter"
            is ContactItem -> "${keyPrefix}bot_${bot.id}"
            is FooterCount -> "footer"
        }
    }

    private inner class ContactsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<ContactRow> = emptyList()
        private var sigs: List<String> = emptyList()

        private fun contactRowSig(row: ContactRow, isDark: Boolean, isEnglish: Boolean): String = when (row) {
            is ContactRow.ActionEntry -> "a:${row.key}:${row.title}:${row.isLast}:$isDark:$isEnglish"
            is ContactRow.LetterHeader -> "l:${row.letter}:$isDark:$isEnglish"
            is ContactRow.FooterCount -> "f:${row.totalContacts}:${row.isFiltered}:$isDark:$isEnglish"
            is ContactRow.ContactItem -> {
                val b = row.bot
                "c:${row.keyPrefix}:${b.name}:${b.avatarStyle.name}:${b.avatarColor}:${b.isStarred}:${row.isLastInSection}:${row.remoteHostLabel}:$isDark:$isEnglish"
            }
        }

        fun submit(next: List<ContactRow>) {
            val isDark = AppStore.palette.isDark
            val isEnglish = MiloL10n.isEnglish
            val nextSigs = next.map { contactRowSig(it, isDark, isEnglish) }
            val old = rows
            val oldSigs = sigs
            val diff = DiffUtil.calculateDiff(
                object : DiffUtil.Callback() {
                    override fun getOldListSize(): Int = old.size
                    override fun getNewListSize(): Int = next.size
                    override fun areItemsTheSame(o: Int, n: Int): Boolean =
                        old[o].stableKey() == next[n].stableKey()
                    override fun areContentsTheSame(o: Int, n: Int): Boolean =
                        o < oldSigs.size && n < nextSigs.size && oldSigs[o] == nextSigs[n]
                },
                false,
            )
            rows = next
            sigs = nextSigs
            diff.dispatchUpdatesTo(this)
        }

        fun positionForLetter(letter: String): Int =
            rows.indexOfFirst {
                it is ContactRow.LetterHeader &&
                    (it.letter == letter || (letter == "★" && it.letter.startsWith("★")))
            }

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is ContactRow.LetterHeader -> 0
            is ContactRow.ContactItem -> 1
            is ContactRow.ActionEntry -> 3
            is ContactRow.FooterCount -> 2
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                0 -> LetterHeaderHolder(TextView(parent.context))
                1 -> ContactRowHolder(LinearLayout(parent.context))
                3 -> ActionEntryHolder(LinearLayout(parent.context))
                else -> FooterHolder(TextView(parent.context))
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is ContactRow.ActionEntry -> (holder as ActionEntryHolder).bind(r)
                is ContactRow.LetterHeader -> (holder as LetterHeaderHolder).bind(r.letter)
                is ContactRow.ContactItem -> (holder as ContactRowHolder).bind(r.bot, r.isLastInSection, r.remoteHostLabel)
                is ContactRow.FooterCount -> (holder as FooterHolder).bind(r.totalContacts, r.isFiltered)
            }
        }

        inner class ActionEntryHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            var boundActionKey: String? = null
            private val rowMain = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(10f), dp(34f), dp(10f))
            }
            private val iconBox = FrameLayout(context)
            private val iconView = ImageView(context)
            private val titleView = TextView(context).apply {
                textSize = 15.5f
                typeface = fontRegular
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val chevronView = ImageView(context)
            private val divider = makeDivider(context, 0x12000000, startMarginDp = 70f)

            init {
                root.orientation = LinearLayout.VERTICAL
                root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

                iconBox.addView(iconView, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
                rowMain.addView(iconBox, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { marginEnd = dp(12f) })
                rowMain.addView(titleView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                rowMain.addView(chevronView, LinearLayout.LayoutParams(dp(14f), dp(14f)).apply { marginStart = dp(8f) })
                root.addView(rowMain)
                root.addView(divider)
            }

            fun bind(entry: ContactRow.ActionEntry) {
                val p = AppStore.palette
                val actionKey = "action:${entry.title}"
                boundActionKey = actionKey
                root.setBackgroundColor(p.bgSurface)
                root.applyPressFeedback(p)
                if (actionKey == latchedContactId) {
                    root.latchPressSelection()
                } else {
                    root.clearPressSelectionImmediate()
                }
                iconBox.background = roundedBg(p.bgElevated, dpF(11f), dp(0.5f).coerceAtLeast(1), p.border)
                iconView.setImageDrawable(AppIconDrawable(entry.icon, p.textPrimary, dpF(1.85f)))
                titleView.text = entry.title
                titleView.setTextColor(p.textPrimary)
                chevronView.setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, p.textMuted, dpF(1.9f)))
                divider.setBackgroundColor(p.border)
                divider.visibility = if (entry.isLast) View.GONE else View.VISIBLE
                root.setOnClickListener {
                    latchedContactId = actionKey
                    latchedConvId = null
                    root.latchPressSelection()
                    entry.onTap()
                    if (!AppStore.isBotPushedActive) {
                        postDelayed({ fadeOutLatchedSelection(durationMs = 160L, startDelayMs = 0L) }, 50L)
                    }
                }
            }
        }

        inner class LetterHeaderHolder(val label: TextView) : RecyclerView.ViewHolder(label) {
            init {
                label.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, dp(28f))
                label.gravity = Gravity.CENTER_VERTICAL
                label.textSize = 12.5f
                label.typeface = fontSemibold
                label.setPadding(dp(16f), 0, dp(34f), 0)
            }

            fun bind(letter: String) {
                val p = AppStore.palette
                label.text = letter
                label.setTextColor(p.textMuted)
                label.setBackgroundColor(p.bgPrimary)
            }
        }

        inner class ContactRowHolder(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
            var boundContactKey: String? = null
            private val rowMain = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(10f), dp(34f), dp(10f))
            }
            private val avatarView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
            }
            private val nameView = TextView(context).apply {
                textSize = 15.5f
                typeface = fontRegular
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            private val remoteHostView = TextView(context).apply {
                textSize = 11.5f
                typeface = fontRegular
                maxLines = 1
            }
            private val divider = makeDivider(context, 0x12000000, startMarginDp = 70f)

            init {
                root.orientation = LinearLayout.VERTICAL
                root.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

                rowMain.addView(avatarView, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { marginEnd = dp(12f) })
                rowMain.addView(nameView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                rowMain.addView(remoteHostView, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
                root.addView(rowMain)
                root.addView(divider)
            }

            fun bind(bot: BotContact, isLastInSection: Boolean, remoteHostLabel: String?) {
                boundContactKey = bot.id
                val p = AppStore.palette
                root.setBackgroundColor(p.bgSurface)
                root.applyPressFeedback(p)
                if (bot.id == latchedContactId) {
                    root.latchPressSelection()
                } else {
                    root.clearPressSelectionImmediate()
                }

                val existing = avatarView.drawable as? BotAvatarDrawable
                val dr = if (existing != null && existing.style == bot.avatarStyle && existing.accentColor == bot.avatarColor) {
                    existing
                } else {
                    BotAvatarDrawable(bot.avatarStyle, bot.avatarColor, dpF(10f)).also {
                        it.applyPhaseSeed("contact_${bot.id}")
                        avatarView.setImageDrawable(it)
                    }
                }
                dr.setLiveExpression(null, null)
                dr.mood = if (bot.runState == BotRunState.RUNNING) BotAvatarMood.THINKING else BotAvatarMood.ALIVE_IDLE
                registerAnimatedListAvatar(avatarView, dr)
                nameView.text = bot.name
                nameView.setTextColor(p.textPrimary)

                if (!remoteHostLabel.isNullOrBlank()) {
                    remoteHostView.visibility = View.VISIBLE
                    remoteHostView.text = remoteHostLabel
                    remoteHostView.setTextColor(p.textMuted)
                } else {
                    remoteHostView.visibility = View.GONE
                }

                divider.setBackgroundColor(p.border)
                divider.visibility = if (isLastInSection) View.GONE else View.VISIBLE

                root.setOnClickListener {
                    latchedContactId = bot.id
                    latchedConvId = null
                    root.latchPressSelection()
                    onOpenBotProfile(bot.id)
                    if (!AppStore.isBotPushedActive) {
                        postDelayed({ fadeOutLatchedSelection(durationMs = 160L, startDelayMs = 0L) }, 50L)
                    }
                }
                root.setMiloLongClickListener { view ->
                    HapticsEngine.longPressActivate(view)
                    showContactContextPopover(view, bot)
                    true
                }
            }
        }

        inner class FooterHolder(val label: TextView) : RecyclerView.ViewHolder(label) {
            init {
                label.gravity = Gravity.CENTER
                label.textSize = 12.5f
                label.typeface = fontRegular
                label.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                label.setPadding(dp(16f), dp(18f), dp(16f), dp(24f))
            }

            fun bind(total: Int, isFiltered: Boolean) {
                val p = AppStore.palette
                label.text = when {
                    total > 0 -> L("${total} 位联系人", "$total contacts")
                    isFiltered -> L("无匹配的联系人", "No matching contacts")
                    else -> L("暂无助手联系人", "No bot contacts yet")
                }
                label.setTextColor(p.textMuted)
            }
        }
    }
}

/**
 * WeChat-style vertical A-Z / # quick index sidebar with rate-limited haptic ticks.
 */
private class AlphabetSideBarView(
    context: Context,
    private val onLetterChanged: (String?) -> Unit,
) : View(context) {

    private var activeIndex = -1
    private val letters = listOf("★") + PinyinIndexer.INDEX_LETTERS
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = context.dpF(10f)
        typeface = fontMedium
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun applyTheme() {
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = dp(22f)
        val cellH = dp(15.5f)
        val desiredH = cellH * letters.size + dp(8f)
        val maxH = MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 } ?: desiredH
        setMeasuredDimension(w, desiredH.coerceAtMost(maxH))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val p = AppStore.palette
        val cellH = (height - dpF(8f)) / letters.size.toFloat()
        val cx = width * 0.5f
        val fontMid = -(textPaint.descent() + textPaint.ascent()) * 0.5f

        for (i in letters.indices) {
            val cy = dpF(4f) + cellH * (i + 0.5f)
            val isSel = i == activeIndex
            if (isSel) {
                pillPaint.color = p.accent
                canvas.drawCircle(cx, cy, dpF(7.5f), pillPaint)
                textPaint.color = p.onAccent
            } else {
                textPaint.color = p.textMuted
            }
            canvas.drawText(letters[i], cx, cy + fontMid, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val cellH = ((height - dpF(8f)) / letters.size.toFloat()).coerceAtLeast(1f)
                val idx = ChatScrollMath.computeAlphabetIndex(event.y, dpF(4f), cellH, letters.size)
                if (idx != activeIndex) {
                    activeIndex = idx
                    HapticsEngine.gestureDetent(this)
                    invalidate()
                    onLetterChanged(letters[idx])
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeIndex = -1
                invalidate()
                onLetterChanged(null)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * 120Hz C++20 zero-allocation liquid-stretching segmented control housed inside a Liquid Glass capsule.
 */
private class LiquidSegmentedTabsView(
    context: Context,
    private val onSelect: (BotSubTab) -> Unit,
) : FrameLayout(context) {

    private var currentSubTab = BotSubTab.MESSAGES
    private var springPos = 0f

    private val msgLabel = TextView(context).apply {
        textSize = 13f
        fontFeatureSettings = "tnum"
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val contactLabel = TextView(context).apply {
        textSize = 13f
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(0.75f).coerceAtLeast(1f)
    }
    private val pillRect = RectF()

    private val spring = ChoreographerSpringAnimator(
        stiffness = MiloMotion.SPRING_SNAPPY_STIFFNESS,
        dampingRatio = MiloMotion.SPRING_SNAPPY_DAMPING,
        onUpdate = { pos ->
            springPos = pos / MiloMotion.SPRING_NORM_SCALE
            invalidate()
        },
    )

    init {
        setWillNotDraw(false)
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        msgLabel.setOnClickListener {
            onSelect(BotSubTab.MESSAGES)
        }
        contactLabel.setOnClickListener {
            onSelect(BotSubTab.CONTACTS)
        }
        row.addView(msgLabel, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        row.addView(contactLabel, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setInteractiveProgress(progress: Float) {
        spring.stop()
        val clamped = progress.coerceIn(0f, 1f)
        springPos = clamped
        currentSubTab = if (clamped < 0.5f) BotSubTab.MESSAGES else BotSubTab.CONTACTS
        applyLabelColorsForProgress(clamped)
        invalidate()
    }

    fun updateLabelsAndTheme(activeMsg: Boolean, unreadTotal: Int) {
        val p = AppStore.palette
        applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)
        currentSubTab = if (activeMsg) BotSubTab.MESSAGES else BotSubTab.CONTACTS
        msgLabel.text = if (unreadTotal > 0) L("消息 · $unreadTotal", "Chats · $unreadTotal") else L("消息", "Chats")
        contactLabel.text = L("联系人", "Contacts")
        msgLabel.applyPressFeedback(p, cornerRadiusDp = 16f)
        contactLabel.applyPressFeedback(p, cornerRadiusDp = 16f)
        applyLabelColorsForProgress(springPos.coerceIn(0f, 1f))
        invalidate()
    }

    private fun applyLabelColorsForProgress(progress: Float) {
        val p = AppStore.palette
        val isMsg = progress < 0.5f
        msgLabel.typeface = if (isMsg) fontSemibold else fontRegular
        msgLabel.setTextColor(ColorUtils.blendARGB(p.textPrimary, p.textMuted, progress))
        contactLabel.typeface = if (!isMsg) fontSemibold else fontRegular
        contactLabel.setTextColor(ColorUtils.blendARGB(p.textMuted, p.textPrimary, progress))
    }

    fun updateState(subTab: BotSubTab, unreadTotal: Int) {
        val p = AppStore.palette
        applyLiquidGlass(p.isDark, dpF(MiloRadius.TOP_BAR_BTN_RADIUS), elevationDp = MiloRadius.TOP_BAR_BTN_ELEVATION)

        val target = if (subTab == BotSubTab.MESSAGES) 0f else 1f
        if (currentSubTab != subTab) {
            currentSubTab = subTab
            spring.animateTo(springPos * MiloMotion.SPRING_NORM_SCALE, target * MiloMotion.SPRING_NORM_SCALE)
        } else if (!spring.isRunning) {
            springPos = target
        }

        msgLabel.text = if (unreadTotal > 0) L("消息 · $unreadTotal", "Chats · $unreadTotal") else L("消息", "Chats")
        contactLabel.text = L("联系人", "Contacts")
        msgLabel.applyPressFeedback(p, cornerRadiusDp = 16f)
        contactLabel.applyPressFeedback(p, cornerRadiusDp = 16f)
        applyLabelColorsForProgress(if (subTab == BotSubTab.MESSAGES) 0f else 1f)
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (width > 0 && height > 0) {
            val p = AppStore.palette
            val pad = dpF(4f)
            val packed = NativePhysicsEngine.computeSegmentedPillPacked(
                progress = springPos,
                trackWidthPx = width.toFloat(),
                padPx = pad,
                tabCount = 2,
            )
            val pillLeft = NativePhysicsEngine.unpackPillLeft(packed)
            val pillWidth = NativePhysicsEngine.unpackPillWidth(packed)
            pillRect.set(pillLeft, pad, pillLeft + pillWidth, height.toFloat() - pad)
            pillPaint.color = p.segmentedActiveBg
            pillStrokePaint.color = p.borderStrong
            val r = (height - 2f * pad) * 0.5f
            canvas.drawRoundRect(pillRect, r, r, pillPaint)
            canvas.drawRoundRect(pillRect, r, r, pillStrokePaint)
        }
        super.dispatchDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        spring.stop()
    }
}
