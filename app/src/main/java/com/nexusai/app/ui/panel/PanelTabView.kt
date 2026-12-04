package com.nexusai.app.ui.panel

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import com.nexusai.app.core.AppIcon
import com.nexusai.app.core.AppIconDrawable
import com.nexusai.app.core.AppTheme
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.core.L
import com.nexusai.app.core.LiquidGlassFrameLayout
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.ProviderLogoDrawable
import com.nexusai.app.core.ThemePalette
import com.nexusai.app.core.applyLiquidGlass
import com.nexusai.app.core.applySoftShadow
import com.nexusai.app.core.dp
import com.nexusai.app.core.dpF
import com.nexusai.app.core.fontMedium
import com.nexusai.app.core.fontRegular
import com.nexusai.app.core.fontSemibold
import com.nexusai.app.core.roundedBg
import com.nexusai.app.core.smootherStep01
import com.nexusai.app.model.PinnableTile
import com.nexusai.app.model.PluginExtension
import com.nexusai.app.model.ProviderSubscriptionState
import com.nexusai.app.model.QuotaSnapshot
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.model.ThemeMode
import com.nexusai.app.model.ensureReadableAccentArgb
import com.nexusai.app.state.AppStore
import com.nexusai.app.ui.chat.BottomFadeScrimView
import com.nexusai.app.ui.chat.TopFadeScrimView
import com.nexusai.app.ui.components.BorderlessDockMath
import com.nexusai.app.ui.components.MiloToast
import com.nexusai.app.ui.components.PullDownRevealLayout
import kotlin.math.abs

/**
 * Tab 3: Quiet luxury Bento Panel with fixed Liquid Glass top bar,
 * streamlined Obsidian weekly model quota card,
 * Tibo drag-to-dock tiles (Projects, Chief of Staff, Scheduled Tasks, Mini-Programs & Studios),
 * bottom minimalist global Search pill above the dock,
 * and pull-down Plugins drawer.
 */
class PanelTabView(
    context: Context,
    private val onOpenDrawer: () -> Unit = {},
    private val onStartTileDrag: (tile: PinnableTile, view: View, rawX: Float, rawY: Float) -> Unit,
    private val onTileClick: (PinnableTile) -> Unit,
    private val onOpenGlobalSearch: () -> Unit = {},
) : FrameLayout(context) {

    private var topSafeInsetPx = 0
    private var bottomSafeInsetPx = 0
    private var navBottomInsetPx = 0
    private var isSearchPillHiddenForDrag = false

    var onDarkShelfVisibilityChanged: (() -> Unit)? = null
    val isDarkShelfOpen: Boolean get() = pullRevealLayout.isDarkShelfVisible
    private var lastDarkShelfVisible = false
    private var activeTileTouchCount = 0
    private var pendingMainRebuild = false
    private var lastMainPanelSig = ""
    private var lastPluginVaultSig = ""

    private val pullRevealLayout = PullDownRevealLayout(context)
    private val pluginVaultView = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(14f), dp(16f), dp(12f))
    }

    private val contentContainer = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
    }
    private val scrollView = ScrollView(context).apply {
        isFillViewport = true
        clipToPadding = false
        isVerticalScrollBarEnabled = false
    }
    private val mainCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(66f), dp(16f), dp(24f))
    }

    // Minimalist bottom floating search capsule above PrimaryBottomDockView (mirrors collapsed composer geometry)
    private val bottomFadeScrim = BottomFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
        featherHeightDp = 36f
        maxAlpha = 0.98f
    }
    private val panelSearchIcon = ImageView(context)
    private val panelSearchLabel = TextView(context).apply {
        text = L("搜索", "Search")
        textSize = 15.5f
        typeface = fontRegular
        gravity = Gravity.CENTER
        maxLines = 1
    }
    private val panelSearchPill = object : FrameLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> animate().scaleX(0.985f).scaleY(0.985f).setDuration(75L).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
            return super.dispatchTouchEvent(ev)
        }
    }.apply {
        isClickable = true
        isFocusable = true
        contentDescription = L("搜索", "Search")
        addView(
            panelSearchIcon,
            LayoutParams(dp(18f), dp(18f), Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(16f)
            },
        )
        addView(
            panelSearchLabel,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        setOnClickListener {
            HapticsEngine.selectionTick(it)
            onOpenGlobalSearch()
        }
    }

    // Fixed Floating Top Chrome (never scrolls with Bento content; moves cohesively only when pull-down plugin drawer opens)
    private val topScrim = TopFadeScrimView(context).apply {
        isClickable = false
        isFocusable = false
        topSolidPx = dpF(50f)
        alpha = 0f
    }
    private val floatingTopBar = FrameLayout(context).apply {
        setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
        clipChildren = false
        clipToPadding = false
    }
    private val drawerIcon = ImageView(context)
    private val drawerBtn = LiquidGlassFrameLayout(context).apply {
        contentDescription = L("打开会话列表", "Open sidebar")
        addView(drawerIcon, LayoutParams(dp(19f), dp(19f), Gravity.CENTER))
        setOnClickListener {
            HapticsEngine.selectionTick(it)
            if (pullRevealLayout.isOpen) pullRevealLayout.close(false)
            onOpenDrawer()
        }
    }
    private val topRightActionsRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val pluginIcon = ImageView(context)
    private val pluginBtn = LiquidGlassFrameLayout(context).apply {
        contentDescription = L("扩展插件", "Plugins")
        addView(pluginIcon, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        setOnClickListener {
            HapticsEngine.selectionTick(it)
            if (pullRevealLayout.isOpen) pullRevealLayout.close(true) else pullRevealLayout.open(true)
        }
    }
    private val themeIcon = ImageView(context)
    private val themeBtn = LiquidGlassFrameLayout(context).apply {
        contentDescription = L("切换深浅色主题", "Toggle light/dark theme")
        addView(themeIcon, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        setOnClickListener {
            HapticsEngine.selectionTick(it)
            AppStore.toggleDarkMode()
        }
        setOnLongClickListener {
            HapticsEngine.confirmAction(it)
            AppStore.syncSystemDarkMode(
                AppStore.isNightModeConfig(context.resources.configuration.uiMode),
            )
            AppStore.setThemeMode(ThemeMode.SYSTEM)
            MiloToast.show(context, L("主题已设为跟随系统", "Theme set to follow system"))
            true
        }
    }

    init {
        topRightActionsRow.addView(
            pluginBtn,
            LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { marginEnd = dp(8f) },
        )
        topRightActionsRow.addView(
            themeBtn,
            LinearLayout.LayoutParams(dp(44f), dp(44f)),
        )
        floatingTopBar.addView(
            drawerBtn,
            LayoutParams(dp(40f), dp(40f), Gravity.START or Gravity.CENTER_VERTICAL),
        )
        floatingTopBar.addView(
            topRightActionsRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL),
        )

        scrollView.addView(mainCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        scrollView.setOnScrollChangeListener { _, _, _, _, _ ->
            syncTopScrimScrollAlpha()
        }
        contentContainer.addView(scrollView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        contentContainer.addView(bottomFadeScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        contentContainer.addView(
            panelSearchPill,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                dp(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP),
                Gravity.BOTTOM,
            ).apply {
                marginStart = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
                marginEnd = dp(BorderlessDockMath.COMPOSER_HORIZONTAL_INSET_DP)
            },
        )
        contentContainer.addView(topScrim, LayoutParams(LayoutParams.MATCH_PARENT, dp(116f), Gravity.TOP))
        contentContainer.addView(floatingTopBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
        contentContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncBottomSearchPillPosition()
        }

        pullRevealLayout.hintIdleText = L("下拉打开插件库", "Pull down for plugins")
        pullRevealLayout.hintReadyText = L("松手打开插件库", "Release to open plugins")
        pullRevealLayout.onOffsetChanged = { _, _ ->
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
        pullRevealLayout.setRevealContent(pluginVaultView)
        pullRevealLayout.setContent(contentContainer) { scrollView }

        addView(pullRevealLayout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        render()
    }

    fun setTopSafeInset(topPx: Int) {
        if (topSafeInsetPx != topPx) {
            topSafeInsetPx = topPx
            pullRevealLayout.topSafeInsetPx = topPx
            floatingTopBar.setPadding(dp(14f), topPx + dp(6f), dp(14f), dp(6f))
            topScrim.topSolidPx = (topPx + dp(50f)).toFloat()
            (topScrim.layoutParams as? LayoutParams)?.let { lp ->
                val targetH = topPx + dp(116f)
                if (lp.height != targetH) {
                    lp.height = targetH
                    topScrim.layoutParams = lp
                }
            }
            applyScrollPaddings()
        }
    }

    fun updateBottomSafeInset(bottomPx: Int, navBottomPx: Int = navBottomInsetPx) {
        if (bottomSafeInsetPx != bottomPx || navBottomInsetPx != navBottomPx) {
            bottomSafeInsetPx = bottomPx
            navBottomInsetPx = navBottomPx
            applyScrollPaddings()
            syncBottomSearchPillPosition()
        }
    }

    fun setSearchPillHiddenForDrag(hidden: Boolean) {
        if (isSearchPillHiddenForDrag == hidden) return
        isSearchPillHiddenForDrag = hidden
        panelSearchPill.animate().cancel()
        panelSearchPill.isEnabled = !hidden
        panelSearchPill.animate()
            .alpha(if (hidden) 0f else 1f)
            .setDuration(130L)
            .start()
    }

    fun openPluginPull() {
        if (!pullRevealLayout.isOpen) {
            pullRevealLayout.open(true)
        }
    }

    private fun syncBottomSearchPillPosition() {
        val restOffset = BorderlessDockMath.computeDockedComposerRestOffsetPx(
            navBottomPx = navBottomInsetPx,
            density = resources.displayMetrics.density,
            wrapperBottomPadDp = 0f,
        )
        panelSearchPill.translationY = -restOffset
        val h = contentContainer.height
        if (h > 0) {
            val pillH = panelSearchPill.height.takeIf { it > 0 } ?: dp(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP)
            val anchor = h - restOffset - pillH + dpF(8f)
            bottomFadeScrim.updateAnchorTop(anchor)
        }
    }

    private fun applyScrollPaddings() {
        val searchReservePx = dp(BorderlessDockMath.COMPOSER_COLLAPSED_HEIGHT_DP + BorderlessDockMath.COMPOSER_TO_DOCK_PILL_GAP_DP + 14f)
        mainCol.setPadding(
            dp(16f),
            topSafeInsetPx + dp(66f),
            dp(16f),
            (bottomSafeInsetPx + searchReservePx).coerceAtLeast(dp(96f)),
        )
        pluginVaultView.setPadding(dp(16f), topSafeInsetPx + dp(14f), dp(16f), dp(18f))
    }

    private fun syncTopScrimScrollAlpha() {
        val targetAlpha = smootherStep01(scrollView.scrollY / dpF(28f))
        if (abs(topScrim.alpha - targetAlpha) > 0.005f) {
            topScrim.alpha = targetAlpha
        }
    }

    private fun updateTopBarAppearance(p: ThemePalette) {
        drawerBtn.contentDescription = L("打开会话列表", "Open sidebar")
        drawerBtn.applyLiquidGlass(p.isDark, dpF(20f), elevationDp = 9f)
        drawerIcon.setImageDrawable(AppIconDrawable(AppIcon.SIDEBAR, p.textPrimary, dpF(1.9f)))
        pluginBtn.contentDescription = L("扩展插件", "Plugins")
        pluginBtn.applyLiquidGlass(p.isDark, dpF(22f), elevationDp = 6f)
        pluginIcon.setImageDrawable(AppIconDrawable(AppIcon.PLUGIN, p.textPrimary, dpF(1.85f)))
        themeBtn.contentDescription = L("切换深浅色主题", "Toggle light/dark theme")
        themeBtn.applyLiquidGlass(p.isDark, dpF(22f), elevationDp = 6f)
        themeIcon.setImageDrawable(AppIconDrawable(AppIcon.THEME_TOGGLE, p.textPrimary, dpF(1.85f)))
    }

    fun closePluginPullIfOpen(): Boolean {
        if (pullRevealLayout.isOpen) {
            pullRevealLayout.close(true)
            return true
        }
        return false
    }

    fun render() {
        val p = AppStore.palette
        pullRevealLayout.isPullEnabled = true
        pullRevealLayout.hintIdleText = L("下拉打开插件库", "Pull down for plugins")
        pullRevealLayout.hintReadyText = L("松手打开插件库", "Release to open plugins")
        pullRevealLayout.applyTheme()
        contentContainer.setBackgroundColor(p.bgChat)
        scrollView.setBackgroundColor(p.bgChat)
        topScrim.baseColor = p.bgChat
        bottomFadeScrim.baseColor = p.bgChat
        val pillStroke = dp(0.75f).coerceAtLeast(1)
        panelSearchPill.background = roundedBg(
            fillColor = p.composerBg,
            radiusPx = dpF(BorderlessDockMath.COMPOSER_COLLAPSED_RADIUS_DP),
            strokeWidthPx = pillStroke,
            strokeColor = p.border,
        )
        applySoftShadow(panelSearchPill, 8f)
        panelSearchPill.contentDescription = L("搜索", "Search")
        panelSearchIcon.setImageDrawable(AppIconDrawable(AppIcon.SEARCH, p.textPrimary, dpF(1.9f)))
        panelSearchLabel.text = L("搜索", "Search")
        panelSearchLabel.setTextColor(p.textMuted)
        syncBottomSearchPillPosition()
        updateTopBarAppearance(p)
        syncTopScrimScrollAlpha()

        rebuildPluginVault()
        rebuildMainPanel()
    }

    private fun localizePluginName(plugin: PluginExtension): String {
        if (!MiloL10n.isEnglish) return plugin.name
        return MiloL10n.localize(plugin.name)
    }

    private fun localizePluginDescription(plugin: PluginExtension): String {
        if (!MiloL10n.isEnglish) return plugin.description
        return MiloL10n.localize(plugin.description)
    }

    private fun rebuildPluginVault() {
        val p = AppStore.palette
        val sig = buildString {
            append(MiloL10n.isEnglish).append('|')
            append(p.isDark).append('|').append(p.miniShelfBg).append('|').append(p.accent).append('|')
            AppStore.plugins.forEach { pl ->
                append(pl.id).append(':').append(pl.isEnabled).append(',')
            }
        }
        if (sig == lastPluginVaultSig && pluginVaultView.childCount > 0) return
        lastPluginVaultSig = sig
        pluginVaultView.removeAllViews()
        pluginVaultView.setBackgroundColor(p.miniShelfBg)

        val headRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headRow.addView(
            TextView(context).apply {
                text = L("扩展插件", "Plugins")
                textSize = 14.5f
                typeface = fontMedium
                setTextColor(AppTheme.Dark.textPrimary)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        headRow.addView(
            TextView(context).apply {
                text = L("收起", "Close")
                textSize = 12f
                typeface = fontMedium
                setTextColor(AppTheme.Dark.textSecondary)
                setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                setOnClickListener { pullRevealLayout.close(true) }
            },
        )
        pluginVaultView.addView(
            headRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10f)
            },
        )

        val pluginRowsCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(4f))
        }
        AppStore.plugins.forEach { plugin ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
                background = roundedBg(0x14FFFFFF, dpF(14f))
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = localizePluginName(plugin)
                        textSize = 13.5f
                        typeface = fontMedium
                        setTextColor(AppTheme.Dark.textPrimary)
                    },
                )
                addView(
                    TextView(context).apply {
                        text = localizePluginDescription(plugin)
                        textSize = 11.5f
                        typeface = fontRegular
                        setTextColor(AppTheme.Dark.textSecondary)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                )
            }
            val accentTint = ensureReadableAccentArgb(p.accent, isDarkTheme = true)
            val toggle = SwitchCompat(context).apply {
                var isBindingSwitch = true
                thumbTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(0xFFFFFFFF.toInt(), 0xFFD4D4D4.toInt()),
                )
                trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(accentTint, 0x3DFFFFFF),
                )
                isChecked = plugin.isEnabled
                isBindingSwitch = false
                setOnCheckedChangeListener { _, checked ->
                    if (!isBindingSwitch) {
                        val current = AppStore.plugins.firstOrNull { it.id == plugin.id }?.isEnabled
                        if (current != null && current != checked) {
                            HapticsEngine.selectionTick(this)
                            AppStore.togglePlugin(plugin.id)
                        }
                    }
                }
            }
            row.addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(toggle)
            pluginRowsCol.addView(
                row,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6f)
                },
            )
        }
        val maxListH = ((resources.displayMetrics.heightPixels * 0.50f).toInt()).coerceIn(dp(220f), dp(460f))
        val pluginScroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxListH, MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(16f))
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(pluginRowsCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        pluginVaultView.addView(
            pluginScroll,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }

    private fun computeMainPanelSignature(): String {
        val p = AppStore.palette
        val (chiefAvatarStyle, chiefAvatarColor) = AppStore.chiefAvatarStyleAndColor()
        return buildString {
            append(MiloL10n.isEnglish).append('|')
            append(p.isDark).append('|').append(p.accent).append('|')
            append(AppStore.quota).append('|')
            AppStore.providerSubscriptions.forEach { s ->
                append(s).append(';')
            }
            append('|').append(chiefAvatarStyle.name).append(':').append(chiefAvatarColor)
            append('|')
            AppStore.pinnableTiles.forEach { t ->
                append(t.id).append(':').append(t.title).append(':').append(t.accentColor).append(':').append(AppStore.isTilePinned(t)).append(',')
            }
            append('|')
            AppStore.dockItems.forEach { d -> append(d.id).append(',') }
        }
    }

    private fun rebuildMainPanel() {
        if (activeTileTouchCount > 0) {
            pendingMainRebuild = true
            return
        }
        val sig = computeMainPanelSignature()
        if (sig == lastMainPanelSig && mainCol.childCount > 0) {
            return
        }
        lastMainPanelSig = sig
        val p = AppStore.palette
        mainCol.removeAllViews()

        // 1. Streamlined Obsidian Weekly Model Quota Card
        mainCol.addView(
            buildHeroQuotaCard(),
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(18f)
            },
        )

        // 3. Draggable Bento Section Header
        val gridHead = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        gridHead.addView(
            TextView(context).apply {
                text = L("固定到底栏", "Pin to Dock")
                textSize = 14f
                typeface = fontMedium
                setTextColor(p.textPrimary)
            },
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        gridHead.addView(
            TextView(context).apply {
                text = L("长按卡片直接拖拽", "Long-press a card to drag")
                textSize = 11.5f
                typeface = fontRegular
                setTextColor(p.textMuted)
            },
        )
        mainCol.addView(
            gridHead,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10f)
            },
        )

        // 5. 2-Column Bento Cards
        val rows = AppStore.pinnableTiles.chunked(2)
        rows.forEach { pair ->
            val rowLayout = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { idx, tile ->
                rowLayout.addView(
                    buildDraggableTileCard(tile),
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx == 0) marginEnd = dp(10f)
                    },
                )
            }
            if (pair.size == 1) {
                rowLayout.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            }
            mainCol.addView(
                rowLayout,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10f)
                },
            )
        }
    }

    private fun buildHeroQuotaCard(): View {
        val p = AppStore.palette
        val q = AppStore.quota
        val pres = buildHeroQuotaCardPresentation(q, AppStore.providerSubscriptions)

        val heroSurface = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            if (p.isDark) {
                intArrayOf(0xFF2B2B2B.toInt(), 0xFF1A1A1A.toInt())
            } else {
                intArrayOf(0xFF242424.toInt(), 0xFF141414.toInt())
            },
        ).apply {
            cornerRadius = dpF(20f)
            setStroke(
                dp(1f).coerceAtLeast(1),
                if (p.isDark) 0x24FFFFFF else 0x1EFFFFFF,
            )
        }

        val a11ySummary = if (pres.providerRows.isNotEmpty()) {
            val rowsDesc = pres.providerRows.joinToString("，") { "${it.provider} ${it.remainingPercent}%" }
            L("模型周剩余量：$rowsDesc，轻触查看订阅详情", "Weekly quota: $rowsDesc, tap for subscription details")
        } else {
            L("${pres.emptyStateLabel}，轻触查看订阅详情", "${pres.emptyStateLabel}, tap for subscription details")
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            background = heroSurface
            applySoftShadow(this, 6f)
            isClickable = true
            isFocusable = true
            contentDescription = a11ySummary
            setOnClickListener {
                HapticsEngine.selectionTick(it)
                AppStore.openSettings(SettingsRoute.SUBSCRIPTIONS)
            }
        }

        if (pres.providerRows.isNotEmpty()) {
            pres.providerRows.forEachIndexed { idx, row ->
                val rowView = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                rowView.addView(
                    ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(16f), dp(16f)).apply {
                            marginEnd = dp(9f)
                        }
                        setImageDrawable(ProviderLogoDrawable(row.provider, 0xFFECECEC.toInt()))
                    },
                )
                rowView.addView(
                    TextView(context).apply {
                        text = row.provider
                        textSize = 13.5f
                        typeface = fontMedium
                        includeFontPadding = false
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(0xF5FFFFFF.toInt())
                    },
                    LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(10f)
                    },
                )

                val rowPct = row.remainingPercent.coerceIn(0, 100)
                val barFillColor = when {
                    rowPct <= 20 -> AppTheme.Dark.danger
                    rowPct <= 45 -> AppTheme.Dark.warning
                    else -> 0xEBFFFFFF.toInt()
                }
                val pctTextColor = when {
                    rowPct <= 20 -> 0xFFFF6961.toInt()
                    rowPct <= 45 -> 0xFFFBBF24.toInt()
                    else -> 0xF5FFFFFF.toInt()
                }
                val visualPct = when {
                    rowPct <= 0 -> 0f
                    rowPct < 8 -> 8f
                    else -> rowPct.toFloat()
                }
                val miniTrack = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    weightSum = 100f
                    background = roundedBg(0x1FFFFFFF, dpF(999f))
                    if (visualPct > 0f) {
                        addView(
                            View(context).apply { background = roundedBg(barFillColor, dpF(999f)) },
                            LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, visualPct),
                        )
                    }
                    if (visualPct < 100f) {
                        addView(
                            View(context),
                            LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 100f - visualPct),
                        )
                    }
                }
                rowView.addView(
                    miniTrack,
                    LinearLayout.LayoutParams(dp(84f), dp(5f)).apply {
                        marginEnd = dp(10f)
                    },
                )
                rowView.addView(
                    TextView(context).apply {
                        text = "${rowPct}%"
                        textSize = 13f
                        typeface = fontSemibold
                        fontFeatureSettings = "tnum"
                        includeFontPadding = false
                        maxLines = 1
                        minWidth = dp(38f)
                        gravity = Gravity.END
                        setTextColor(pctTextColor)
                    },
                )
                card.addView(
                    rowView,
                    LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        if (idx > 0) topMargin = dp(11f)
                    },
                )
            }
        } else {
            val emptyRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            emptyRow.addView(
                TextView(context).apply {
                    text = pres.emptyStateLabel
                    textSize = 13.5f
                    typeface = fontMedium
                    includeFontPadding = false
                    setTextColor(0xDEFFFFFF.toInt())
                },
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            emptyRow.addView(
                ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(13f), dp(13f))
                    setImageDrawable(AppIconDrawable(AppIcon.CHEVRON_RIGHT, 0x88FFFFFF.toInt(), dpF(1.8f)))
                },
            )
            card.addView(emptyRow)
        }
        return card
    }

    private fun buildDraggableTileCard(tile: PinnableTile): View {
        val p = AppStore.palette
        val isPinned = AppStore.isTilePinned(tile)
        val tileTitle = MiloL10n.localize(tile.title)

        val card = DraggableTileCard(context) { touching ->
            if (touching) {
                activeTileTouchCount += 1
            } else {
                activeTileTouchCount = (activeTileTouchCount - 1).coerceAtLeast(0)
                if (activeTileTouchCount == 0 && pendingMainRebuild) {
                    pendingMainRebuild = false
                    post { rebuildMainPanel() }
                }
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            background = roundedBg(p.bgSurface, dpF(20f), dp(0.5f).coerceAtLeast(1), p.border)
            applySoftShadow(this, 3f)
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iconHolder = FrameLayout(context).apply {
            if (tile.targetId == "feat_chief") {
                val (chiefStyle, chiefColor) = AppStore.chiefAvatarStyleAndColor()
                addView(
                    ImageView(context).apply {
                        layoutParams = LayoutParams(dp(38f), dp(38f), Gravity.CENTER)
                        scaleType = ImageView.ScaleType.FIT_XY
                        setImageDrawable(
                            BotAvatarDrawable(chiefStyle, chiefColor).apply {
                                compactReadabilityBoost = true
                            },
                        )
                    },
                )
            } else {
                val readableTileAccent = ensureReadableAccentArgb(tile.accentColor, p.isDark)
                val softTint = (readableTileAccent and 0x00FFFFFF) or (if (p.isDark) 0x26000000 else 0x16000000)
                background = roundedBg(softTint, dpF(12f))
                addView(
                    ImageView(context).apply {
                        layoutParams = LayoutParams(dp(19f), dp(19f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(tile.icon, readableTileAccent, dpF(1.9f)))
                    },
                )
            }
        }

        val pinAction = FrameLayout(context).apply {
            contentDescription = if (isPinned) L("已固定「$tileTitle」，点击移出", "Pinned \"$tileTitle\", tap to unpin") else L("固定「$tileTitle」到底栏", "Pin \"$tileTitle\" to dock")
            minimumWidth = dp(40f)
            minimumHeight = dp(34f)
            if (isPinned) {
                addView(
                    TextView(context).apply {
                        text = L("已固定", "Pinned")
                        textSize = 10.5f
                        typeface = fontMedium
                        gravity = Gravity.CENTER
                        setTextColor(p.bgSurface)
                        setPadding(dp(9f), dp(4.5f), dp(9f), dp(4.5f))
                        background = roundedBg(p.textPrimary, dpF(11f))
                    },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
                )
            } else {
                addView(
                    ImageView(context).apply {
                        layoutParams = LayoutParams(dp(15f), dp(15f), Gravity.CENTER)
                        setImageDrawable(AppIconDrawable(AppIcon.PIN, p.textMuted, dpF(1.75f)))
                    },
                )
            }
            setOnClickListener {
                if (isPinned) {
                    AppStore.unpinDockItem("dock_${tile.targetId}")
                    Toast.makeText(context, L("已从底栏移出「$tileTitle」", "Unpinned \"$tileTitle\" from dock"), Toast.LENGTH_SHORT).show()
                } else {
                    val ok = AppStore.pinTileToDock(tile, AppStore.dockItems.size)
                    if (ok) {
                        Toast.makeText(context, L("已固定「$tileTitle」到底栏", "Pinned \"$tileTitle\" to dock"), Toast.LENGTH_SHORT).show()
                    } else {
                        HapticsEngine.destructiveWarning(it)
                        MiloToast.show(context, L("底栏已满，请先取消固定其他工具", "Dock is full. Unpin another item first"))
                    }
                }
            }
        }

        topRow.addView(iconHolder, LinearLayout.LayoutParams(dp(38f), dp(38f)))
        topRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        topRow.addView(pinAction)

        card.addView(topRow)
        card.addView(
            TextView(context).apply {
                text = tileTitle
                textSize = 15f
                typeface = fontMedium
                setTextColor(p.textPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14f)
            },
        )

        card.setOnClickListener {
            HapticsEngine.selectionTick(it)
            onTileClick(tile)
        }
        card.setOnLongClickListener {
            card.releaseTouchIfHeld()
            onStartTileDrag(tile, card, card.lastRawX, card.lastRawY)
            true
        }

        return card
    }

    private class DraggableTileCard(
        context: Context,
        private val onTouchStateChanged: (Boolean) -> Unit,
    ) : LinearLayout(context) {
        var lastRawX = 0f
            private set
        var lastRawY = 0f
            private set
        private var touchDown = false

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    if (!touchDown) {
                        touchDown = true
                        onTouchStateChanged(true)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (touchDown) {
                        touchDown = false
                        onTouchStateChanged(false)
                    }
                }
            }
            return super.dispatchTouchEvent(ev)
        }

        fun releaseTouchIfHeld() {
            if (touchDown) {
                touchDown = false
                onTouchStateChanged(false)
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            if (touchDown) {
                touchDown = false
                onTouchStateChanged(false)
            }
        }
    }
}

internal data class HeroQuotaProviderRow(
    val provider: String,
    val remainingPercent: Int,
)

internal data class HeroQuotaCardPresentation(
    val providerRows: List<HeroQuotaProviderRow>,
    val emptyStateLabel: String = "",
)

private val LEGACY_PROVIDER_PCT_REGEX = Regex("^(.+?)\\s+(\\d{1,3})%$")

internal fun resolveWeeklyRemainingPercent(sub: ProviderSubscriptionState): Int {
    val windows = sub.quotaWindows
    if (windows.isNotEmpty()) {
        windows.firstOrNull { w ->
            val id = w.id.trim().lowercase()
            id == "weekly" || id == "gemini_weekly"
        }?.let { return it.remainingPercent.coerceIn(0, 100) }

        val weeklyCandidates = windows.filter { w ->
            val id = w.id.trim().lowercase()
            val label = w.label.trim().lowercase()
            val shortLabel = w.shortLabel.trim().lowercase()
            id.contains("weekly") || id.contains("7d") || id.contains("week") ||
                label.contains("周") || label.contains("7 天") || label.contains("7天") || label.contains("week") ||
                shortLabel.contains("周") || shortLabel.contains("7d")
        }
        if (weeklyCandidates.isNotEmpty()) {
            val preferred = weeklyCandidates.firstOrNull { !it.id.trim().equals("3p_weekly", ignoreCase = true) }
                ?: weeklyCandidates.first()
            return preferred.remainingPercent.coerceIn(0, 100)
        }
    }
    return sub.windowRemainingPercent.coerceIn(0, 100)
}

internal fun buildHeroQuotaCardPresentation(
    quota: QuotaSnapshot,
    subscriptions: List<ProviderSubscriptionState>,
): HeroQuotaCardPresentation {
    val windowedSubs = subscriptions.filter { it.isEnabled && it.authenticated && it.hasQuotaWindow }
    if (windowedSubs.isNotEmpty()) {
        return HeroQuotaCardPresentation(
            providerRows = windowedSubs.map { sub ->
                HeroQuotaProviderRow(
                    provider = sub.provider,
                    remainingPercent = resolveWeeklyRemainingPercent(sub),
                )
            },
        )
    }

    if (subscriptions.isEmpty()) {
        val countdownParts = quota.resetCountdown.split("·").map { it.trim() }.filter { it.isNotEmpty() }
        val parsed = countdownParts.mapNotNull { part ->
            val m = LEGACY_PROVIDER_PCT_REGEX.matchEntire(part) ?: return@mapNotNull null
            val prov = m.groupValues[1].trim()
            val pct = m.groupValues[2].toIntOrNull()?.coerceIn(0, 100) ?: return@mapNotNull null
            HeroQuotaProviderRow(provider = prov, remainingPercent = pct)
        }
        if (parsed.isNotEmpty() && parsed.size == countdownParts.size) {
            return HeroQuotaCardPresentation(providerRows = parsed)
        }
    }

    val enabledReady = subscriptions.count { it.isEnabled && it.authenticated }
    val emptyLabel = if (enabledReady > 0) {
        L("按需通道", "On-Demand")
    } else {
        L("订阅详情", "Subscriptions")
    }
    return HeroQuotaCardPresentation(
        providerRows = emptyList(),
        emptyStateLabel = emptyLabel,
    )
}
